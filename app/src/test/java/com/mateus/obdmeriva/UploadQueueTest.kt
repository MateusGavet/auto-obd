package com.mateus.obdmeriva

import com.mateus.obdmeriva.data.FilaEnvioLogica
import com.mateus.obdmeriva.data.UploadQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UploadQueueTest {

    @Test fun backoffExponencialComTeto() {
        assertEquals(0L, FilaEnvioLogica.esperaMs(0))
        assertEquals(60_000L, FilaEnvioLogica.esperaMs(1))
        assertEquals(120_000L, FilaEnvioLogica.esperaMs(2))
        assertEquals(240_000L, FilaEnvioLogica.esperaMs(3))
        assertEquals(3_600_000L, FilaEnvioLogica.esperaMs(20)) // teto 1h
    }

    @Test fun prontoRespeitaBackoff() {
        assertTrue(FilaEnvioLogica.pronto(0, 0, 1_000))
        assertFalse(FilaEnvioLogica.pronto(1, 10_000, 10_000 + 59_999))
        assertTrue(FilaEnvioLogica.pronto(1, 10_000, 10_000 + 60_000))
    }

    @Test fun nomePacotePorDataERota() {
        val nome = FilaEnvioLogica.nomePacote(0L, 7L)
        assertTrue(nome.startsWith("rota-"))
        assertTrue(nome.endsWith("-s7.zip"))
    }

    @Test fun filaPersisteFalhaESucessoRemove() {
        val dir = Files.createTempDirectory("fila-teste").toFile()
        try {
            val fila = UploadQueue(File(dir, "fila-envio"))
            val zip = File(dir, "rota-20261227-080000-s1.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            fila.enfileirar(zip)
            assertEquals(1, fila.quantidadePendente())
            val item = fila.pendentes().single()
            assertEquals(0, item.tentativas)
            assertEquals(1, fila.prontos(System.currentTimeMillis()).size)

            fila.registrarFalha(item, 100_000, "sem internet")
            val depois = fila.pendentes().single()
            assertEquals(1, depois.tentativas)
            assertEquals("sem internet", depois.ultimoErro)
            // Dentro do backoff não está pronto; depois, está.
            assertEquals(0, fila.prontos(100_000 + 30_000).size)
            assertEquals(1, fila.prontos(100_000 + 61_000).size)

            fila.registrarSucesso(depois)
            assertEquals(0, fila.quantidadePendente())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun ordemCronologicaDaFila() {
        val dir = Files.createTempDirectory("fila-teste2").toFile()
        try {
            val fila = UploadQueue(File(dir, "fila-envio"))
            for (nome in listOf("rota-20261227-090000-s2.zip", "rota-20261227-080000-s1.zip")) {
                fila.enfileirar(File(dir, nome).apply { writeBytes(byteArrayOf(9)) })
            }
            assertEquals(
                listOf("rota-20261227-080000-s1.zip", "rota-20261227-090000-s2.zip"),
                fila.pendentes().map { it.arquivo.name })
        } finally {
            dir.deleteRecursively()
        }
    }
}
