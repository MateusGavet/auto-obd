package com.mateus.obdmeriva

import com.mateus.obdmeriva.obd.ConfigCombustivel
import com.mateus.obdmeriva.obd.FuelMath
import com.mateus.obdmeriva.obd.MetodoConsumo
import com.mateus.obdmeriva.obd.Pids
import com.mateus.obdmeriva.obd.SessionAccumulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuelCalculatorTest {
    private val cfg = ConfigCombustivel(afr = 14.7, densidadeGL = 745.0, fatorCalibracao = 1.0)

    @Test fun mafConverteParaLitrosHora() {
        // 14,7 g/s de ar / 14,7 AFR = 1 g/s de combustível = 3600/745 L/h
        assertEquals(3600.0 / 745.0, FuelMath.mafParaLitrosHora(14.7, cfg), 0.001)
    }

    @Test fun speedDensityMarchaLentaPlausivel() {
        // Meriva 1.4 em marcha lenta: MAP ~32 kPa, IAT 38 °C, 850 rpm
        val maf = FuelMath.mafSpeedDensity(32.0, 38.0, 850.0, cfg)
        assertTrue("MAF marcha lenta fora do plausível: $maf", maf in 1.5..4.5)
        val lh = FuelMath.mafParaLitrosHora(maf, cfg)
        assertTrue("L/h marcha lenta fora do plausível: $lh", lh in 0.4..1.6)
    }

    @Test fun preferenciaDeMetodo() {
        assertEquals(MetodoConsumo.FUEL_RATE,
            FuelMath.litrosHora(5.0, 10.0, 50.0, 30.0, 2000.0, cfg).second)
        assertEquals(MetodoConsumo.MAF,
            FuelMath.litrosHora(null, 10.0, 50.0, 30.0, 2000.0, cfg).second)
        assertEquals(MetodoConsumo.SPEED_DENSITY,
            FuelMath.litrosHora(null, null, 50.0, 30.0, 2000.0, cfg).second)
        assertEquals(MetodoConsumo.INDISPONIVEL,
            FuelMath.litrosHora(null, null, null, null, null, cfg).second)
    }

    @Test fun janelaCincoSegundosEMediaSessao() {
        val acc = SessionAccumulator()
        // 60 s a 36 km/h gastando 3,6 L/h constantes => 0,6 km, 0,06 L, 10 km/L
        for (t in 0..60) acc.adicionar(SessionAccumulator.Ponto(t * 1000L, 3.6, 36.0, 2200.0))
        assertEquals(0.6, acc.kmSessaoObd, 0.001)
        assertEquals(0.06, acc.litrosSessao, 0.0005)
        assertEquals(3.6, acc.litrosHoraAtual(), 0.01)
        assertEquals(10.0, acc.kmPorLitroAtual()!!, 0.05)
        assertEquals(10.0, acc.kmPorLitroSessao()!!, 0.05)
    }

    @Test fun paradoNoTransitoSeparadoDeMotorDesligado() {
        val acc = SessionAccumulator()
        acc.adicionar(SessionAccumulator.Ponto(0, 0.8, 0.0, 850.0))       // semáforo
        acc.adicionar(SessionAccumulator.Ponto(10_000, 0.8, 0.0, 850.0))
        acc.adicionar(SessionAccumulator.Ponto(20_000, 0.0, 0.0, 0.0))    // desligou
        acc.adicionar(SessionAccumulator.Ponto(50_000, 0.0, 0.0, 0.0))    // estacionado
        // intervalo de transição (10–20 s) conta como parado: motor estava ligado no início dele
        assertEquals(20_000L, acc.tempoParadoTransitoMs)
        assertEquals(30_000L, acc.tempoMotorDesligadoMs)
        assertNull(acc.kmPorLitroAtual())
    }

    @Test fun parsePidsSuportados() {
        // BE 3F A8 13: bits clássicos; PID 0x20 ligado => existe próximo bloco
        val (suportados, proximo) = Pids.parseSuportados(0x00, intArrayOf(0xBE, 0x3F, 0xA8, 0x13))
        assertTrue(0x0C in suportados) // RPM
        assertTrue(0x0D in suportados) // velocidade
        assertTrue(proximo)
    }
}
