package com.mateus.obdmeriva.obd

import kotlin.math.max
import kotlin.math.sin

/**
 * Modo demo sem adaptador: gera um ciclo urbano sintético plausível para a
 * carro genérico (acelera, cruzeiro, para no semáforo...) para o Mateus ver a
 * tela funcionando e validar o cálculo antes de ter o ELM327.
 * Os dados são marcados como simulados na sessão/exportação.
 */
class SimulatedObd : ObdTransport {
    override var conectado = false; private set
    private var inicioMs = 0L

    override fun conectar(): String {
        conectado = true; inicioMs = System.currentTimeMillis()
        return "SIMULADO (sem adaptador)"
    }

    override fun fechar() { conectado = false }

    private fun tSeg(): Double = (System.currentTimeMillis() - inicioMs) / 1000.0

    /** Velocidade sintética km/h: ciclo de ~90 s com paradas. */
    fun velocidade(): Double {
        val t = tSeg() % 90.0
        return when {
            t < 8 -> t / 8 * 42            // acelera
            t < 35 -> 42 + sin(t / 3) * 6  // cruzeiro urbano
            t < 42 -> 42 * (1 - (t - 35) / 7) // freia
            t < 55 -> 0.0                  // semáforo
            t < 65 -> (t - 55) / 10 * 55
            t < 82 -> 55 + sin(t / 4) * 5
            else -> 55 * (1 - (t - 82) / 8)
        }.coerceAtLeast(0.0)
    }

    fun rpm(vel: Double): Double =
        if (vel < 1) 850.0 else 1600 + vel * 38 + sin(tSeg() * 2) * 120

    fun mapKpa(vel: Double): Double =
        if (vel < 1) 32.0 else 45 + vel * 0.55 + sin(tSeg() * 1.7) * 6

    override fun comando(cmd: String): String {
        val vel = velocidade(); val rpm = rpm(vel)
        fun resp(pid: Int, vararg bytes: Int) =
            "41%02X".format(pid) + bytes.joinToString("") { "%02X".format(it and 0xFF) }
        return when (cmd.uppercase()) {
            "0100" -> resp(0x00, 0xBE, 0x3F, 0xA8, 0x13) // conjunto típico com próximo bloco
            "0120" -> resp(0x20, 0x80, 0x01, 0x00, 0x01)
            "0140" -> resp(0x40, 0x4C, 0x00, 0x00, 0x01)
            "0160" -> resp(0x60, 0x00, 0x00, 0x00, 0x00)
            "010C" -> { val v = (rpm * 4).toInt(); resp(0x0C, v shr 8, v) }
            "010D" -> resp(0x0D, vel.toInt())
            "010B" -> resp(0x0B, mapKpa(vel).toInt())
            "010F" -> resp(0x0F, 38 + 40)          // IAT 38 °C
            "0105" -> resp(0x05, 92 + 40)          // arrefecimento 92 °C
            "0104" -> resp(0x04, ((if (vel < 1) 18.0 else 35 + vel * 0.5) * 255 / 100).toInt())
            "0111" -> resp(0x11, ((if (vel < 1) 4.0 else 14 + vel * 0.35) * 255 / 100).toInt())
            "010E" -> resp(0x0E, (((14 + vel * 0.2) + 64) * 2).toInt())
            "012F" -> resp(0x2F, (62.0 * 255 / 100).toInt())
            "0142" -> resp(0x42, 0x37, 0xE0)       // ~14,3 V
            "ATRV" -> "14.3V"
            else -> "NO DATA"
        }
    }

    companion object { fun maxZero(v: Double) = max(0.0, v) }
}
