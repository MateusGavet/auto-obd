package com.mateus.obdmeriva.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import android.Manifest
import com.mateus.obdmeriva.auto.AcaoRota
import com.mateus.obdmeriva.auto.FluxoConexao
import com.mateus.obdmeriva.auto.EstadoRota
import com.mateus.obdmeriva.auto.Prefs
import com.mateus.obdmeriva.auto.RouteStateMachine
import com.mateus.obdmeriva.data.Db
import com.mateus.obdmeriva.data.Exporter
import com.mateus.obdmeriva.data.UploadQueue
import com.mateus.obdmeriva.data.exportarSessaoZip
import com.mateus.obdmeriva.data.inicioSessao
import com.mateus.obdmeriva.data.sessoesAbertas
import com.mateus.obdmeriva.data.ultimaSessaoFechada
import com.mateus.obdmeriva.net.Uploader
import com.mateus.obdmeriva.obd.ConfigCombustivel
import com.mateus.obdmeriva.obd.Elm327Spp
import com.mateus.obdmeriva.obd.FuelMath
import com.mateus.obdmeriva.obd.MetodoConsumo
import com.mateus.obdmeriva.obd.ObdReader
import com.mateus.obdmeriva.obd.ObdTransport
import com.mateus.obdmeriva.obd.PidDef
import com.mateus.obdmeriva.obd.Pids
import com.mateus.obdmeriva.obd.SessionAccumulator
import com.mateus.obdmeriva.obd.SimulatedObd
import com.mateus.obdmeriva.ui.MainActivity
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Serviço em primeiro plano (location + connectedDevice), v0.4 automação:
 *
 * - VIGIA: com a automação ligada, fica aguardando o ELM327 do veículo
 *   (tentativas periódicas de conexão SPP ao MAC salvo). Sem conexão OBD
 *   NADA é gravado — a pé/de carona não vira rota (regra do produto).
 * - GRAVAÇÃO: abre só quando a ECU responde com motor ligado (o ELM tem
 *   energia constante da porta OBD; conectado ≠ dirigindo). GPS bruto
 *   ~1 Hz só durante a rota + OBD escalonado, persistência incremental
 *   no SQLite (queda do app não perde o que já gravou).
 * - FIM: desconexão do ELM327 com tolerância de 90 s a queda breve de
 *   Bluetooth (reconectou na janela = mesma rota). Ao encerrar, empacota
 *   os 3 CSVs da sessão e enfileira envio automático (Drive/HTTP), com
 *   reenvio em backoff quando houver internet/canal.
 * - MANUAL/DEMO continuam como emergência (botões da tela), sem depender
 *   deles no uso normal.
 */
class LoggingService : Service(), LocationListener {
    private var thread: Thread? = null
    @Volatile private var servicoAtivo = false
    @Volatile private var pararManual = false
    @Volatile private var pedidoManual: PedidoManual? = null
    @Volatile private var enviarAgora = false

    private lateinit var db: Db
    private lateinit var fila: UploadQueue
    private val maquina = RouteStateMachine(toleranciaQuedaMs = 90_000)
    private val acumulador = SessionAccumulator()
    private val cfg: ConfigCombustivel get() {
        val (afr, dens) = when (Prefs.combustivel(this)) {
            "gasolina" -> 14.7 to 745.0
            "etanol" -> 9.0 to 789.0
            "diesel" -> 14.5 to 832.0
            else -> 13.5 to 760.0 // flex
        }
        return ConfigCombustivel(afr = afr, densidadeGL = dens,
            cilindradaL = Prefs.cilindradaL(this))
    }

    private var sessaoId = -1L
    private var simuladaAtual = false
    private var metodoAtual = MetodoConsumo.INDISPONIVEL
    private var kmGps = 0.0
    private var ultimaPos: Location? = null
    private var ultimoEnvioMs = 0L

