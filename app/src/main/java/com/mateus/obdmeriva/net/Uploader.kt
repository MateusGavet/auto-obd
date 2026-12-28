package com.mateus.obdmeriva.net

import android.content.Context
import com.mateus.obdmeriva.auto.Prefs
import com.mateus.obdmeriva.data.ItemFila
import com.mateus.obdmeriva.data.UploadQueue
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Envio automático dos pacotes de rota. Dois canais, custo zero:
 *
 * 1) **Google Drive (preferido)** — upload REST com OAuth (escopo
 *    `drive.file`, só arquivos criados pelo app) para a pasta
 *    "OBD Meriva Rotas" na conta do Mateus. O Pit lê pelo conector Drive.
 *    Passo único dele: criar o client ID OAuth (instruções no README) e
 *    tocar "Conectar Drive" uma vez.
 * 2) **HTTP POST com token** — receptor `tools/receptor_rotas.py` rodando
 *    no PC dele, alcançado pelo Tailscale do celular. A VM do Pit não
 *    aceita conexões de entrada (cliente Tailscale só de saída), por isso
 *    o receptor fica no PC e o Pit busca os pacotes de lá via SSH.
 *
 * Sem canal configurado, os pacotes ficam na fila local (nada se perde) e
 * a tela mostra quantos estão pendentes.
 */
object Uploader {

    sealed class Resultado {
        object Ok : Resultado()
        data class Falha(val erro: String) : Resultado()
        object SemCanal : Resultado()
    }

    /** Tenta enviar todos os itens prontos da fila. Retorna quantos saíram. */
    fun processarFila(ctx: Context, fila: UploadQueue): Int {
        var enviados = 0
        for (item in fila.prontos(System.currentTimeMillis())) {
            when (val r = enviarUm(ctx, item.arquivo)) {
                is Resultado.Ok -> { fila.registrarSucesso(item); enviados++ }
                is Resultado.Falha ->
                    fila.registrarFalha(item, System.currentTimeMillis(), r.erro)
                is Resultado.SemCanal -> return enviados // não adianta insistir
            }
        }
        return enviados
    }

    fun enviarUm(ctx: Context, arquivo: File): Resultado {
        val erros = mutableListOf<String>()
        var algumCanal = false
        if (DriveAuth.conectado(ctx)) {
            algumCanal = true
            val r = runCatching { enviarDrive(ctx, arquivo) }
            if (r.isSuccess) return Resultado.Ok
            erros += "Drive: ${r.exceptionOrNull()?.message}"
        }
        val url = Prefs.urlEnvio(ctx)
        if (url.isNotBlank()) {
            algumCanal = true
            val r = runCatching { enviarHttp(url, Prefs.tokenEnvio(ctx), arquivo) }
            if (r.isSuccess) return Resultado.Ok
            erros += "HTTP: ${r.exceptionOrNull()?.message}"
        }
        return if (algumCanal) Resultado.Falha(erros.joinToString(" · "))
        else Resultado.SemCanal
    }

    // ---- Canal HTTP (receptor no PC via Tailscale) ----
    private fun enviarHttp(url: String, token: String, arquivo: File) {
        val boundary = "----obdmeriva${System.currentTimeMillis()}"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15_000; conn.readTimeout = 60_000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        conn.outputStream.use { out ->
            out.write(("--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"pacote\"; filename=\"${arquivo.name}\"\r\n" +
                "Content-Type: application/zip\r\n\r\n").toByteArray())
            arquivo.inputStream().use { it.copyTo(out) }
            out.write("\r\n--$boundary--\r\n".toByteArray())
        }
        val code = conn.responseCode
        if (code !in 200..299) throw IllegalStateException("HTTP $code")
    }

    // ---- Canal Google Drive (REST, escopo drive.file) ----
    private fun enviarDrive(ctx: Context, arquivo: File) {
        val token = DriveAuth.accessToken(ctx)
            ?: throw IllegalStateException("sem token (reconectar Drive)")
        val pastaId = pastaDrive(ctx, token)
        val boundary = "----obdmeriva${System.currentTimeMillis()}"
        val meta = JSONObject()
            .put("name", arquivo.name)
            .put("parents", org.json.JSONArray().put(pastaId))
            .toString()
        val conn = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
            .openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15_000; conn.readTimeout = 120_000
        conn.doOutput = true
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        conn.outputStream.use { out ->
            out.write(("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" +
                "$meta\r\n--$boundary\r\nContent-Type: application/zip\r\n\r\n").toByteArray())
            arquivo.inputStream().use { it.copyTo(out) }
            out.write("\r\n--$boundary--\r\n".toByteArray())
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            val corpo = runCatching { conn.errorStream?.readBytes()?.decodeToString() }.getOrNull()
            throw IllegalStateException("Drive HTTP $code ${corpo?.take(120) ?: ""}")
        }
    }

    /** Acha (ou cria) a pasta "OBD Meriva Rotas" e guarda o ID. */
    private fun pastaDrive(ctx: Context, token: String): String {
        Prefs.drivePastaId(ctx)?.let { return it }
        val q = URLEncoder.encode(
            "name='OBD Meriva Rotas' and mimeType='application/vnd.google-apps.folder' and trashed=false",
            "UTF-8")
        val busca = URL("https://www.googleapis.com/drive/v3/files?q=$q&fields=files(id)")
            .openConnection() as HttpURLConnection
        busca.setRequestProperty("Authorization", "Bearer $token")
        busca.connectTimeout = 15_000; busca.readTimeout = 30_000
        if (busca.responseCode in 200..299) {
            val files = JSONObject(busca.inputStream.readBytes().decodeToString())
                .optJSONArray("files")
            if (files != null && files.length() > 0) {
                val id = files.getJSONObject(0).getString("id")
                Prefs.setDrivePastaId(ctx, id); return id
            }
        }
        val criar = URL("https://www.googleapis.com/drive/v3/files")
            .openConnection() as HttpURLConnection
        criar.requestMethod = "POST"; criar.doOutput = true
        criar.connectTimeout = 15_000; criar.readTimeout = 30_000
        criar.setRequestProperty("Authorization", "Bearer $token")
        criar.setRequestProperty("Content-Type", "application/json")
        criar.outputStream.use {
            it.write(JSONObject().put("name", "OBD Meriva Rotas")
                .put("mimeType", "application/vnd.google-apps.folder")
                .toString().toByteArray())
        }
        if (criar.responseCode !in 200..299)
            throw IllegalStateException("criar pasta Drive HTTP ${criar.responseCode}")
        val id = JSONObject(criar.inputStream.readBytes().decodeToString()).getString("id")
        Prefs.setDrivePastaId(ctx, id)
        return id
    }
}
