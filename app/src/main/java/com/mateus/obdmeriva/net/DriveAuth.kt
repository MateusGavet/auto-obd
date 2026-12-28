package com.mateus.obdmeriva.net

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import com.mateus.obdmeriva.auto.Prefs
import org.json.JSONObject

/**
 * Autorização do Google Drive pelo popup NATIVO do Android (Play services
 * Identity Authorization API): lista as contas do aparelho, sem navegador.
 * O fluxo web/PKCE com client ID tipo Android é recusado pelo Google
 * (Erro 400 invalid_request, confirmado no aparelho em 27/12/2026).
 *
 * Escopo mínimo drive.file. O client ID Android (pacote + SHA-1) continua
 * sendo a identidade do app no Google Cloud; o Play services resolve a
 * conta escolhida e renova o access token silenciosamente nas próximas
 * vezes (sem refresh token guardado no app).
 */
object DriveAuth {
    const val REQ_AUTH = 4711
    private const val ESCOPO = "https://www.googleapis.com/auth/drive.file"

    private fun pedido(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(ESCOPO))).build()

    fun conectado(ctx: Context): Boolean =
        Prefs.driveAuthState(ctx)?.let {
            runCatching { JSONObject(it).optString("access_token").isNotBlank() }
                .getOrDefault(false)
        } == true

    private fun salvarToken(ctx: Context, token: String) {
        // Access token do Play services dura ~1 h; margem de 50 min e depois
        // renova silencioso em accessToken().
        val t = JSONObject().put("access_token", token)
            .put("expira_em_ms", System.currentTimeMillis() + 50 * 60_000)
        Prefs.setDriveAuthState(ctx, t.toString())
    }

    /** Abre o popup de contas/autorização. False se falta o client ID. */
    fun iniciarLogin(activity: Activity): Boolean {
        if (Prefs.driveClientId(activity).isBlank()) return false
        try {
        Identity.getAuthorizationClient(activity).authorize(pedido())
            .addOnSuccessListener { resultado ->
                if (resultado.hasResolution()) {
                    activity.startIntentSenderForResult(
                        resultado.pendingIntent!!.intentSender, REQ_AUTH,
                        null, 0, 0, 0)
                } else {
                    resultado.accessToken?.let { salvarToken(activity, it) }
                    Toast.makeText(activity, "Drive conectado", Toast.LENGTH_LONG).show()
                    enviarFila(activity)
                }
            }
            .addOnFailureListener { e ->
                Toast.makeText(activity, "Drive: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } catch (e: Throwable) {
            Toast.makeText(activity, "Drive erro: ${e.javaClass.simpleName}: ${e.message}",
                Toast.LENGTH_LONG).show()
        }
        return true
    }

    /** Resultado do popup (MainActivity.onActivityResult). */
    fun tratarResultado(activity: Activity, data: Intent?) {
        try {
            val resultado = Identity.getAuthorizationClient(activity)
                .getAuthorizationResultFromIntent(data)
            val token = resultado.accessToken
            if (token.isNullOrBlank()) {
                Toast.makeText(activity, "Drive: sem token no retorno",
                    Toast.LENGTH_LONG).show(); return
            }
            salvarToken(activity, token)
            Toast.makeText(activity, "Drive conectado", Toast.LENGTH_LONG).show()
            enviarFila(activity)
        } catch (e: Exception) {
            Toast.makeText(activity, "Drive: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun enviarFila(ctx: Context) {
        androidx.core.content.ContextCompat.startForegroundService(
            ctx, Intent(ctx, com.mateus.obdmeriva.service.LoggingService::class.java)
                .setAction(com.mateus.obdmeriva.service.LoggingService.ACAO_ENVIAR_AGORA))
    }

    /**
     * Access token válido; renova silencioso pelo Play services se expirou.
     * BLOQUEIA — chamar fora da thread principal. Null se precisar de popup
     * (consentimento revogado): a fila espera o próximo Conectar Drive.
     */
    fun accessToken(ctx: Context): String? {
        val t = Prefs.driveAuthState(ctx)
            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val atual = t.optString("access_token")
        if (atual.isNotBlank() &&
            System.currentTimeMillis() < t.optLong("expira_em_ms", 0)) return atual
        return runCatching {
            val r = Tasks.await(
                Identity.getAuthorizationClient(ctx).authorize(pedido()))
            if (r.hasResolution()) null
            else r.accessToken?.also { salvarToken(ctx, it) }
        }.getOrNull()
    }

    fun desconectar(ctx: Context) {
        Prefs.setDriveAuthState(ctx, null)
        Prefs.setDrivePastaId(ctx, null)
    }
}