    private data class PedidoManual(val simulada: Boolean, val mac: String?)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        db = Db(this)
        fila = UploadQueue(File(getExternalFilesDir(null), "fila-envio"))
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CANAL, "Registro OBD + GPS", NotificationManager.IMPORTANCE_LOW))
        // Consumo ao vivo estilo Maps/Spotify: persistente, no topo, sem som.
        // Só aparece com motor conectado e consumo sendo registrado.
        nm.createNotificationChannel(
            NotificationChannel(CANAL_CONSUMO, "Consumo ao vivo (km/L)",
                NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null); enableVibration(false)
                setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
        // Recuperação: sessão que ficou aberta (app morreu no meio) é
        // fechada e enfileirada — dado gravado não se perde.
        Thread {
            runCatching {
                for (id in db.sessoesAbertas()) {
                    db.fecharSessao(id, "RECUPERADA", 0.0, 0.0, 0.0, 0, 0)
                    fila.enfileirar(Exporter.exportarSessaoZip(this, db, id))
                }
            }
            publicarEstado()
        }.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACAO_PARAR -> {
                pararManual = true
                if (!Prefs.automacaoLigada(this)) {
                    servicoAtivo = false
                    stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                    return START_NOT_STICKY
                }
            }
            ACAO_INICIAR -> {
                pedidoManual = PedidoManual(
                    simulada = intent.getBooleanExtra(EXTRA_SIMULADA, false),
                    mac = intent.getStringExtra(EXTRA_MAC))
                pararManual = false
                garantirThread()
            }
            ACAO_ENVIAR_AGORA -> { enviarAgora = true; garantirThread() }
            else -> garantirThread() // ACAO_VIGIA / boot / restart do sistema
        }
        return START_STICKY
    }

    private fun garantirThread() {
        iniciarForeground("Auto OBD", textoEstado())
        if (thread?.isAlive == true) return
        servicoAtivo = true
        thread = Thread { loopPrincipal() }.apply { start() }
    }

    private fun iniciarForeground(titulo: String, texto: String) {
        val abrir = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val notif = Notification.Builder(this, CANAL)
            .setContentTitle(titulo).setContentText(texto)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(abrir).setOngoing(true)
            .build()
        // Android 14+: tipo de FGS sem a permissão correspondente lança
        // SecurityException. Monta os tipos só com o que foi concedido
        // (sem localização, o OBD ainda conecta/grava; só o GPS fica fora).
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                var tipos = 0
                if (ContextCompat.checkSelfPermission(this,
                        Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED)
                    tipos = tipos or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                if (ContextCompat.checkSelfPermission(this,
                        Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED)
                    tipos = tipos or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (tipos != 0) startForeground(1, notif, tipos)
                else startForeground(1, notif)
            } else startForeground(1, notif)
        } catch (e: Throwable) {
            Log.e(TAG, "startForeground tipado falhou, tentando sem tipo", e)
            try { startForeground(1, notif) }
            catch (e2: Throwable) {
                Log.e(TAG, "startForeground falhou", e2)
                publicarStatus("Erro ao iniciar registro em segundo plano: " +
                    (e2.message ?: e2.javaClass.simpleName))
            }
        }
    }

    private fun atualizarNotificacao() {
        val nm = getSystemService(NotificationManager::class.java)
        val abrir = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        nm.notify(1, Notification.Builder(this, CANAL)
            .setContentTitle("Auto OBD").setContentText(textoEstado())
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(abrir).setOngoing(true).build())
    }

    private fun textoEstado(): String = when {
        sessaoId > 0 && simuladaAtual -> "Demo gravando (simulado)"
        maquina.estado == EstadoRota.GRAVANDO -> "Gravando rota"
        maquina.estado == EstadoRota.QUEDA_TOLERADA -> "Bluetooth caiu — aguardando reconexão"
        maquina.estado == EstadoRota.CONECTADO_SEM_MOTOR -> "ELM327 conectado — aguardando motor"
        Prefs.automacaoLigada(this) -> "Aguardando o veículo (automação ligada)"
        else -> "Automação desligada"
    }

    // ---------------- loop principal ----------------

    private fun loopPrincipal() {
        while (servicoAtivo) {
            try {
                val manual = pedidoManual
                when {
                    manual != null -> {
                        pedidoManual = null
                        executarManual(manual)
                    }
                    Prefs.automacaoLigada(this) && Prefs.elmMac(this) != null ->
                        cicloAutomatico()
                    else -> {
                        processarEnviosSeDevido()
                        publicarEstado()
                        dormirInterrompivel(5_000)
                        if (!Prefs.automacaoLigada(this) && pedidoManual == null) {
                            // Sem automação e sem sessão manual: encerra o serviço.
                            servicoAtivo = false
                            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                        }
                    }
                }
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                Log.e(TAG, "loop principal", e)
                publicarStatus("Erro: ${e.message ?: e.javaClass.simpleName}")
                dormirInterrompivel(5_000)
            }
        }
    }

    /** Dorme em fatias curtas para o pedido manual não ficar preso atrás do vigia. */
    private fun dormirInterrompivel(ms: Long) {
        val fim = System.currentTimeMillis() + ms
        while (servicoAtivo && pedidoManual == null && !pararManual) {
            val resta = fim - System.currentTimeMillis()
            if (resta <= 0) return
            Thread.sleep(minOf(resta, 250L))
        }
    }

    /** Uma tentativa completa do ciclo automático (conectar→gravar→encerrar). */
    private fun cicloAutomatico() {
        processarEnviosSeDevido()
        publicarEstado()
        val mac = Prefs.elmMac(this) ?: return
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            publicarStatus("Bluetooth desligado — automação aguardando")
            dormirInterrompivel(20_000); return
        }
        publicarStatus("Procurando o ELM327 do veículo…", conectando = true)
        val transport = Elm327Spp(adapter.getRemoteDevice(mac))
        val (descricao, erro) = conectarComTimeout(transport, 12_000)
        if (descricao == null) {
            // Veículo fora de alcance/desligada: nada gravado, tenta de novo.
            // O motivo fica visível na tela (nada de falha em silêncio).
            Log.w(TAG, "vigia: ELM327 não respondeu: $erro")
            publicarStatus("ELM327 não respondeu — aguardando o veículo. " +
                FluxoConexao.mensagemErroConexao(erro, timeout = erro == null))
            dormirInterrompivel(20_000); return
        }
        maquina.aoConectarElm()
        publicarEstado(); atualizarNotificacao()
        try {
            gravarComTransport(transport, descricao, simulada = false, automatico = true)
        } finally {
            runCatching { transport.fechar() }.onFailure { Log.w(TAG, "fechar transporte", it) }
        }
    }

    private fun executarManual(pedido: PedidoManual) {
        pararManual = false
        val transport: ObdTransport = if (pedido.simulada) SimulatedObd() else {
            val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            if (adapter == null || pedido.mac == null) {
                publicarStatus("Bluetooth indisponível"); return
            }
            Elm327Spp(adapter.getRemoteDevice(pedido.mac))
        }
        publicarStatus(
            if (pedido.simulada) "Iniciando Demo (simulado)…"
            else "Conectando no ELM327… (pode levar alguns segundos)",
            conectando = true)
        atualizarNotificacao()
        val (descricao, erro) = conectarComTimeout(transport, 15_000)
        if (descricao == null) {
            Log.w(TAG, "manual: não conectou: $erro")
            publicarStatus(FluxoConexao.mensagemErroConexao(erro, timeout = erro == null))
            atualizarNotificacao()
            return
        }
        try {
            gravarComTransport(transport, descricao, pedido.simulada, automatico = false)
        } finally {
            runCatching { transport.fechar() }.onFailure { Log.w(TAG, "fechar transporte", it) }
        }
        publicarEstado(); atualizarNotificacao()
    }

    /**
     * connect() SPP pode bloquear muito tempo; limita e aborta fechando o
     * socket. Devolve (descrição, erro): erro null + descrição null =
     * timeout. A causa NUNCA é engolida — quem chama mostra ao usuário.
     */
    private fun conectarComTimeout(t: ObdTransport, timeoutMs: Long): Pair<String?, String?> {
        var resultado: String? = null
        var erro: Exception? = null
        val th = Thread {
            try { resultado = t.conectar() } catch (e: Exception) { erro = e }
        }.apply { start() }
        th.join(timeoutMs)
        if (th.isAlive) {
            Log.w(TAG, "conexão SPP estourou ${timeoutMs}ms, abortando")
            runCatching { t.fechar() }
                .onFailure { Log.w(TAG, "fechar socket no timeout", it) }
            th.join(3_000)
            return null to null
        }
        val e = erro
        if (e != null) {
            Log.w(TAG, "conexão SPP falhou", e)
            return null to (e.message ?: e.javaClass.simpleName)
        }
        return resultado to null
    }

    /**
     * Núcleo de leitura/gravação sobre um transporte conectado.
     * Automático: espera motor ligado p/ abrir a rota; queda de Bluetooth
     * entra em tolerância e tenta reconectar na mesma rota.
     * Manual/demo: abre a sessão na hora (comportamento da v0.3).
     */
    private fun gravarComTransport(
        transportInicial: ObdTransport, descricao: String,
        simulada: Boolean, automatico: Boolean,
    ) {
        var transport = transportInicial
        var reader = ObdReader(transport)
        val suportados = reader.descobrirSuportados()
        val defs = Pids.catalogo.filter { it.pid in suportados }
        simuladaAtual = simulada
        acumulador.reset(); kmGps = 0.0; ultimaPos = null
        synchronized(SessionState.trajeto) { SessionState.trajeto.clear() }

        if (!automatico) {
            abrirSessao(simulada, descricao, suportados)
            publicarStatus("Conectado: $descricao · ${suportados.size} PIDs suportados, ${defs.size} lidos")
        } else {
            publicarStatus("ELM327 conectado — aguardando motor ligar")
        }
        atualizarNotificacao()

        val valores = mutableMapOf<String, Double>()
        val textos = mutableMapOf<String, String>()
        // PIDs suportados fora do catálogo: grava o bruto p/ exportar tudo.
        val pidsBrutos = suportados.filter { pid ->
            pid !in listOf(0x00, 0x20, 0x40, 0x60) && Pids.porPid(pid) == null
        }
        var dtcsLidos = false
        var ciclo = 0L
        var ciclosSemResposta = 0
        var conectadoDesdeMs = System.currentTimeMillis()
        val defRpm = defs.firstOrNull { it.nome == "rpm" }
        val defVel = defs.firstOrNull { it.nome == "velocidade" }

        while (servicoAtivo && !pararManual) {
            if (automatico && pedidoManual != null) {
                // Connect manual tem prioridade sobre o vigia: encerra o
                // ciclo automático (fechando a rota se houver) e devolve
                // o controle ao loop principal, que executa o manual.
                Log.i(TAG, "pedido manual interrompeu o ciclo automático")
                if (sessaoId > 0) encerrarSessaoEEnfileirar()
                else maquina.aoPararManual()
                return
            }
            val inicioCiclo = System.currentTimeMillis()
            var respondeu = false
            try {
                for (def in defs) {
                    val lerAgora = when {
                        sessaoId < 0 -> def === defRpm || def === defVel // espera motor: só o essencial
                        def.taxa == PidDef.Taxa.FAST -> true
                        def.taxa == PidDef.Taxa.MEDIUM -> ciclo % 4L == 0L
                        else -> ciclo % 20L == 0L
                    }
                    if (lerAgora) reader.ler(def)?.let { valores[def.nome] = it; respondeu = true }
                }
                if (sessaoId > 0 && ciclo % 20L == 0L) {
                    reader.voltagemBateria()?.let { valores["voltagem_bateria"] = it }
                    for (pid in pidsBrutos)
                        reader.lerBruto(pid)?.let { textos["pid_%02X_bruto".format(pid)] = it }
                    if (!dtcsLidos) {
                        reader.dtcs()?.let { textos["dtcs"] = it }
                        dtcsLidos = true
                    }
                }
            } catch (e: Exception) {
                respondeu = false
            }
            ciclosSemResposta = if (respondeu) 0 else ciclosSemResposta + 1

            val motorLigado = (valores["rpm"] ?: 0.0) > 0 || (valores["velocidade"] ?: 0.0) > 0

            if (automatico && sessaoId < 0) {
                if (maquina.aoLerEcu(motorLigado) == AcaoRota.INICIAR_GRAVACAO) {
                    abrirSessao(simulada, descricao, suportados)
                    publicarStatus("Gravando rota · ${suportados.size} PIDs suportados, ${defs.size} lidos")
                    atualizarNotificacao()
                } else if (System.currentTimeMillis() - conectadoDesdeMs > 10 * 60_000) {
                    // ELM ligado mas motor nunca ligou (carro parado em casa):
                    // desconecta e volta a vigiar, sem gravar nada.
                    maquina.aoDesconectarElm(System.currentTimeMillis())
                    publicarStatus("ELM327 sem motor por 10 min — voltando a vigiar")
                    return
                }
            }

            if (sessaoId > 0) {
                val (litrosHora, metodo) = FuelMath.litrosHora(
                    valores["fuel_rate"], valores["maf"], valores["map"],
                    valores["temp_ar_admissao"], valores["rpm"], cfg)
                metodoAtual = metodo
                val agora = System.currentTimeMillis()
                acumulador.adicionar(SessionAccumulator.Ponto(
                    agora, litrosHora, valores["velocidade"] ?: 0.0, valores["rpm"] ?: 0.0))
                db.gravarAmostra(sessaoId, agora, valores.toMap(), litrosHora, metodo.name, textos.toMap())
                publicarAoVivo(valores, suportados.size)
            }

            // Queda de conexão: ~10 s sem nenhuma resposta da ECU.
            if (ciclosSemResposta >= 40) {
                if (!automatico) {
                    publicarStatus("Conexão OBD perdida")
                    break
                }
                val acao = maquina.aoDesconectarElm(System.currentTimeMillis())
                publicarEstado(); atualizarNotificacao()
                if (sessaoId < 0) return // caiu antes do motor: nada a encerrar
                // Tolerância: tenta reconectar na mesma rota.
                val reconectado = tentarReconectar()
                if (reconectado != null) {
                    transport = reconectado; reader = ObdReader(transport)
                    maquina.aoConectarElm()
                    ciclosSemResposta = 0
                    conectadoDesdeMs = System.currentTimeMillis()
                    publicarStatus("Reconectado — mesma rota")
                    atualizarNotificacao()
                    continue
                }
                if (maquina.aoPassarTempo(System.currentTimeMillis()) ==
                    AcaoRota.ENCERRAR_E_ENFILEIRAR || acao == AcaoRota.ENCERRAR_E_ENFILEIRAR) {
                    encerrarSessaoEEnfileirar()
                } else {
                    // Tolerância venceu durante as tentativas.
                    maquina.aoPassarTempo(Long.MAX_VALUE / 2)
                    encerrarSessaoEEnfileirar()
                }
                return
            }

            ciclo++
            val gasto = System.currentTimeMillis() - inicioCiclo
            Thread.sleep((250 - gasto).coerceIn(10, 250))
        }

        // Saída por parada manual / serviço encerrado.
        if (sessaoId > 0) {
            if (automatico) maquina.aoPararManual()
            encerrarSessaoEEnfileirar()
        } else if (automatico) {
            maquina.aoPararManual()
        }
        pararManual = false
    }

    /** Reconexões a cada ~5 s até a tolerância (90 s) vencer. */
    private fun tentarReconectar(): ObdTransport? {
        val mac = Prefs.elmMac(this) ?: return null
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            ?: return null
        val limite = System.currentTimeMillis() + maquina.toleranciaQuedaMs
        while (System.currentTimeMillis() < limite && servicoAtivo && !pararManual) {
            publicarStatus("Bluetooth caiu — tentando reconectar (mesma rota)")
            val t = Elm327Spp(adapter.getRemoteDevice(mac))
            val (descricao, _) = conectarComTimeout(t, 8_000)
            if (descricao != null) {
                // Confirma que a ECU responde antes de retomar a gravação.
                val r = ObdReader(t)
                val rpm = Pids.catalogo.first { it.nome == "rpm" }
                if (r.ler(rpm) != null || r.descobrirSuportados().isNotEmpty()) return t
                runCatching { t.fechar() }
            }
            Thread.sleep(5_000)
        }
        return null
    }

    private fun abrirSessao(simulada: Boolean, descricao: String, suportados: Set<Int>) {
        sessaoId = db.novaSessao(simulada, descricao, suportados)
        iniciarGps() // GPS só durante a rota: a pé/carona não gera ponto nenhum
    }

    private fun encerrarSessaoEEnfileirar() {
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIF_CONSUMO) }
        val id = sessaoId
        if (id <= 0) return
        sessaoId = -1
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(this) }
        db.fecharSessao(id, metodoAtual.name, acumulador.litrosSessao,
            acumulador.kmSessaoObd, kmGps,
            acumulador.tempoParadoTransitoMs, acumulador.tempoMotorDesligadoMs)
        // Pacote da rota entra na fila e o envio é tentado já.
        runCatching { fila.enfileirar(Exporter.exportarSessaoZip(this, db, id)) }
            .onFailure { Log.e(TAG, "enfileirar rota", it) }
        publicarStatus("Rota encerrada — envio automático enfileirado")
        atualizarNotificacao()
        enviarAgora = true
        processarEnviosSeDevido(forcar = true)
        publicarEstado()
    }

    private fun processarEnviosSeDevido(forcar: Boolean = false) {
        val agora = System.currentTimeMillis()
        if (!forcar && !enviarAgora && agora - ultimoEnvioMs < 5 * 60_000) return
        enviarAgora = false
        ultimoEnvioMs = agora
        runCatching { Uploader.processarFila(this, fila) }
            .onFailure { Log.w(TAG, "processar fila de envio", it) }
    }

    // ---------------- GPS (só com rota aberta) ----------------

    @SuppressLint("MissingPermission")
    private fun iniciarGps() {
        val lm = getSystemService(LocationManager::class.java)
        // GPS puro a 1 Hz, sem filtro de distância: ponto bruto é o dado.
        // Looper principal explícito: o serviço roda em thread própria sem
        // Looper e o registro sem ele falhava em silêncio (rota sem GPS).
        val looper = android.os.Looper.getMainLooper()
        runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, looper) }
            .onFailure { Log.w(TAG, "GPS provider indisponível/sem permissão", it) }
        runCatching { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 0f, this, looper) }
            .onFailure { Log.w(TAG, "network provider indisponível/sem permissão", it) }
    }

    override fun onLocationChanged(loc: Location) {
        if (sessaoId <= 0) return // sem rota aberta, nenhum ponto é gravado
        db.gravarGps(sessaoId, loc.time, loc.latitude, loc.longitude,
            if (loc.hasAccuracy()) loc.accuracy else -1f,
            if (loc.hasSpeed()) loc.speed else -1f,
            if (loc.hasBearing()) loc.bearing else -1f,
            if (loc.hasAltitude()) loc.altitude else 0.0)
        ultimaPos?.let { ant ->
            if (loc.hasAccuracy() && loc.accuracy <= 50f) {
                kmGps += haversineKm(ant.latitude, ant.longitude, loc.latitude, loc.longitude)
            }
        }
        ultimaPos = loc
        synchronized(SessionState.trajeto) { SessionState.trajeto.add(loc.latitude to loc.longitude) }
        val s = SessionState.atual
        SessionState.publicar(s.copy(lat = loc.latitude, lon = loc.longitude,
            precisaoGpsM = if (loc.hasAccuracy()) loc.accuracy else null))
    }

    @Deprecated("compat") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}

    // ---------------- estado para a tela ----------------

    private var ultimaNotifConsumoMs = 0L

    private fun notificarConsumo() {
        val nm = getSystemService(NotificationManager::class.java)
        val lh = acumulador.litrosHoraAtual()
        if (sessaoId <= 0 || lh <= 0) { nm.cancel(NOTIF_CONSUMO); return }
        val agora = System.currentTimeMillis()
        if (agora - ultimaNotifConsumoMs < 2_000) return
        ultimaNotifConsumoMs = agora
        val kml = acumulador.kmPorLitroAtual()
        val media = acumulador.kmPorLitroSessao()
        fun f(v: Double?, casas: Int = 1) =
            if (v != null && v.isFinite() && v > 0) "%.${casas}f".format(v).replace('.', ',') else "--"
        val titulo = "${f(kml)} km/L · ${f(lh)} L/h"
        val texto = "${acumulador.rpmAtual().toInt()} rpm · " +
            "${acumulador.velocidadeAtual().toInt()} km/h · média da rota ${f(media)} km/L · " +
            "${f(acumulador.litrosSessao, 2)} L"
        val abrir = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        nm.notify(NOTIF_CONSUMO, Notification.Builder(this, CANAL_CONSUMO)
            .setContentTitle(titulo).setContentText(texto)
            .setStyle(Notification.BigTextStyle().bigText(texto))
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(abrir).setOngoing(true)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .build())
    }

    private fun publicarAoVivo(valores: Map<String, Double>, pids: Int) {
        notificarConsumo()
        val s = SessionState.atual
        SessionState.publicar(s.copy(
            rodando = true, conectando = false, simulada = simuladaAtual,
            velocidadeKmh = acumulador.velocidadeAtual(),
            rpm = acumulador.rpmAtual(),
            litrosHoraAtual = acumulador.litrosHoraAtual(),
            kmPorLitroAtual = acumulador.kmPorLitroAtual(),
            kmPorLitroSessao = acumulador.kmPorLitroSessao(),
            litrosSessao = acumulador.litrosSessao,
            kmSessao = acumulador.kmSessaoObd,
            metodo = metodoAtual, pidsSuportados = pids,
            valores = valores.toMap(),
            automacaoLigada = Prefs.automacaoLigada(this),
            estadoRota = maquina.estado.name,
            filaPendente = runCatching { fila.quantidadePendente() }.getOrDefault(0),
        ))
    }

    private fun publicarStatus(msg: String, conectando: Boolean = false) {
        val s = SessionState.atual
        SessionState.publicar(s.copy(
            status = msg,
            conectando = conectando,
            rodando = sessaoId > 0,
            simulada = simuladaAtual && sessaoId > 0,
            automacaoLigada = Prefs.automacaoLigada(this),
            estadoRota = maquina.estado.name,
            filaPendente = runCatching { fila.quantidadePendente() }.getOrDefault(0),
            ultimaRota = textoUltimaRota(),
        ))
    }

    private fun publicarEstado() = publicarStatus(textoEstado())

    private fun textoUltimaRota(): String? {
        val ultima = runCatching { db.ultimaSessaoFechada() }.getOrNull() ?: return null
        val fmt = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale("pt", "BR"))
        return "Última rota: ${fmt.format(java.util.Date(ultima.second))}–" +
            fmt.format(java.util.Date(ultima.third))
    }

    override fun onDestroy() {
        servicoAtivo = false
        super.onDestroy()
    }

    companion object {
        const val ACAO_VIGIA = "com.mateus.obdmeriva.VIGIA"
        const val ACAO_INICIAR = "com.mateus.obdmeriva.INICIAR"
        const val ACAO_PARAR = "com.mateus.obdmeriva.PARAR"
        const val ACAO_ENVIAR_AGORA = "com.mateus.obdmeriva.ENVIAR_AGORA"
        const val EXTRA_MAC = "mac"
        const val EXTRA_SIMULADA = "simulada"
        private const val CANAL = "registro"
        private const val CANAL_CONSUMO = "consumo"
        private const val NOTIF_CONSUMO = 2
        private const val TAG = "ObdMeriva"

        fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371.0
            val dLat = Math.toRadians(lat2 - lat1); val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
            return 2 * r * atan2(sqrt(a), sqrt(1 - a))
        }
    }
}
