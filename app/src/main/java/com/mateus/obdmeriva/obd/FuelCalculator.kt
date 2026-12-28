package com.mateus.obdmeriva.obd

import kotlin.math.max

/**
 * Cálculo de consumo — lógica pura, testável sem Android.
 *
 * Métodos, em ordem de preferência:
 *  1. FUEL_RATE: PID 015E direto da ECU (L/h). Raro em carro nacional dessa época.
 *  2. MAF: PID 0110 (g/s de ar) / AFR / densidade do combustível.
 *  3. SPEED_DENSITY: estima o ar por MAP + temperatura de admissão + RPM,
 *     com cilindrada e eficiência volumétrica configuráveis. É o caminho
 *     comum em carros só com MAP, sem MAF — exige calibração por abastecimento.
 *
 * O método usado fica explícito em cada amostra/exportação. O fator de
 * calibração (flex: gasolina x etanol mudam AFR e densidade) multiplica o
 * resultado e deve ser ajustado comparando litros reais do abastecimento
 * com os litros estimados no período.
 */
enum class MetodoConsumo { FUEL_RATE, MAF, SPEED_DENSITY, INDISPONIVEL }

data class ConfigCombustivel(
    /** Relação ar/combustível estequiométrica: gasolina ~14,7; etanol ~9,0; mistura flex fica no meio. */
    val afr: Double = 13.5,
    /** Densidade do combustível em g/L: gasolina ~745; etanol ~789. */
    val densidadeGL: Double = 760.0,
    /** Fator de calibração por abastecimento (1,0 = sem ajuste). */
    val fatorCalibracao: Double = 1.0,
    /** Cilindrada em litros do motor (perfil do veículo). */
    val cilindradaL: Double = 1.4,
    /** Eficiência volumétrica estimada para speed-density. */
    val eficienciaVolumetrica: Double = 0.85,
)

object FuelMath {
    /** MAF (g/s de ar) -> vazão de combustível em L/h. */
    fun mafParaLitrosHora(mafGs: Double, cfg: ConfigCombustivel): Double {
        if (mafGs <= 0) return 0.0
        val combustivelGs = mafGs / cfg.afr
        return combustivelGs * 3600.0 / cfg.densidadeGL * cfg.fatorCalibracao
    }

    /**
     * Speed-density: estima MAF (g/s) por MAP (kPa), IAT (°C) e RPM.
     * Densidade do ar = P / (R * T); vazão volumétrica de um 4 tempos =
     * cilindrada * VE * RPM / 120 (uma admissão completa a cada 2 voltas).
     */
    fun mafSpeedDensity(mapKpa: Double, iatC: Double, rpm: Double, cfg: ConfigCombustivel): Double {
        if (mapKpa <= 0 || rpm <= 0) return 0.0
        val densidadeArKgM3 = (mapKpa * 1000.0) / (287.05 * (iatC + 273.15))
        val vazaoM3s = (cfg.cilindradaL / 1000.0) * cfg.eficienciaVolumetrica * rpm / 120.0
        return densidadeArKgM3 * vazaoM3s * 1000.0 // kg/s -> g/s
    }

    /** Escolhe o melhor método disponível com os valores da amostra. Retorna (L/h, método). */
    fun litrosHora(
        fuelRateLh: Double?, mafGs: Double?,
        mapKpa: Double?, iatC: Double?, rpm: Double?,
        cfg: ConfigCombustivel
    ): Pair<Double, MetodoConsumo> = when {
        fuelRateLh != null -> fuelRateLh * cfg.fatorCalibracao to MetodoConsumo.FUEL_RATE
        mafGs != null -> mafParaLitrosHora(mafGs, cfg) to MetodoConsumo.MAF
        mapKpa != null && iatC != null && rpm != null ->
            mafParaLitrosHora(mafSpeedDensity(mapKpa, iatC, rpm, cfg), cfg) to MetodoConsumo.SPEED_DENSITY
        else -> 0.0 to MetodoConsumo.INDISPONIVEL
    }
}

