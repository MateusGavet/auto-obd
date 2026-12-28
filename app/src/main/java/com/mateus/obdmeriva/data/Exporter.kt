package com.mateus.obdmeriva.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exportação compatível com o relatório atual do Pit:
 *  - viagens.csv: uma linha por sessão/segmento (início, fim, km, litros, método)
 *  - gps.csv: pontos brutos, sem suavização nem pontos inventados
 *  - obd.csv: amostras com todos os valores lidos
 * Segmentos separados por até 20 min agrupam numa rota só na APRESENTAÇÃO
 * (regra do Mateus) — a exportação mantém os segmentos crus e o agrupamento
 * é feito por quem lê, sem alterar km/litros.
 */
object Exporter {
    fun exportar(ctx: Context, db: Db): File {
        val dir = File(ctx.getExternalFilesDir(null), "export-${System.currentTimeMillis()}")
        dir.mkdirs()
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        fun ts(ms: Long) = if (ms > 0) fmt.format(Date(ms)) else ""

        val sdb = db.readableDatabase
        File(dir, "viagens.csv").bufferedWriter().use { w ->
            w.write("sessao_id,inicio,fim,simulada,adaptador,metodo_consumo,litros_estimados,km_obd,km_gps,tempo_parado_transito_s,tempo_motor_desligado_s,pids_suportados\n")
            sdb.rawQuery("SELECT * FROM sessoes ORDER BY inicio_ms", null).use { c ->
                while (c.moveToNext()) {
                    fun s(col: String) = c.getString(c.getColumnIndexOrThrow(col)) ?: ""
                    fun l(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
                    fun d(col: String) = c.getDouble(c.getColumnIndexOrThrow(col))
                    w.write("${l("id")},${ts(l("inicio_ms"))},${ts(l("fim_ms"))},${l("simulada")}," +
                        "\"${s("adaptador")}\",${s("metodo_consumo")},${d("litros_estimados")}," +
                        "${d("km_obd")},${d("km_gps")},${l("tempo_parado_transito_ms") / 1000}," +
                        "${l("tempo_motor_desligado_ms") / 1000},\"${s("pids_suportados")}\"\n")
                }
            }
        }
        File(dir, "gps.csv").bufferedWriter().use { w ->
            w.write("sessao_id,timestamp,lat,lon,precisao_m,velocidade_ms,rumo_graus,altitude_m\n")
            sdb.rawQuery("SELECT * FROM pontos_gps ORDER BY t_ms", null).use { c ->
                while (c.moveToNext()) {
                    fun l(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
                    fun d(col: String) = c.getDouble(c.getColumnIndexOrThrow(col))
                    w.write("${l("sessao_id")},${ts(l("t_ms"))},${d("lat")},${d("lon")}," +
                        "${d("precisao_m")},${d("velocidade_ms")},${d("rumo_graus")},${d("altitude_m")}\n")
                }
            }
        }
        File(dir, "obd.csv").bufferedWriter().use { w ->
            w.write("sessao_id,timestamp,rpm,velocidade_kmh,litros_hora,metodo,valores_json\n")
            sdb.rawQuery("SELECT * FROM amostras_obd ORDER BY t_ms", null).use { c ->
                while (c.moveToNext()) {
                    fun l(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
                    fun d(col: String) = c.getDouble(c.getColumnIndexOrThrow(col))
                    val json = (c.getString(c.getColumnIndexOrThrow("valores_json")) ?: "")
                        .replace("\"", "\"\"")
                    w.write("${l("sessao_id")},${ts(l("t_ms"))},${d("rpm")},${d("velocidade_kmh")}," +
                        "${d("litros_hora")},${c.getString(c.getColumnIndexOrThrow("metodo"))},\"$json\"\n")
                }
            }
        }
        return dir
    }
}

/**
 * v0.4: pacote de UMA sessão (rota) para envio automático — mesmos três
 * CSVs e colunas da exportação manual, filtrados pela sessão, dentro de um
 * .zip nomeado por data/rota. É o que entra na fila de envio.
 */
fun Exporter.exportarSessaoZip(ctx: Context, db: Db, sessaoId: Long): File {
    val inicioMs = db.inicioSessao(sessaoId)
    val dir = File(ctx.getExternalFilesDir(null), "pacotes")
    dir.mkdirs()
    val zipFile = File(dir, FilaEnvioLogica.nomePacote(inicioMs, sessaoId))
    val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
    fun ts(ms: Long) = if (ms > 0) fmt.format(Date(ms)) else ""
    val sdb = db.readableDatabase
    val arg = arrayOf(sessaoId.toString())

    fun viagens(): String {
        val sb = StringBuilder(
            "sessao_id,inicio,fim,simulada,adaptador,metodo_consumo,litros_estimados,km_obd,km_gps,tempo_parado_transito_s,tempo_motor_desligado_s,pids_suportados\n")
        sdb.rawQuery("SELECT * FROM sessoes WHERE id=?", arg).use { c ->
            while (c.moveToNext()) {
                fun s(col: String) = c.getString(c.getColumnIndexOrThrow(col)) ?: ""
                fun l(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
                fun d(col: String) = c.getDouble(c.getColumnIndexOrThrow(col))
                sb.append("${l("id")},${ts(l("inicio_ms"))},${ts(l("fim_ms"))},${l("simulada")}," +
                    "\"${s("adaptador")}\",${s("metodo_consumo")},${d("litros_estimados")}," +
                    "${d("km_obd")},${d("km_gps")},${l("tempo_parado_transito_ms") / 1000}," +
                    "${l("tempo_motor_desligado_ms") / 1000},\"${s("pids_suportados")}\"\n")
            }
        }
        return sb.toString()
    }
    fun gps(): String {
        val sb = StringBuilder("sessao_id,timestamp,lat,lon,precisao_m,velocidade_ms,rumo_graus,altitude_m\n")
        sdb.rawQuery("SELECT * FROM pontos_gps WHERE sessao_id=? ORDER BY t_ms", arg).use { c ->
            while (c.moveToNext()) {
                fun l(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
                fun d(col: String) = c.getDouble(c.getColumnIndexOrThrow(col))
                sb.append("${l("sessao_id")},${ts(l("t_ms"))},${d("lat")},${d("lon")}," +
                    "${d("precisao_m")},${d("velocidade_ms")},${d("rumo_graus")},${d("altitude_m")}\n")
            }
        }
        return sb.toString()
    }
    fun obd(): String {
        val sb = StringBuilder("sessao_id,timestamp,rpm,velocidade_kmh,litros_hora,metodo,valores_json\n")
        sdb.rawQuery("SELECT * FROM amostras_obd WHERE sessao_id=? ORDER BY t_ms", arg).use { c ->
            while (c.moveToNext()) {
                fun l(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
                fun d(col: String) = c.getDouble(c.getColumnIndexOrThrow(col))
                val json = (c.getString(c.getColumnIndexOrThrow("valores_json")) ?: "")
                    .replace("\"", "\"\"")
                sb.append("${l("sessao_id")},${ts(l("t_ms"))},${d("rpm")},${d("velocidade_kmh")}," +
                    "${d("litros_hora")},${c.getString(c.getColumnIndexOrThrow("metodo"))},\"$json\"\n")
            }
        }
        return sb.toString()
    }

    java.util.zip.ZipOutputStream(zipFile.outputStream().buffered()).use { zip ->
        for ((nome, conteudo) in listOf(
            "viagens.csv" to viagens(), "gps.csv" to gps(), "obd.csv" to obd())) {
            zip.putNextEntry(java.util.zip.ZipEntry(nome))
            zip.write(conteudo.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }
    return zipFile
}
