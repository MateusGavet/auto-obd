package com.mateus.obdmeriva

import com.mateus.obdmeriva.auto.AcaoRota
import com.mateus.obdmeriva.auto.EstadoRota
import com.mateus.obdmeriva.auto.RouteStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regra do Mateus: gravar somente com o veículo (conexão ELM327 + motor). */
class RouteStateMachineTest {

    @Test fun semElmNuncaGrava() {
        val m = RouteStateMachine()
        // A pé/de carona: sem conexão, leitura de ECU nem existe; tempo passa.
        assertEquals(AcaoRota.NENHUMA, m.aoLerEcu(motorLigado = true))
        assertEquals(AcaoRota.NENHUMA, m.aoPassarTempo(10_000_000))
        assertEquals(EstadoRota.AGUARDANDO_ELM, m.estado)
        assertFalse(m.gravando)
    }

    @Test fun conectadoSemMotorNaoAbreRota() {
        val m = RouteStateMachine()
        assertEquals(AcaoRota.NENHUMA, m.aoConectarElm())
        // ELM tem energia constante: conectado com ignição desligada não grava.
        assertEquals(AcaoRota.NENHUMA, m.aoLerEcu(motorLigado = false))
        assertEquals(EstadoRota.CONECTADO_SEM_MOTOR, m.estado)
        assertFalse(m.gravando)
    }

    @Test fun motorLigadoAbreRota() {
        val m = RouteStateMachine()
        m.aoConectarElm()
        assertEquals(AcaoRota.INICIAR_GRAVACAO, m.aoLerEcu(motorLigado = true))
        assertEquals(EstadoRota.GRAVANDO, m.estado)
        assertTrue(m.gravando)
    }

    @Test fun motorDesligadoNoMeioNaoFechaRota() {
        val m = RouteStateMachine()
        m.aoConectarElm(); m.aoLerEcu(true)
        // Semáforo/parada com ELM conectado: RPM zerado não encerra.
        assertEquals(AcaoRota.NENHUMA, m.aoLerEcu(motorLigado = false))
        assertEquals(EstadoRota.GRAVANDO, m.estado)
    }

    @Test fun quedaBreveReconectaNaMesmaRota() {
        val m = RouteStateMachine(toleranciaQuedaMs = 90_000)
        m.aoConectarElm(); m.aoLerEcu(true)
        assertEquals(AcaoRota.NENHUMA, m.aoDesconectarElm(1_000))
        assertEquals(EstadoRota.QUEDA_TOLERADA, m.estado)
        assertEquals(AcaoRota.NENHUMA, m.aoPassarTempo(1_000 + 89_000))
        assertEquals(AcaoRota.NENHUMA, m.aoConectarElm()) // mesma rota, sem reabrir
        assertEquals(EstadoRota.GRAVANDO, m.estado)
    }

    @Test fun quedaLongaEncerraEEnfileira() {
        val m = RouteStateMachine(toleranciaQuedaMs = 90_000)
        m.aoConectarElm(); m.aoLerEcu(true)
        m.aoDesconectarElm(5_000)
        assertEquals(AcaoRota.NENHUMA, m.aoPassarTempo(5_000 + 89_999))
        assertEquals(AcaoRota.ENCERRAR_E_ENFILEIRAR, m.aoPassarTempo(5_000 + 90_000))
        assertEquals(EstadoRota.AGUARDANDO_ELM, m.estado)
        // Não encerra duas vezes.
        assertEquals(AcaoRota.NENHUMA, m.aoPassarTempo(5_000 + 200_000))
    }

    @Test fun desconectarAntesDoMotorNaoEnfileiraNada() {
        val m = RouteStateMachine()
        m.aoConectarElm()
        assertEquals(AcaoRota.NENHUMA, m.aoDesconectarElm(0))
        assertEquals(EstadoRota.AGUARDANDO_ELM, m.estado)
        assertEquals(AcaoRota.NENHUMA, m.aoPassarTempo(1_000_000))
    }

    @Test fun paradaManualEncerraRotaAberta() {
        val m = RouteStateMachine()
        assertEquals(AcaoRota.NENHUMA, m.aoPararManual()) // sem rota: nada
        m.aoConectarElm(); m.aoLerEcu(true)
        assertEquals(AcaoRota.ENCERRAR_E_ENFILEIRAR, m.aoPararManual())
        assertEquals(EstadoRota.AGUARDANDO_ELM, m.estado)
    }
}
