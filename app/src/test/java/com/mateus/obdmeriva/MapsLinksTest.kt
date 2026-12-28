package com.mateus.obdmeriva

import com.mateus.obdmeriva.ui.MapsLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** v0.3: montagem/codificação das URIs de intent do Google Maps. */
class MapsLinksTest {

    @Test fun destinoSimplesComEspacos() {
        assertEquals(
            "google.navigation:q=Patio%20Batel%20Curitiba",
            MapsLinks.uriNavegacao("Patio Batel Curitiba"))
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&destination=Patio%20Batel%20Curitiba",
            MapsLinks.uriDirecoesWeb("Patio Batel Curitiba"))
        assertEquals(
            "https://www.google.com/maps/search/?api=1&query=Patio%20Batel%20Curitiba",
            MapsLinks.uriBuscaMaps("Patio Batel Curitiba"))
        assertEquals(
            "geo:0,0?q=Patio%20Batel%20Curitiba",
            MapsLinks.uriGeoBusca("Patio Batel Curitiba"))
    }

    @Test fun acentosViramUtf8PercentEncoded() {
        // á = C3 A1, ã = C3 A3, ç = C3 A7 em UTF-8
        assertEquals(
            "google.navigation:q=P%C3%A1tio%20S%C3%A3o%20Louren%C3%A7o",
            MapsLinks.uriNavegacao("Pátio São Lourenço"))
    }

    @Test fun caracteresEspeciaisNaoQuebramAUri() {
        // &, ?, #, /, +, = precisam ser codificados para não virar parâmetro novo
        assertEquals(
            "google.navigation:q=Rua%20A%20%26%20B%3F%20%231%2F2%20%2B%20C%3DD",
            MapsLinks.uriNavegacao("Rua A & B? #1/2 + C=D"))
    }

    @Test fun espacosNasPontasSaoRemovidos() {
        assertEquals("google.navigation:q=Centro", MapsLinks.uriNavegacao("  Centro  "))
        assertEquals("Centro", MapsLinks.normalizar("  Centro  "))
    }

    @Test fun destinoVazioNaoAbreNada() {
        for (vazio in listOf<String?>(null, "", "   ", "\t\n")) {
            assertNull(MapsLinks.normalizar(vazio))
            assertNull(MapsLinks.uriNavegacao(vazio))
            assertNull(MapsLinks.uriDirecoesWeb(vazio))
            assertNull(MapsLinks.uriBuscaMaps(vazio))
            assertNull(MapsLinks.uriGeoBusca(vazio))
        }
    }

    @Test fun naoReservadosFicamIntactos() {
        assertEquals("A-Za-z0-9-_.~", MapsLinks.codificar("A-Za-z0-9-_.~"))
    }
}