/**
 * Acumulador da sessão: integra litros e km (trapézio entre amostras),
 * mantém a janela móvel de 5 s para o consumo atual e separa tempo parado
 * no trânsito (motor ligado, velocidade 0) de tempo com motor desligado.
 */
class SessionAccumulator(private val janelaMs: Long = 5_000) {
    data class Ponto(val tMs: Long, val litrosHora: Double, val velocidadeKmh: Double, val rpm: Double)

    private val pontos = ArrayDeque<Ponto>()
    var litrosSessao = 0.0; private set
    var kmSessaoObd = 0.0; private set
    var tempoParadoTransitoMs = 0L; private set
    var tempoMotorDesligadoMs = 0L; private set
    private var ultimo: Ponto? = null

    fun adicionar(p: Ponto) {
        ultimo?.let { ant ->
            val dtH = (p.tMs - ant.tMs) / 3_600_000.0
            if (dtH in 0.0..0.01) { // ignora saltos > 36 s (pausa/segmento novo)
                litrosSessao += (ant.litrosHora + p.litrosHora) / 2 * dtH
                kmSessaoObd += (ant.velocidadeKmh + p.velocidadeKmh) / 2 * dtH
                val dtMs = p.tMs - ant.tMs
                when {
                    ant.rpm < 100 && p.rpm < 100 -> tempoMotorDesligadoMs += dtMs
                    ant.velocidadeKmh < 1 && p.velocidadeKmh < 1 -> tempoParadoTransitoMs += dtMs
                }
            }
        }
        ultimo = p
        pontos.addLast(p)
        while (pontos.size > 1 && p.tMs - pontos.first().tMs > janelaMs) pontos.removeFirst()
    }

    /** Consumo atual na janela de 5 s: L/h médio do ritmo recente. */
    fun litrosHoraAtual(): Double {
        if (pontos.size < 2) return pontos.lastOrNull()?.litrosHora ?: 0.0
        var litros = 0.0
        val lista = pontos.toList()
        for (i in 1 until lista.size) {
            val dtH = (lista[i].tMs - lista[i - 1].tMs) / 3_600_000.0
            litros += (lista[i - 1].litrosHora + lista[i].litrosHora) / 2 * dtH
        }
        val duracaoH = (lista.last().tMs - lista.first().tMs) / 3_600_000.0
        return if (duracaoH > 0) litros / duracaoH else 0.0
    }

    /** km/L instantâneo na janela de 5 s; null se praticamente parado. */
    fun kmPorLitroAtual(): Double? {
        if (pontos.size < 2) return null
        var litros = 0.0; var km = 0.0
        val lista = pontos.toList()
        for (i in 1 until lista.size) {
            val dtH = (lista[i].tMs - lista[i - 1].tMs) / 3_600_000.0
            litros += (lista[i - 1].litrosHora + lista[i].litrosHora) / 2 * dtH
            km += (lista[i - 1].velocidadeKmh + lista[i].velocidadeKmh) / 2 * dtH
        }
        return if (litros > 0.0001 && km > 0.001) km / litros else null
    }

    /** km/L médio da sessão inteira; null enquanto não houver distância/consumo. */
    fun kmPorLitroSessao(): Double? =
        if (litrosSessao > 0.001 && kmSessaoObd > 0.01) kmSessaoObd / litrosSessao else null

    fun velocidadeAtual(): Double = ultimo?.velocidadeKmh ?: 0.0
    fun rpmAtual(): Double = ultimo?.rpm ?: 0.0
    fun duracaoJanelaMs(): Long =
        if (pontos.size < 2) 0 else pontos.last().tMs - pontos.first().tMs
    fun amostrasJanela(): Int = pontos.size
    fun ultimoInstanteMs(): Long = ultimo?.tMs ?: 0
    fun reset() {
        pontos.clear(); ultimo = null
        litrosSessao = 0.0; kmSessaoObd = 0.0
        tempoParadoTransitoMs = 0; tempoMotorDesligadoMs = 0
    }
    companion object { fun maxZero(v: Double) = max(0.0, v) }
}
