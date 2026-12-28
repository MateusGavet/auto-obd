package com.mateus.obdmeriva.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/**
 * Banco local (SQLite direto, sem ORM nesta v0).
 * Guarda TODOS os valores OBD lidos por amostra (JSON nome->valor), os pontos
 * GPS brutos (sem suavização, sem ponto inventado) e o resumo da sessão com
 * o método de cálculo de consumo usado — base da exportação para análise.
 */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "obd_meriva.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE sessoes(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                inicio_ms INTEGER, fim_ms INTEGER,
                simulada INTEGER, adaptador TEXT, pids_suportados TEXT,
                metodo_consumo TEXT, litros_estimados REAL, km_obd REAL, km_gps REAL,
                tempo_parado_transito_ms INTEGER, tempo_motor_desligado_ms INTEGER)"""
        )
        db.execSQL(
            """CREATE TABLE amostras_obd(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                sessao_id INTEGER, t_ms INTEGER,
                rpm REAL, velocidade_kmh REAL, litros_hora REAL, metodo TEXT,
                valores_json TEXT)"""
        )
        db.execSQL(
            """CREATE TABLE pontos_gps(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                sessao_id INTEGER, t_ms INTEGER,
                lat REAL, lon REAL, precisao_m REAL, velocidade_ms REAL, rumo_graus REAL, altitude_m REAL)"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_obd_sessao ON amostras_obd(sessao_id, t_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_gps_sessao ON pontos_gps(sessao_id, t_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        // v0.4: índices para exportação por sessão e recuperação de sessão
        // aberta após queda do app (fim_ms NULL = não fechada).
        if (old < 2) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_obd_sessao ON amostras_obd(sessao_id, t_ms)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_gps_sessao ON pontos_gps(sessao_id, t_ms)")
        }
    }

    fun novaSessao(simulada: Boolean, adaptador: String, pidsSuportados: Set<Int>): Long =
        writableDatabase.insert("sessoes", null, ContentValues().apply {
            put("inicio_ms", System.currentTimeMillis())
            put("simulada", if (simulada) 1 else 0)
            put("adaptador", adaptador)
            put("pids_suportados", pidsSuportados.sorted().joinToString(",") { "%02X".format(it) })
        })

    fun gravarAmostra(sessaoId: Long, tMs: Long, valores: Map<String, Double>, litrosHora: Double, metodo: String,
                      textos: Map<String, String> = emptyMap()) {
        writableDatabase.insert("amostras_obd", null, ContentValues().apply {
            put("sessao_id", sessaoId); put("t_ms", tMs)
            put("rpm", valores["rpm"]); put("velocidade_kmh", valores["velocidade"])
            put("litros_hora", litrosHora); put("metodo", metodo)
            val json = JSONObject(valores)
            for ((k, v) in textos) json.put(k, v)
            put("valores_json", json.toString())
        })
    }

    fun gravarGps(sessaoId: Long, tMs: Long, lat: Double, lon: Double, precisao: Float,
                  velocidadeMs: Float, rumo: Float, altitude: Double) {
        writableDatabase.insert("pontos_gps", null, ContentValues().apply {
            put("sessao_id", sessaoId); put("t_ms", tMs)
            put("lat", lat); put("lon", lon); put("precisao_m", precisao)
            put("velocidade_ms", velocidadeMs); put("rumo_graus", rumo); put("altitude_m", altitude)
        })
    }

    fun fecharSessao(id: Long, metodo: String, litros: Double, kmObd: Double, kmGps: Double,
                     paradoTransitoMs: Long, motorDesligadoMs: Long) {
        writableDatabase.update("sessoes", ContentValues().apply {
            put("fim_ms", System.currentTimeMillis()); put("metodo_consumo", metodo)
            put("litros_estimados", litros); put("km_obd", kmObd); put("km_gps", kmGps)
            put("tempo_parado_transito_ms", paradoTransitoMs)
            put("tempo_motor_desligado_ms", motorDesligadoMs)
        }, "id=?", arrayOf(id.toString()))
    }
}

/** Consultas da v0.4 (automação): última rota e sessões órfãs. */
fun Db.ultimaSessaoFechada(): Triple<Long, Long, Long>? {
    readableDatabase.rawQuery(
        "SELECT id, inicio_ms, fim_ms FROM sessoes WHERE fim_ms IS NOT NULL AND fim_ms > 0 " +
            "ORDER BY fim_ms DESC LIMIT 1", null).use { c ->
        return if (c.moveToNext()) Triple(c.getLong(0), c.getLong(1), c.getLong(2)) else null
    }
}

/** Sessões que ficaram abertas (app morreu no meio): fechar e enfileirar. */
fun Db.sessoesAbertas(): List<Long> {
    val ids = mutableListOf<Long>()
    readableDatabase.rawQuery(
        "SELECT id FROM sessoes WHERE fim_ms IS NULL OR fim_ms = 0", null).use { c ->
        while (c.moveToNext()) ids += c.getLong(0)
    }
    return ids
}

fun Db.inicioSessao(id: Long): Long {
    readableDatabase.rawQuery("SELECT inicio_ms FROM sessoes WHERE id=?",
        arrayOf(id.toString())).use { c ->
        return if (c.moveToFirst()) c.getLong(0) else 0L
    }
}

/** Resumo de uma rota gravada, para a aba de rotas. */
data class RotaResumo(
    val id: Long, val inicioMs: Long, val fimMs: Long?, val simulada: Boolean,
    val litros: Double, val kmObd: Double, val kmGps: Double,
    val paradoTransitoMs: Long, val pontosGps: Int,
)

fun Db.listarRotas(limite: Int = 100): List<RotaResumo> {
    val out = mutableListOf<RotaResumo>()
    readableDatabase.rawQuery(
        """SELECT s.id, s.inicio_ms, s.fim_ms, s.simulada, s.litros_estimados,
                  s.km_obd, s.km_gps, s.tempo_parado_transito_ms,
                  (SELECT COUNT(*) FROM pontos_gps g WHERE g.sessao_id = s.id)
           FROM sessoes s ORDER BY s.inicio_ms DESC LIMIT ?""",
        arrayOf(limite.toString())).use { c ->
        while (c.moveToNext()) out += RotaResumo(
            id = c.getLong(0), inicioMs = c.getLong(1),
            fimMs = if (c.isNull(2)) null else c.getLong(2),
            simulada = c.getInt(3) == 1,
            litros = if (c.isNull(4)) 0.0 else c.getDouble(4),
            kmObd = if (c.isNull(5)) 0.0 else c.getDouble(5),
            kmGps = if (c.isNull(6)) 0.0 else c.getDouble(6),
            paradoTransitoMs = if (c.isNull(7)) 0 else c.getLong(7),
            pontosGps = c.getInt(8))
    }
    return out
}

fun Db.pontosDaRota(sessaoId: Long): List<Pair<Double, Double>> {
    val out = mutableListOf<Pair<Double, Double>>()
    readableDatabase.rawQuery(
        "SELECT lat, lon FROM pontos_gps WHERE sessao_id = ? ORDER BY t_ms",
        arrayOf(sessaoId.toString())).use { c ->
        while (c.moveToNext()) out += c.getDouble(0) to c.getDouble(1)
    }
    return out
}

/** Apaga todo o histórico de rotas (sessões, amostras e pontos GPS). */
fun Db.apagarTodasRotas(): Int {
    val db = writableDatabase
    db.delete("amostras_obd", null, null)
    db.delete("pontos_gps", null, null)
    return db.delete("sessoes", null, null)
}
