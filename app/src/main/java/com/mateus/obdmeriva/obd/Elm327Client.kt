package com.mateus.obdmeriva.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Cliente ELM327 via Bluetooth clássico (SPP). A maioria dos adaptadores
 * baratos vendidos no Brasil é SPP; BLE fica para uma v1 atrás desta mesma
 * interface (ObdTransport).
 *
 * Limites reais do hardware: o ELM327 não tem memória (sem celular gravando,
 * o dado se perde) e a taxa útil é de ~5–20 respostas/s dependendo do
 * adaptador e do protocolo do carro. Por isso o polling é escalonado por taxa.
 */
interface ObdTransport {
    fun conectar(): String            // retorna descrição/versão do adaptador
    fun comando(cmd: String): String  // resposta bruta, sem o prompt '>'
    fun comando(cmd: String, timeoutMs: Long): String = comando(cmd)
    fun fechar()
    val conectado: Boolean
}

class Elm327Spp(private val device: BluetoothDevice) : ObdTransport {
    private var socket: BluetoothSocket? = null
    private var entrada: InputStream? = null
    private var saida: OutputStream? = null
    override var conectado = false; private set

    @SuppressLint("MissingPermission")
    override fun conectar(): String {
        // Busca de dispositivos ativa atrapalha o connect SPP: cancela antes.
        runCatching { BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() }
            .onFailure { Log.w(TAG, "cancelDiscovery", it) }
        // Fallbacks para adaptadores clone: seguro (UUID SPP) -> inseguro
        // -> canal 1 via reflexão. Cada falha é logada; a última exceção
        // sobe para quem chamou mostrar ao usuário (nada em silêncio).
        val tentativas: List<Pair<String, () -> BluetoothSocket>> = listOf(
            "SPP seguro" to { device.createRfcommSocketToServiceRecord(SPP_UUID) },
            "SPP inseguro" to { device.createInsecureRfcommSocketToServiceRecord(SPP_UUID) },
            "canal 1" to {
                val m = device.javaClass.getMethod(
                    "createRfcommSocket", Int::class.javaPrimitiveType)
                m.invoke(device, 1) as BluetoothSocket
            },
        )
        var ultimaFalha: Exception? = null
        var conectadoSocket: BluetoothSocket? = null
        for ((nome, fabrica) in tentativas) {
            var candidato: BluetoothSocket? = null
            try {
                candidato = fabrica()
                candidato.connect()
                conectadoSocket = candidato
                Log.i(TAG, "ELM327 conectado via $nome")
                break
            } catch (e: Exception) {
                Log.w(TAG, "conexão via $nome falhou", e)
                ultimaFalha = e
                runCatching { candidato?.close() }
                    .onFailure { Log.w(TAG, "fechar socket falho", it) }
            }
        }
        val s = conectadoSocket ?: throw (ultimaFalha
            ?: IllegalStateException("não foi possível abrir o socket Bluetooth"))
        socket = s; entrada = s.inputStream; saida = s.outputStream
        conectado = true
        // Sequência padrão de inicialização do ELM327.
        comandoBruto("ATZ", 3000)   // reset (resposta traz a versão)
        comandoBruto("ATE0")        // sem eco
        comandoBruto("ATL0")        // sem linefeed
        comandoBruto("ATS0")        // sem espaços (resposta compacta)
        comandoBruto("ATH0")        // sem cabeçalhos
        comandoBruto("ATAT1")       // timing adaptativo
        val versao = comandoBruto("ATI").trim()
        // Caça ao protocolo: GM Brasil e outros costumam ser ISO 9141-2 ou
        // KWP2000, cuja inicialização lenta estoura o timeout curto e o
        // ATSP0 sozinho devolve SEARCHING/UNABLE. Testa 0100 com timeout
        // longo em cada protocolo até a ECU responder 4100.
        val protocolos = listOf("0", "3", "4", "5", "6", "7", "8", "9", "A")
        var achou = false
        for (proto in protocolos) {
            comandoBruto("ATSP$proto")
            val resp = comandoBruto("0100", 10_000).uppercase()
            Log.i(TAG, "ATSP$proto -> ${resp.replace("\n", " ")}")
            if (resp.contains("4100")) { achou = true; break }
        }
        val protocolo = comandoBruto("ATDP").trim()
        return "$versao · protocolo: $protocolo" + if (achou) "" else " (ECU sem resposta no 0100)"
    }

