package com.mateus.obdmeriva.auto

/**
 * Lógica pura do fluxo de conexão/permissões (v0.4.1, correção do bug
 * "apertar Conectar nada acontece / selecionar o OBD não registra").
 *
 * Causa do bug na v0.4: um único portão exigia localização precisa +
 * BLUETOOTH_CONNECT + notificações TODAS concedidas para qualquer botão
 * (Definir ELM327, Connect, Demo, automação). Negando qualquer uma
 * (ex.: localização aproximada ou notificações), o clique nunca executava
 * a ação — só re-pedia permissão ou mostrava um aviso genérico. Além
 * disso, um único slot de callback era sobrescrito entre pedidos.
 *
 * Regra nova: cada ação pede só o que precisa. Notificações NUNCA
 * bloqueiam. Localização não bloqueia definir/conectar (sem ela, o OBD
 * conecta e grava; só o GPS fica sem pontos, com aviso). A única
 * permissão que bloqueia definir/conectar/automação é a de Bluetooth
 * (Android 12+), porque sem ela o Android nem lista os pareados.
 */
object FluxoConexao {
    const val PERM_LOCALIZACAO = "android.permission.ACCESS_FINE_LOCATION"
    const val PERM_LOCALIZACAO_BG = "android.permission.ACCESS_BACKGROUND_LOCATION"
    const val PERM_BT_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val PERM_BT_SCAN = "android.permission.BLUETOOTH_SCAN"
    const val PERM_NOTIFICACOES = "android.permission.POST_NOTIFICATIONS"

    enum class Acao { DEFINIR_ELM, CONECTAR_MANUAL, DEMO, AUTOMACAO }

    /** Permissões sem as quais a ação não pode executar de jeito nenhum. */
    fun obrigatorias(acao: Acao, sdk: Int): List<String> = when (acao) {
        Acao.DEFINIR_ELM, Acao.CONECTAR_MANUAL, Acao.AUTOMACAO ->
            if (sdk >= 31) listOf(PERM_BT_CONNECT) else emptyList()
        Acao.DEMO -> emptyList()
    }

    /** Permissões solicitadas junto, mas cuja negação só gera aviso. */
    fun opcionais(acao: Acao, sdk: Int): List<String> {
        val lista = mutableListOf<String>()
        when (acao) {
            Acao.CONECTAR_MANUAL, Acao.DEMO, Acao.AUTOMACAO -> lista += PERM_LOCALIZACAO
            Acao.DEFINIR_ELM -> Unit
        }
        if (sdk >= 33) lista += PERM_NOTIFICACOES
        return lista
    }

    data class Avaliacao(
        val podeExecutar: Boolean,
        val faltandoObrigatorias: List<String>,
        val faltandoOpcionais: List<String>,
    )

    fun avaliar(acao: Acao, sdk: Int, concedidas: Set<String>): Avaliacao {
        val faltObrig = obrigatorias(acao, sdk).filter { it !in concedidas }
        val faltOpc = opcionais(acao, sdk).filter { it !in concedidas }
        return Avaliacao(faltObrig.isEmpty(), faltObrig, faltOpc)
    }

    /** Nome amigável da permissão para a mensagem ao usuário. */
    fun nomePermissao(perm: String): String = when (perm) {
        PERM_BT_CONNECT, PERM_BT_SCAN -> "Dispositivos por perto (Bluetooth)"
        PERM_LOCALIZACAO -> "Localização precisa"
        PERM_LOCALIZACAO_BG -> "Localização o tempo todo"
        PERM_NOTIFICACOES -> "Notificações"
        else -> perm.substringAfterLast('.')
    }

    /** Rótulo do dispositivo salvo mostrado na tela (nome + MAC). */
    fun rotuloDispositivo(nome: String?, mac: String?): String = when {
        mac.isNullOrBlank() -> "não definido"
        nome.isNullOrBlank() -> mac
        else -> "$nome ($mac)"
    }

    /**
     * Traduz a falha de conexão SPP numa mensagem acionável.
     * [erro] é a mensagem/classe da exceção (ou null em timeout).
     */
    fun mensagemErroConexao(erro: String?, timeout: Boolean): String = when {
        timeout ->
            "Não conectou: o ELM327 não respondeu no tempo limite. " +
                "Confira se ele está plugado na Meriva, ignição ligada e celular perto do carro."
        erro == null ->
            "Não conectou no OBD (sem detalhe do Android). Tente de novo com a ignição ligada."
        erro.contains("permission", ignoreCase = true) ||
            erro.contains("SecurityException", ignoreCase = true) ->
            "Não conectou: falta a permissão de Bluetooth. " +
                "Libere em Configurações → Apps → OBD Meriva → Permissões → Dispositivos por perto."
        erro.contains("read failed", ignoreCase = true) ||
            erro.contains("socket closed", ignoreCase = true) ||
            erro.contains("connection reset", ignoreCase = true) ->
            "Não conectou: o adaptador recusou/fechou a conexão ($erro). " +
                "Despareie e pareie de novo o ELM327 no Android (PIN 1234 ou 0000), com a ignição ligada."
        else ->
            "Não conectou no OBD: $erro. Confira ignição ligada, adaptador plugado e pareado."
    }
}
