package com.mateus.obdmeriva

import com.mateus.obdmeriva.auto.FluxoConexao
import com.mateus.obdmeriva.auto.FluxoConexao.Acao
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regressão do bug da v0.4 (27/12/2026): "apertar conectar nada
 * acontece, selecionar o OBD não registra". A causa era o portão único
 * de permissões: localização + Bluetooth + notificações todas exigidas
 * para qualquer botão; negando uma, o clique nunca executava.
 */
class FluxoConexaoTest {
    private val sdkA56 = 35 // Galaxy A56 (Android 15)

    @Test fun definirElmSoExigeBluetooth() {
        assertEquals(
            listOf(FluxoConexao.PERM_BT_CONNECT),
            FluxoConexao.obrigatorias(Acao.DEFINIR_ELM, sdkA56))
        // Sem localização e sem notificações, definir continua liberado.
        val a = FluxoConexao.avaliar(
            Acao.DEFINIR_ELM, sdkA56, setOf(FluxoConexao.PERM_BT_CONNECT))
        assertTrue(a.podeExecutar)
    }

    @Test fun conectarNaoBloqueiaPorLocalizacaoOuNotificacoes() {
        // Cenário do bug: usuário concedeu Bluetooth, negou localização
        // precisa (aproximada) e notificações. Na v0.4 o Connect morria;
        // agora executa, com aviso das opcionais faltantes.
        val a = FluxoConexao.avaliar(
            Acao.CONECTAR_MANUAL, sdkA56, setOf(FluxoConexao.PERM_BT_CONNECT))
        assertTrue(a.podeExecutar)
        assertTrue(FluxoConexao.PERM_LOCALIZACAO in a.faltandoOpcionais)
        assertTrue(FluxoConexao.PERM_NOTIFICACOES in a.faltandoOpcionais)
        assertTrue(a.faltandoObrigatorias.isEmpty())
    }

    @Test fun semBluetoothBloqueiaComMotivo() {
        val a = FluxoConexao.avaliar(
            Acao.CONECTAR_MANUAL, sdkA56,
            setOf(FluxoConexao.PERM_LOCALIZACAO, FluxoConexao.PERM_NOTIFICACOES))
        assertFalse(a.podeExecutar)
        assertEquals(listOf(FluxoConexao.PERM_BT_CONNECT), a.faltandoObrigatorias)
        assertEquals("Dispositivos por perto (Bluetooth)",
            FluxoConexao.nomePermissao(FluxoConexao.PERM_BT_CONNECT))
    }

    @Test fun androidAntigoNaoExigePermissaoDeBluetooth() {
        // Android 11-: BLUETOOTH era permissão normal, sem pedido em runtime.
        assertTrue(FluxoConexao.obrigatorias(Acao.DEFINIR_ELM, 30).isEmpty())
        assertTrue(FluxoConexao.avaliar(Acao.CONECTAR_MANUAL, 30, emptySet()).podeExecutar)
    }

    @Test fun demoNuncaBloqueia() {
        assertTrue(FluxoConexao.avaliar(Acao.DEMO, sdkA56, emptySet()).podeExecutar)
    }

    @Test fun automacaoExigeBluetoothMasNaoNotificacoes() {
        val a = FluxoConexao.avaliar(
            Acao.AUTOMACAO, sdkA56,
            setOf(FluxoConexao.PERM_BT_CONNECT, FluxoConexao.PERM_LOCALIZACAO))
        assertTrue(a.podeExecutar)
        assertEquals(listOf(FluxoConexao.PERM_NOTIFICACOES), a.faltandoOpcionais)
    }

    @Test fun rotuloDoDispositivoSalvo() {
        assertEquals("não definido", FluxoConexao.rotuloDispositivo(null, null))
        assertEquals("AA:BB:CC:DD:EE:FF",
            FluxoConexao.rotuloDispositivo(null, "AA:BB:CC:DD:EE:FF"))
        assertEquals("OBDII (AA:BB:CC:DD:EE:FF)",
            FluxoConexao.rotuloDispositivo("OBDII", "AA:BB:CC:DD:EE:FF"))
        assertEquals("AA:BB:CC:DD:EE:FF",
            FluxoConexao.rotuloDispositivo("  ", "AA:BB:CC:DD:EE:FF"))
    }

    @Test fun mensagensDeErroSaoAcionaveis() {
        assertTrue(FluxoConexao.mensagemErroConexao(null, timeout = true)
            .contains("ignição ligada"))
        assertTrue(FluxoConexao.mensagemErroConexao(
            "SecurityException: permission denied", timeout = false)
            .contains("Dispositivos por perto"))
        assertTrue(FluxoConexao.mensagemErroConexao(
            "read failed, socket might closed", timeout = false)
            .contains("pareie de novo"))
        assertTrue(FluxoConexao.mensagemErroConexao("algo estranho", timeout = false)
            .contains("algo estranho"))
    }
}
