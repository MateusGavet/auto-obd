package com.mateus.obdmeriva.data

import java.io.File
import kotlin.math.min

/**
 * Fila local de envio automático: cada rota encerrada vira um pacote .zip
 * (viagens.csv + gps.csv + obd.csv da sessão) numa pasta do app. O envio
 * tenta na hora e, sem internet/canal, reenvia com backoff — o Mateus não
 * manda CSV manualmente nunca mais. Pacote só sai da fila após confirmação
 * do canal (HTTP 2xx ou upload Drive concluído).
 *
 * A lógica de ordem/backoff é pura e testada; o IO fica nas bordas.
 */
object FilaEnvioLogica {
    /** Backoff exponencial com teto: 1min, 2, 4, 8... até 1h. */
    fun esperaMs(tentativas: Int): Long {
        if (tentativas <= 0) return 0
        val base = 60_000L shl min(tentativas - 1, 6)
        return min(base, 3_600_000L)
    }

    /** Um item está pronto para (re)envio neste instante? */
    fun pronto(tentativas: Int, ultimaTentativaMs: Long, agoraMs: Long): Boolean =
        agoraMs - ultimaTentativaMs >= esperaMs(tentativas)

    /** Nome do pacote: rota-<inicio ISO compacto>-s<sessaoId>.zip */
    fun nomePacote(inicioMs: Long, sessaoId: Long): String {
        val fmt = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
        return "rota-${fmt.format(java.util.Date(inicioMs))}-s$sessaoId.zip"
    }
}

data class ItemFila(
    val arquivo: File,
    val tentativas: Int,
    val ultimaTentativaMs: Long,
    val ultimoErro: String?,
)

/**
 * Persistência da fila: arquivos .zip + sidecar .meta (tentativas, última
 * tentativa, último erro) na pasta `fila-envio` dos arquivos externos do
 * app — visível também para sincronizadores (Syncthing etc.) como plano B.
 */
class UploadQueue(private val dir: File) {
    init { dir.mkdirs() }

    fun enfileirar(zip: File): File {
        val destino = File(dir, zip.name)
        if (zip.absolutePath != destino.absolutePath) {
            zip.copyTo(destino, overwrite = true); zip.delete()
        }
        File(dir, destino.name + ".meta").writeText("0\n0\n")
        return destino
    }

    fun pendentes(): List<ItemFila> =
        (dir.listFiles { f -> f.name.endsWith(".zip") } ?: emptyArray())
            .sortedBy { it.name }
            .map { zip ->
                val meta = File(dir, zip.name + ".meta")
                val linhas = if (meta.exists()) meta.readLines() else emptyList()
                ItemFila(
                    arquivo = zip,
                    tentativas = linhas.getOrNull(0)?.toIntOrNull() ?: 0,
                    ultimaTentativaMs = linhas.getOrNull(1)?.toLongOrNull() ?: 0,
                    ultimoErro = linhas.getOrNull(2)?.takeIf { it.isNotBlank() },
                )
            }

    fun prontos(agoraMs: Long): List<ItemFila> = pendentes().filter {
        FilaEnvioLogica.pronto(it.tentativas, it.ultimaTentativaMs, agoraMs)
    }

    fun registrarFalha(item: ItemFila, agoraMs: Long, erro: String) {
        File(dir, item.arquivo.name + ".meta").writeText(
            "${item.tentativas + 1}\n$agoraMs\n${erro.take(200)}\n")
    }

    fun registrarSucesso(item: ItemFila) {
        item.arquivo.delete()
        File(dir, item.arquivo.name + ".meta").delete()
    }

    fun quantidadePendente(): Int = pendentes().size
}
