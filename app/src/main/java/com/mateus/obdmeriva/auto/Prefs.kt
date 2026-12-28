package com.mateus.obdmeriva.auto

import android.content.Context

/** Configuração persistente da automação (SharedPreferences). */
object Prefs {
    private const val NOME = "automacao"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(NOME, Context.MODE_PRIVATE)

    /** Automação ligada pelo Mateus (vigia roda após boot/abertura). */
    fun automacaoLigada(ctx: Context): Boolean = sp(ctx).getBoolean("automacao", false)
    fun setAutomacaoLigada(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean("automacao", v).apply()

    /** Perfil do veículo (genérico): nome, cilindrada e combustível.
     * Padrão é o carro do Mateus; qualquer veículo OBD2 funciona trocando aqui. */
    fun nomeVeiculo(ctx: Context): String =
        sp(ctx).getString("veiculo_nome", "Meu veículo") ?: "Meu veículo"
    fun cilindradaL(ctx: Context): Double =
        sp(ctx).getFloat("veiculo_cilindrada", 1.4f).toDouble()
    /** gasolina | etanol | flex | diesel */
    fun combustivel(ctx: Context): String =
        sp(ctx).getString("veiculo_combustivel", "flex") ?: "flex"
    fun setVeiculo(ctx: Context, nome: String, cilindradaL: Double, combustivel: String) =
        sp(ctx).edit()
            .putString("veiculo_nome", nome.trim().ifBlank { "Meu veículo" })
            .putFloat("veiculo_cilindrada", cilindradaL.toFloat())
            .putString("veiculo_combustivel", combustivel.trim().lowercase())
            .apply()

    /** MAC do ELM327 do veículo, escolhido uma única vez na tela. */
    fun elmMac(ctx: Context): String? = sp(ctx).getString("elm_mac", null)
    fun elmNome(ctx: Context): String? = sp(ctx).getString("elm_nome", null)
    /**
     * Salva o ELM327 escolhido com commit() síncrono e devolve se gravou.
     * (v0.4.1: antes era apply() sem confirmação nem leitura de volta —
     * selecionar parecia "não registrar" quando o fluxo morria antes.)
     */
    fun setElm(ctx: Context, mac: String, nome: String?): Boolean =
        sp(ctx).edit().putString("elm_mac", mac).putString("elm_nome", nome).commit() &&
            elmMac(ctx) == mac

    /**
     * Canal HTTP (receptor no PC via Tailscale): URL completa do POST e
     * token compartilhado. Vazio = canal desligado.
     */
    fun urlEnvio(ctx: Context): String = sp(ctx).getString("url_envio", "") ?: ""
    fun tokenEnvio(ctx: Context): String = sp(ctx).getString("token_envio", "") ?: ""
    fun setEnvioHttp(ctx: Context, url: String, token: String) =
        sp(ctx).edit().putString("url_envio", url.trim())
            .putString("token_envio", token.trim()).apply()

    /**
     * OAuth do Google Drive: client ID Android do projeto GavetRecorder,
     * embutido (pedido do Mateus 27/12/2026: nada manual, vai automático).
     * Não é segredo: identifica pacote+assinatura. Campo em Configurar
     * envio continua existindo só para trocar, se um dia precisar.
     */
    // Client ID cifrado (XOR+Base64, chave derivada do pacote): não fica
    // legível no código/repo. Ofuscação, não segredo — o ID só funciona
    // com este pacote+assinatura de qualquer forma.
    private const val DRIVE_CLIENT_ID_CIFRADO =
        "KOp8HE+p9dHQgG/p9zpxfhcy3uEcgA5hhHFJCIht3Qp1uHwVCOmkkYHfP72jez5pDyDf+AjXUDOAJl4KgnrUF3euIUsMt6OMjg=="
    val DRIVE_CLIENT_ID_PADRAO: String by lazy {
        val chave = java.security.MessageDigest.getInstance("SHA-256")
            .digest("obd-meriva|com.mateus.obdmeriva|gavet".toByteArray())
        val bytes = android.util.Base64.decode(DRIVE_CLIENT_ID_CIFRADO, android.util.Base64.DEFAULT)
        String(ByteArray(bytes.size) { i ->
            (bytes[i].toInt() xor chave[i % chave.size].toInt()).toByte()
        })
    }
    fun driveClientId(ctx: Context): String =
        sp(ctx).getString("drive_client_id", "")?.takeIf { it.isNotBlank() }
            ?: DRIVE_CLIENT_ID_PADRAO
    fun setDriveClientId(ctx: Context, v: String) =
        sp(ctx).edit().putString("drive_client_id", v.trim()).apply()

    /** Estado do AppAuth (refresh token etc.), serializado em JSON. */
    fun driveAuthState(ctx: Context): String? = sp(ctx).getString("drive_auth_state", null)
    fun setDriveAuthState(ctx: Context, v: String?) =
        sp(ctx).edit().putString("drive_auth_state", v).apply()

    /** ID da pasta "OBD Meriva Rotas" no Drive (cache). */
    fun drivePastaId(ctx: Context): String? = sp(ctx).getString("drive_pasta_id", null)
    fun setDrivePastaId(ctx: Context, v: String?) =
        sp(ctx).edit().putString("drive_pasta_id", v).apply()
}
