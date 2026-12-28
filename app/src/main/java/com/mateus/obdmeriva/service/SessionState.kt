package com.mateus.obdmeriva.service

import com.mateus.obdmeriva.obd.MetodoConsumo

/** Estado ao vivo da sessão, publicado pelo LoggingService e lido pela tela. */
data class LiveState(
    val rodando: Boolean = false,
    /** Tentativa de conexão em andamento (feedback imediato na tela). */
    val conectando: Boolean = false,
    val simulada: Boolean = false,
    val status: String = "Desconectado",
    val velocidadeKmh: Double = 0.0,
    val rpm: Double = 0.0,
    val litrosHoraAtual: Double = 0.0,      // janela móvel de 5 s
    val kmPorLitroAtual: Double? = null,    // janela de 5 s, quando em movimento
    val kmPorLitroSessao: Double? = null,
    val litrosSessao: Double = 0.0,
    val kmSessao: Double = 0.0,
    val metodo: MetodoConsumo = MetodoConsumo.INDISPONIVEL,
    val lat: Double? = null,
    val lon: Double? = null,
    val precisaoGpsM: Float? = null,
    val pidsSuportados: Int = 0,
    val valores: Map<String, Double> = emptyMap(),
    // v0.4 automação
    val automacaoLigada: Boolean = false,
    val estadoRota: String = "AGUARDANDO_ELM",
    val filaPendente: Int = 0,
    val ultimaRota: String? = null,
)

object SessionState {
    @Volatile var atual: LiveState = LiveState()
    /** Trajeto da sessão (lat, lon) para desenhar no mapa provisório. */
    val trajeto: MutableList<Pair<Double, Double>> = mutableListOf()
    fun publicar(novo: LiveState) { atual = novo }
}
