package com.mateus.obdmeriva.obd

/** Definição de um PID OBD-II (modo 01). formula recebe os bytes A,B,C,D (0 se ausente). */
data class PidDef(
    val pid: Int,
    val nome: String,
    val unidade: String,
    val bytes: Int,
    /** fast = todo ciclo; medium = ~1 Hz; slow = ~0,2 Hz */
    val taxa: Taxa,
    val formula: (IntArray) -> Double
) {
    enum class Taxa { FAST, MEDIUM, SLOW }
    val comando: String get() = "01%02X".format(pid)
}

object Pids {
    private fun a(b: IntArray) = b[0]
    private fun ab(b: IntArray) = b[0] * 256 + b[1]

    /** Catálogo amplo: na conexão cruzamos com os PIDs que o veículo realmente suporta. */
    val catalogo: List<PidDef> = listOf(
        PidDef(0x04, "carga_motor", "%", 1, PidDef.Taxa.FAST) { a(it) * 100.0 / 255 },
        PidDef(0x05, "temp_arrefecimento", "C", 1, PidDef.Taxa.MEDIUM) { a(it) - 40.0 },
        PidDef(0x06, "trim_curto_b1", "%", 1, PidDef.Taxa.MEDIUM) { (a(it) - 128) * 100.0 / 128 },
        PidDef(0x07, "trim_longo_b1", "%", 1, PidDef.Taxa.SLOW) { (a(it) - 128) * 100.0 / 128 },
        PidDef(0x0A, "pressao_combustivel", "kPa", 1, PidDef.Taxa.MEDIUM) { a(it) * 3.0 },
        PidDef(0x0B, "map", "kPa", 1, PidDef.Taxa.FAST) { a(it).toDouble() },
        PidDef(0x0C, "rpm", "rpm", 2, PidDef.Taxa.FAST) { ab(it) / 4.0 },
        PidDef(0x0D, "velocidade", "km/h", 1, PidDef.Taxa.FAST) { a(it).toDouble() },
        PidDef(0x0E, "avanco_ignicao", "graus", 1, PidDef.Taxa.MEDIUM) { a(it) / 2.0 - 64 },
        PidDef(0x0F, "temp_ar_admissao", "C", 1, PidDef.Taxa.FAST) { a(it) - 40.0 },
        PidDef(0x10, "maf", "g/s", 2, PidDef.Taxa.FAST) { ab(it) / 100.0 },
        PidDef(0x11, "tps", "%", 1, PidDef.Taxa.FAST) { a(it) * 100.0 / 255 },
        PidDef(0x14, "o2_b1s1", "V", 2, PidDef.Taxa.MEDIUM) { a(it) / 200.0 },
        PidDef(0x15, "o2_b1s2", "V", 2, PidDef.Taxa.MEDIUM) { a(it) / 200.0 },
        PidDef(0x1F, "tempo_motor_ligado", "s", 2, PidDef.Taxa.SLOW) { ab(it).toDouble() },
        PidDef(0x21, "distancia_com_mil", "km", 2, PidDef.Taxa.SLOW) { ab(it).toDouble() },
        PidDef(0x2F, "nivel_combustivel", "%", 1, PidDef.Taxa.SLOW) { a(it) * 100.0 / 255 },
        PidDef(0x33, "pressao_barometrica", "kPa", 1, PidDef.Taxa.SLOW) { a(it).toDouble() },
        PidDef(0x42, "voltagem_modulo", "V", 2, PidDef.Taxa.MEDIUM) { ab(it) / 1000.0 },
        PidDef(0x43, "carga_absoluta", "%", 2, PidDef.Taxa.MEDIUM) { ab(it) * 100.0 / 255 },
        PidDef(0x44, "lambda_comandado", "ratio", 2, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x45, "tps_relativo", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x46, "temp_ambiente", "C", 1, PidDef.Taxa.SLOW) { a(it) - 40.0 },
        PidDef(0x49, "pedal_acelerador_d", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x4A, "pedal_acelerador_e", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x4C, "borboleta_comandada", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x5C, "temp_oleo", "C", 1, PidDef.Taxa.SLOW) { a(it) - 40.0 },
        PidDef(0x5E, "fuel_rate", "L/h", 2, PidDef.Taxa.FAST) { ab(it) / 20.0 },
        PidDef(0x03, "status_sistema_combustivel", "codigo", 2, PidDef.Taxa.SLOW) { a(it).toDouble() },
        PidDef(0x08, "trim_curto_b2", "%", 1, PidDef.Taxa.MEDIUM) { (a(it) - 128) * 100.0 / 128 },
        PidDef(0x09, "trim_longo_b2", "%", 1, PidDef.Taxa.SLOW) { (a(it) - 128) * 100.0 / 128 },
        PidDef(0x12, "ar_secundario", "codigo", 1, PidDef.Taxa.SLOW) { a(it).toDouble() },
        PidDef(0x13, "sensores_o2_presentes", "bits", 1, PidDef.Taxa.SLOW) { a(it).toDouble() },
        PidDef(0x16, "o2_b1s3", "V", 2, PidDef.Taxa.MEDIUM) { a(it) / 200.0 },
        PidDef(0x17, "o2_b1s4", "V", 2, PidDef.Taxa.MEDIUM) { a(it) / 200.0 },
        PidDef(0x18, "o2_b2s1", "V", 2, PidDef.Taxa.MEDIUM) { a(it) / 200.0 },
        PidDef(0x19, "o2_b2s2", "V", 2, PidDef.Taxa.MEDIUM) { a(it) / 200.0 },
        PidDef(0x1A, "o2_b2s3", "V", 2, PidDef.Taxa.MEDIUM) { a(it) / 200.0 },
        PidDef(0x1B, "o2_b2s4", "V", 2, PidDef.Taxa.MEDIUM) { a(it) / 200.0 },
        PidDef(0x1C, "padrao_obd", "codigo", 1, PidDef.Taxa.SLOW) { a(it).toDouble() },
        PidDef(0x22, "pressao_trilho_relativa", "kPa", 2, PidDef.Taxa.MEDIUM) { ab(it) * 0.079 },
        PidDef(0x23, "pressao_trilho", "kPa", 2, PidDef.Taxa.MEDIUM) { ab(it) * 10.0 },
        PidDef(0x24, "lambda_b1s1", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x25, "lambda_b1s2", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x26, "lambda_b1s3", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x27, "lambda_b1s4", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x28, "lambda_b2s1", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x29, "lambda_b2s2", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x2A, "lambda_b2s3", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x2B, "lambda_b2s4", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x2C, "egr_comandado", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x2D, "erro_egr", "%", 1, PidDef.Taxa.MEDIUM) { (a(it) - 128) * 100.0 / 128 },
        PidDef(0x2E, "purga_evap", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x30, "aquecimentos_desde_limpeza", "n", 1, PidDef.Taxa.SLOW) { a(it).toDouble() },
        PidDef(0x31, "distancia_desde_limpeza", "km", 2, PidDef.Taxa.SLOW) { ab(it).toDouble() },
        PidDef(0x32, "pressao_vapor_evap", "Pa", 2, PidDef.Taxa.SLOW) { ab(it) / 4.0 },
        PidDef(0x34, "lambda_corrente_b1s1", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x35, "lambda_corrente_b1s2", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x36, "lambda_corrente_b1s3", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x37, "lambda_corrente_b1s4", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x38, "lambda_corrente_b2s1", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x39, "lambda_corrente_b2s2", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x3A, "lambda_corrente_b2s3", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x3B, "lambda_corrente_b2s4", "ratio", 4, PidDef.Taxa.MEDIUM) { ab(it) * 2.0 / 65536 },
        PidDef(0x3C, "temp_catalisador_b1s1", "C", 2, PidDef.Taxa.SLOW) { ab(it) / 10.0 - 40 },
        PidDef(0x3D, "temp_catalisador_b2s1", "C", 2, PidDef.Taxa.SLOW) { ab(it) / 10.0 - 40 },
        PidDef(0x3E, "temp_catalisador_b1s2", "C", 2, PidDef.Taxa.SLOW) { ab(it) / 10.0 - 40 },
        PidDef(0x3F, "temp_catalisador_b2s2", "C", 2, PidDef.Taxa.SLOW) { ab(it) / 10.0 - 40 },
        PidDef(0x41, "status_monitores", "bits", 4, PidDef.Taxa.SLOW) { a(it).toDouble() },
        PidDef(0x47, "borboleta_b", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x48, "borboleta_c", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x4B, "pedal_acelerador_f", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x4D, "tempo_com_mil", "min", 2, PidDef.Taxa.SLOW) { ab(it).toDouble() },
        PidDef(0x4E, "tempo_desde_limpeza", "min", 2, PidDef.Taxa.SLOW) { ab(it).toDouble() },
        PidDef(0x51, "tipo_combustivel", "codigo", 1, PidDef.Taxa.SLOW) { a(it).toDouble() },
        PidDef(0x52, "etanol_pct", "%", 1, PidDef.Taxa.SLOW) { a(it) * 100.0 / 255 },
        PidDef(0x53, "pressao_vapor_evap_abs", "kPa", 2, PidDef.Taxa.SLOW) { ab(it) / 200.0 },
        PidDef(0x55, "trim_curto_secundario_b1", "%", 1, PidDef.Taxa.SLOW) { (a(it) - 128) * 100.0 / 128 },
        PidDef(0x56, "trim_longo_secundario_b1", "%", 1, PidDef.Taxa.SLOW) { (a(it) - 128) * 100.0 / 128 },
        PidDef(0x57, "trim_curto_secundario_b2", "%", 1, PidDef.Taxa.SLOW) { (a(it) - 128) * 100.0 / 128 },
        PidDef(0x58, "trim_longo_secundario_b2", "%", 1, PidDef.Taxa.SLOW) { (a(it) - 128) * 100.0 / 128 },
        PidDef(0x59, "pressao_trilho_abs", "kPa", 2, PidDef.Taxa.MEDIUM) { ab(it) * 10.0 },
        PidDef(0x5A, "pedal_relativo", "%", 1, PidDef.Taxa.MEDIUM) { a(it) * 100.0 / 255 },
        PidDef(0x5D, "avanco_injecao", "graus", 2, PidDef.Taxa.MEDIUM) { ab(it) / 128.0 - 210 },
        PidDef(0x61, "torque_demandado", "%", 1, PidDef.Taxa.MEDIUM) { a(it) - 125.0 },
        PidDef(0x62, "torque_real", "%", 1, PidDef.Taxa.MEDIUM) { a(it) - 125.0 },
        PidDef(0x63, "torque_referencia", "Nm", 2, PidDef.Taxa.SLOW) { ab(it).toDouble() },
    )

    fun porPid(pid: Int): PidDef? = catalogo.firstOrNull { it.pid == pid }

    /**
     * Interpreta a resposta de PIDs suportados (0100, 0120, 0140, 0160):
     * 4 bytes, bit mais significativo = primeiro PID do bloco.
     * Retorna os PIDs suportados e se o próximo bloco existe (último bit).
     */
    fun parseSuportados(base: Int, bytes: IntArray): Pair<Set<Int>, Boolean> {
        val suportados = mutableSetOf<Int>()
        for (i in 0 until 32) {
            val byte = bytes.getOrElse(i / 8) { 0 }
            if (byte and (0x80 shr (i % 8)) != 0) suportados.add(base + i + 1)
        }
        val proximoBloco = base + 0x20 in suportados
        return suportados to proximoBloco
    }
}
