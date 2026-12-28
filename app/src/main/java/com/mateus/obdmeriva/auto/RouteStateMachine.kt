package com.mateus.obdmeriva.auto

/**
 * Máquina de estados da automação (lógica pura, testada).
 *
 * Regra do Mateus (27/12/2026): gravar SOMENTE com o veículo. O gatilho é a
 * conexão Bluetooth com o ELM327 da Meriva — nada de movimento/atividade.
 * A pé ou de carona, sem conexão OBD, nenhuma rota é gravada.
 *
 * Refinamento necessário: o ELM327 recebe energia constante da porta OBD
 * (pino 16) mesmo com a ignição desligada, então "conectado" sozinho não
 * significa "dirigindo". A rota só ABRE quando a ECU responde com motor
 * ligado (RPM > 0 ou velocidade > 0). Depois de aberta, ela só FECHA na
 * desconexão do ELM327 (com tolerância a queda breve de Bluetooth) — RPM
 * zerado no meio (semáforo, motor desligado numa parada curta com o ELM
 * ainda conectado) NÃO encerra a rota.
 */
enum class EstadoRota {
    /** Sem conexão com o ELM327: vigiando, nada é gravado. */
    AGUARDANDO_ELM,
    /** Conectado no ELM327, mas motor ainda não ligou: nada é gravado. */
    CONECTADO_SEM_MOTOR,
    /** Rota aberta: gravando GPS + OBD. */
    GRAVANDO,
    /** Bluetooth caiu no meio da rota: tolerância antes de encerrar. */
    QUEDA_TOLERADA,
}

enum class AcaoRota {
    NENHUMA,
    /** Abrir sessão no banco e começar a gravar GPS/OBD. */
    INICIAR_GRAVACAO,
    /** Fechar sessão, empacotar CSVs e enfileirar envio automático. */
    ENCERRAR_E_ENFILEIRAR,
}

class RouteStateMachine(
    /** Janela de tolerância a queda breve de Bluetooth (ms). */
    val toleranciaQuedaMs: Long = 90_000,
) {
    var estado: EstadoRota = EstadoRota.AGUARDANDO_ELM
        private set
    private var quedaDesdeMs: Long = -1

    /** Conexão SPP com o ELM327 estabelecida (ECU ainda não confirmada). */
    fun aoConectarElm(): AcaoRota {
        return when (estado) {
            EstadoRota.AGUARDANDO_ELM -> {
                estado = EstadoRota.CONECTADO_SEM_MOTOR; AcaoRota.NENHUMA
            }
            EstadoRota.QUEDA_TOLERADA -> {
                // Reconectou dentro da janela: continua a MESMA rota.
                estado = EstadoRota.GRAVANDO; quedaDesdeMs = -1; AcaoRota.NENHUMA
            }
            else -> AcaoRota.NENHUMA
        }
    }

    /**
     * Leitura da ECU. [motorLigado] = RPM > 0 ou velocidade > 0.
     * Só abre a rota a partir de CONECTADO_SEM_MOTOR; em GRAVANDO, motor
     * desligado não fecha nada (quem fecha é a desconexão).
     */
    fun aoLerEcu(motorLigado: Boolean): AcaoRota {
        if (estado == EstadoRota.CONECTADO_SEM_MOTOR && motorLigado) {
            estado = EstadoRota.GRAVANDO
            return AcaoRota.INICIAR_GRAVACAO
        }
        return AcaoRota.NENHUMA
    }

    /** Conexão SPP caiu (ou tentativa de reconexão falhou). */
    fun aoDesconectarElm(agoraMs: Long): AcaoRota {
        return when (estado) {
            EstadoRota.CONECTADO_SEM_MOTOR -> {
                estado = EstadoRota.AGUARDANDO_ELM; AcaoRota.NENHUMA
            }
            EstadoRota.GRAVANDO -> {
                estado = EstadoRota.QUEDA_TOLERADA; quedaDesdeMs = agoraMs
                AcaoRota.NENHUMA
            }
            else -> AcaoRota.NENHUMA
        }
    }

    /** Chamado periodicamente pelo vigia; encerra se a tolerância venceu. */
    fun aoPassarTempo(agoraMs: Long): AcaoRota {
        if (estado == EstadoRota.QUEDA_TOLERADA && quedaDesdeMs >= 0 &&
            agoraMs - quedaDesdeMs >= toleranciaQuedaMs
        ) {
            estado = EstadoRota.AGUARDANDO_ELM; quedaDesdeMs = -1
            return AcaoRota.ENCERRAR_E_ENFILEIRAR
        }
        return AcaoRota.NENHUMA
    }

    /** Parada manual de emergência: encerra a rota se houver uma aberta. */
    fun aoPararManual(): AcaoRota {
        val tinhaRota = estado == EstadoRota.GRAVANDO || estado == EstadoRota.QUEDA_TOLERADA
        estado = EstadoRota.AGUARDANDO_ELM; quedaDesdeMs = -1
        return if (tinhaRota) AcaoRota.ENCERRAR_E_ENFILEIRAR else AcaoRota.NENHUMA
    }

    val gravando: Boolean get() = estado == EstadoRota.GRAVANDO || estado == EstadoRota.QUEDA_TOLERADA
}