    override fun comando(cmd: String): String = comandoBruto(cmd)
    override fun comando(cmd: String, timeoutMs: Long): String = comandoBruto(cmd, timeoutMs)

    @Synchronized
    private fun comandoBruto(cmd: String, timeoutMs: Long = 4000): String {
        val out = saida ?: throw IllegalStateException("OBD não conectado")
        val inp = entrada ?: throw IllegalStateException("OBD não conectado")
        out.write((cmd + "\r").toByteArray(Charsets.US_ASCII)); out.flush()
        val sb = StringBuilder()
        val limite = System.currentTimeMillis() + timeoutMs
        val buf = ByteArray(256)
        while (System.currentTimeMillis() < limite) {
            if (inp.available() > 0) {
                val n = inp.read(buf)
                if (n > 0) {
                    sb.append(String(buf, 0, n, Charsets.US_ASCII))
                    if (sb.contains('>')) break
                }
            } else Thread.sleep(5)
        }
        return sb.toString().replace(">", "").replace("\r", "\n").trim()
    }

    override fun fechar() {
        conectado = false
        runCatching { socket?.close() }.onFailure { Log.w(TAG, "fechar socket", it) }
        socket = null; entrada = null; saida = null
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val TAG = "ObdMeriva"
    }
}

/** Leitura de PIDs sobre um transporte: descoberta de suportados + decodificação. */
class ObdReader(private val transport: ObdTransport) {

    /** Descobre os PIDs do modo 01 que a ECU suporta (blocos 0100/0120/0140/0160). */
    fun descobrirSuportados(): Set<Int> {
        val todos = mutableSetOf<Int>()
        var base = 0x00
        while (base <= 0x60) {
            val bytes = lerBytesResposta(0x00 + base, 4) ?: break
            val (suportados, proximo) = Pids.parseSuportados(base, bytes)
            todos += suportados
            if (!proximo) break
            base += 0x20
        }
        return todos
    }

    /** Lê um PID e devolve o valor já convertido, ou null se sem resposta/erro. */
    fun ler(def: PidDef): Double? {
        val bytes = lerBytesResposta(def.pid, def.bytes) ?: return null
        val completo = IntArray(4) { bytes.getOrElse(it) { 0 } }
        return def.formula(completo)
    }

    /** Voltagem da bateria via comando AT do adaptador (não é PID). */
    fun voltagemBateria(): Double? =
        transport.comando("ATRV").replace("V", "").trim().toDoubleOrNull()

    /**
     * Envia 01XX e extrai os bytes de dados da resposta 41XX...
     * Tolera espaços, quebras e respostas de erro (NO DATA, ?, CAN ERROR...).
     */
    /** Resposta bruta (hex dos bytes de dados) de qualquer PID suportado. */
    fun lerBruto(pid: Int): String? {
        val resp = transport.comando("01%02X".format(pid))
        val hex = resp.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }
        val marcador = "41%02X".format(pid)
        val idx = hex.indexOf(marcador)
        if (idx < 0) return null
        return hex.substring(idx + marcador.length).takeIf { it.isNotEmpty() }
    }

    /** Códigos de falha armazenados (modo 03), ex.: "P0171,P0300" ou "". */
    fun dtcs(): String? {
        val resp = transport.comando("03", 10_000).uppercase()
        val hex = resp.filter { it in '0'..'9' || it in 'A'..'F' }
        val idx = hex.indexOf("43")
        if (idx < 0) return null
        var dados = hex.substring(idx + 2)
        if (dados.length % 4 != 0) dados = dados.dropLast(dados.length % 4)
        val codigos = mutableListOf<String>()
        var i = 0
        while (i + 4 <= dados.length) {
            val par = dados.substring(i, i + 4); i += 4
            if (par == "0000") continue
            val letra = "PCBU"[par[0].digitToInt(16) shr 2]
            codigos.add("$letra${par[0].digitToInt(16) and 3}${par.substring(1)}")
        }
        return codigos.joinToString(",")
    }

    private fun lerBytesResposta(pid: Int, qtd: Int): IntArray? {
        val resp = transport.comando("01%02X".format(pid), 10_000)
        val hex = resp.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }
        val marcador = "41%02X".format(pid)
        val idx = hex.indexOf(marcador)
        if (idx < 0) return null
        val dados = hex.substring(idx + marcador.length)
        if (dados.length < qtd * 2) return null
        return IntArray(qtd) { dados.substring(it * 2, it * 2 + 2).toInt(16) }
    }
}
