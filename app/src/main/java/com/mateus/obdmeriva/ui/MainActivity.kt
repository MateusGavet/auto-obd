package com.mateus.obdmeriva.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.mateus.obdmeriva.R
import com.mateus.obdmeriva.auto.FluxoConexao
import com.mateus.obdmeriva.auto.Prefs
import com.mateus.obdmeriva.data.Db
import com.mateus.obdmeriva.data.Exporter
import com.mateus.obdmeriva.data.RotaResumo
import com.mateus.obdmeriva.data.apagarTodasRotas
import com.mateus.obdmeriva.data.listarRotas
import com.mateus.obdmeriva.data.pontosDaRota
import com.mateus.obdmeriva.net.DriveAuth
import com.mateus.obdmeriva.service.LoggingService
import com.mateus.obdmeriva.service.SessionState
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.util.Locale

/**
 * Tela provisória única: velocidade, RPM, consumo, mapa e botões.
 *
 * v0.4.1 (correção do bug reportado em 27/12/2026 — "apertar conectar
 * nada acontece, selecionar o OBD não registra"): permissões são solicitadas
 * POR AÇÃO (só Bluetooth bloqueia definir/conectar; localização e
 * notificações negadas geram aviso, não bloqueio silencioso), cada
 * pedido tem callback próprio (sem slot único sobrescrito), selecionar
 * o ELM327 salva com commit + leitura de volta e confirma na tela, e
 * TODO botão dá feedback visível imediato (status + toast), inclusive
 * falha com o motivo. Nenhuma exceção é engolida em silêncio.
 */
class MainActivity : Activity() {
    private var mapa: MapView? = null
    private var linhaTrajeto: Polyline? = null
    private var marcador: Marker? = null
    private val handler = Handler(Looper.getMainLooper())
    private var centralizou = false
    /** Mapa acompanha a localização atual até o usuário arrastar. */
    private var seguindo = true
    private var ultimaLat: Double? = null
    private var ultimaLon: Double? = null

    /** Mensagem local recente: tem prioridade no status por alguns segundos. */
    private var mensagemLocal: String? = null
    private var mensagemLocalAteMs = 0L

    private val atualizar = object : Runnable {
        override fun run() {
            renderizar()
            handler.postDelayed(this, 500)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == DriveAuth.REQ_AUTH) DriveAuth.tratarResultado(this, data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { Configuration.getInstance().userAgentValue = packageName }
        catch (e: Throwable) { Log.w(TAG, "osmdroid config", e) }
        setContentView(R.layout.activity_main)
        try {
            val m = MapView(this)
            findViewById<android.widget.FrameLayout>(R.id.mapaContainer).addView(
                m, android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
            m.setTileSource(TileSourceFactory.MAPNIK)
            m.setMultiTouchControls(true)
            m.controller.setZoom(16.0)
            m.controller.setCenter(GeoPoint(-25.4284, -49.2733)) // Curitiba
            linhaTrajeto = Polyline(m).apply {
                outlinePaint.strokeWidth = 10f
                outlinePaint.color = android.graphics.Color.parseColor("#0E7A5B")
            }
            m.setOnTouchListener { _, ev ->
                if (ev.action == android.view.MotionEvent.ACTION_MOVE && seguindo) {
                    seguindo = false; atualizarBotaoSeguir()
                }
                false
            }
            marcador = Marker(m).apply {
                title = Prefs.nomeVeiculo(this@MainActivity)
                icon = iconeCarro()
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                setFlat(true)
            }
            iniciarBussola()
            m.overlays.add(linhaTrajeto); m.overlays.add(marcador)
            mapa = m
        } catch (e: Throwable) {
            Log.e(TAG, "mapa indisponível", e)
            mapa = null
            findViewById<View>(R.id.mapaContainer).visibility = View.GONE
            mostrarStatus("Mapa indisponível (${e.javaClass.simpleName}); OBD e registro funcionam sem ele.")
        }

        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            if (SessionState.atual.rodando) {
                mostrarStatus("Encerrando a sessão…")
                parar()
            } else {
                mostrarStatus("Connect: verificando permissões…")
                comPermissoes(FluxoConexao.Acao.CONECTAR_MANUAL) { conectarManual() }
            }
        }
        findViewById<Button>(R.id.btnDemo).setOnClickListener {
            if (SessionState.atual.rodando) {
                mostrarStatus("Encerrando a sessão…")
                parar()
            } else {
                mostrarStatus("Iniciando Demo (simulado)…")
                comPermissoes(FluxoConexao.Acao.DEMO) { iniciar(simulada = true, mac = null) }
            }
        }
        findViewById<Button>(R.id.btnExportar).setOnClickListener {
            mostrarStatus("Exportando CSVs…")
            Thread {
                val msg = try {
                    "Exportado em ${Exporter.exportar(this, Db(this)).absolutePath}"
                } catch (e: Throwable) {
                    Log.e(TAG, "exportar", e)
                    "Falha ao exportar: ${e.message ?: e.javaClass.simpleName}"
                }
                runOnUiThread { mostrarStatus(msg); toast(msg, longo = true) }
            }.start()
        }
        val campoDestino = findViewById<EditText>(R.id.destino)
        findViewById<View>(R.id.btnNavegar).setOnClickListener { abrirMaps(navegar = true) }
        findViewById<View>(R.id.btnBuscarMaps).setOnClickListener { abrirMaps(navegar = false) }
        campoDestino.setOnEditorActionListener { _, acao, _ ->
            if (acao == EditorInfo.IME_ACTION_GO || acao == EditorInfo.IME_ACTION_SEARCH) {
                abrirMaps(navegar = true); true
            } else false
        }
        findViewById<Button>(R.id.btnAutomacao).setOnClickListener { alternarAutomacao() }
        findViewById<Button>(R.id.btnDefinirElm).setOnClickListener {
            mostrarStatus("Definir ELM327: verificando permissões…")
            comPermissoes(FluxoConexao.Acao.DEFINIR_ELM) { definirElm() }
        }
        findViewById<Button>(R.id.btnEnviarAgora).setOnClickListener {
            if (iniciarServico(LoggingService.ACAO_ENVIAR_AGORA)) {
                mostrarStatus("Tentando enviar a fila de rotas…")
                toast("Tentando enviar a fila…")
            }
        }
        findViewById<Button>(R.id.btnDrive).setOnClickListener {
            if (DriveAuth.conectado(this)) {
                DriveAuth.desconectar(this)
                mostrarStatus("Drive desconectado.")
                toast("Drive desconectado")
            } else if (!DriveAuth.iniciarLogin(this)) {
                mostrarStatus("Cole primeiro o client ID do Drive em Configurar envio.")
                toast("Cole primeiro o client ID do Drive em Configurar envio", longo = true)
            } else {
                mostrarStatus("Abrindo o login do Google Drive…")
            }
        }
        findViewById<Button>(R.id.btnConfigEnvio).setOnClickListener { configurarEnvio() }
        findViewById<Button>(R.id.btnApagarRotas).setOnClickListener { confirmarApagarRotas() }
        findViewById<View>(R.id.btnMenu).setOnClickListener { abrirMenu(true) }
        findViewById<View>(R.id.scrim).setOnClickListener { abrirMenu(false) }
        findViewById<View>(R.id.abaMapa).setOnClickListener { mostrarAba(rotas = false) }
        findViewById<View>(R.id.abaRotas).setOnClickListener { mostrarAba(rotas = true) }
        findViewById<View>(R.id.btnSeguir).setOnClickListener {
            seguindo = true; atualizarBotaoSeguir()
            val la = ultimaLat; val lo = ultimaLon
            if (la != null && lo != null)
                mapa?.controller?.animateTo(GeoPoint(la, lo))
            else toast("Buscando sua localização…")
        }
        atualizarBotaoSeguir()
        iniciarLocalizacao()

        // Sem pedido de permissão em massa na abertura (era parte do bug):
        // cada botão pede só o que precisa, na hora do toque.
        val elmSalvo = FluxoConexao.rotuloDispositivo(Prefs.elmNome(this), Prefs.elmMac(this))
        mostrarStatus(
            if (Prefs.elmMac(this) != null)
                "Pronto. ELM327 salvo: $elmSalvo. Toque Connect ou ligue a automação."
            else
                "Pronto. Toque em Definir ELM327 e escolha o adaptador pareado do veículo.")
        if (Prefs.automacaoLigada(this)) iniciarServico(LoggingService.ACAO_VIGIA)
    }

    // ---------------- feedback ----------------

    private fun mostrarStatus(msg: String) {
        mensagemLocal = msg
        mensagemLocalAteMs = System.currentTimeMillis() + 10_000
        findViewById<TextView>(R.id.status).text = msg
    }

    private fun toast(msg: String, longo: Boolean = false) {
        Toast.makeText(this, msg, if (longo) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    // ---------------- permissões por ação ----------------

    private data class PedidoPermissao(
        val acao: FluxoConexao.Acao,
        val pedidas: List<String>,
        val aoLiberar: () -> Unit,
    )

    private val pedidos = mutableMapOf<Int, PedidoPermissao>()
    private var proximoCodigo = 100

    private fun concedida(perm: String): Boolean =
        ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED

    /**
     * Executa [aoLiberar] se as permissões obrigatórias da ação estiverem
     * concedidas, pedindo as que faltam (obrigatórias + opcionais) numa
     * única solicitação com callback próprio. Opcional negada = aviso e
     * executa mesmo assim. Obrigatória negada = diálogo explicando o que
     * liberar, com botão para as configurações do app.
     */
    private fun comPermissoes(acao: FluxoConexao.Acao, aoLiberar: () -> Unit) {
        val sdk = Build.VERSION.SDK_INT
        val todas = FluxoConexao.obrigatorias(acao, sdk) + FluxoConexao.opcionais(acao, sdk)
        val faltando = todas.filter { !concedida(it) }
        if (faltando.isEmpty()) { aoLiberar(); return }
        val codigo = proximoCodigo++
        pedidos[codigo] = PedidoPermissao(acao, faltando, aoLiberar)
        try {
            ActivityCompat.requestPermissions(this, faltando.toTypedArray(), codigo)
        } catch (e: Throwable) {
            Log.e(TAG, "requestPermissions", e)
            pedidos.remove(codigo)
            mostrarStatus("Não consegui pedir permissão (${e.message}). " +
                "Libere Bluetooth/localização em Configurações → Apps → Auto OBD → Permissões.")
            toast("Falha ao pedir permissão — veja o status na tela", longo = true)
        }
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        val pedido = pedidos.remove(req) ?: run {
            Log.w(TAG, "resultado de permissão sem pedido correspondente: req=$req")
            return
        }
        val concedidas = (FluxoConexao.obrigatorias(pedido.acao, Build.VERSION.SDK_INT) +
            FluxoConexao.opcionais(pedido.acao, Build.VERSION.SDK_INT))
            .filter { concedida(it) }.toSet()
        val avaliacao = FluxoConexao.avaliar(pedido.acao, Build.VERSION.SDK_INT, concedidas)
        if (!avaliacao.podeExecutar) {
            val nomes = avaliacao.faltandoObrigatorias
                .joinToString(", ") { FluxoConexao.nomePermissao(it) }
            mostrarStatus("Permissão negada: $nomes. Sem ela não dá para " +
                "listar/conectar no ELM327.")
            AlertDialog.Builder(this)
                .setTitle("Falta permissão")
                .setMessage("Para usar o OBD, libere: $nomes.\n\n" +
                    "Toque em Abrir configurações → Permissões e permita. " +
                    "Depois volte e toque no botão de novo.")
                .setPositiveButton("Abrir configurações") { _, _ -> abrirConfiguracoesApp() }
                .setNegativeButton("Agora não", null)
                .show()
            return
        }
        if (FluxoConexao.PERM_LOCALIZACAO_BG in pedido.pedidas &&
            !concedida(FluxoConexao.PERM_LOCALIZACAO_BG)) {
            mostrarStatus("Localização \"o tempo todo\" negada: a automação liga, " +
                "mas o GPS em segundo plano pode não gravar. Libere em " +
                "Configurações → Apps → Auto OBD → Permissões → Localização.")
            toast("Sem localização o tempo todo, o GPS pode não gravar", longo = true)
        }
        if (avaliacao.faltandoOpcionais.isNotEmpty()) {
            val nomes = avaliacao.faltandoOpcionais
                .joinToString(", ") { FluxoConexao.nomePermissao(it) }
            val aviso = if (FluxoConexao.PERM_LOCALIZACAO in avaliacao.faltandoOpcionais)
                "Sem localização precisa o OBD conecta, mas o GPS não grava pontos. " +
                    "Libere depois em Permissões se quiser o trajeto."
            else "Seguindo sem: $nomes."
            mostrarStatus(aviso)
            toast(aviso, longo = true)
        }
        pedido.aoLiberar()
    }

    private fun abrirConfiguracoesApp() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")))
        } catch (e: Throwable) {
            Log.e(TAG, "abrir configurações do app", e)
            toast("Abra Configurações → Apps → Auto OBD → Permissões", longo = true)
        }
    }

    // ---------------- Bluetooth / seleção do ELM327 ----------------

    /** Adaptador pronto ou null (já avisando o usuário com o motivo). */
    private fun adaptadorPronto(): BluetoothAdapter? {
        val adapter = try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        } catch (e: Throwable) {
            Log.e(TAG, "BluetoothManager", e); null
        }
        if (adapter == null) {
            mostrarStatus("Este aparelho não tem Bluetooth disponível para o app.")
            toast("Bluetooth indisponível neste aparelho", longo = true)
            return null
        }
        if (!adapter.isEnabled) {
            mostrarStatus("Bluetooth desligado. Ligue o Bluetooth e tente de novo.")
            AlertDialog.Builder(this)
                .setTitle("Bluetooth desligado")
                .setMessage("Ligue o Bluetooth do celular e pareie o ELM327 " +
                    "(PIN 1234 ou 0000) com a ignição do veículo ligada.")
                .setPositiveButton("Abrir Bluetooth") { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                    catch (e: Throwable) { Log.e(TAG, "abrir BT settings", e) }
                }
                .setNegativeButton("Cancelar", null)
                .show()
            return null
        }
        return adapter
    }

    /** Pareados ou null (já avisando: vazio, sem permissão, erro). */
    @SuppressLint("MissingPermission")
    private fun pareados(adapter: BluetoothAdapter): List<BluetoothDevice>? {
        val lista = try {
            adapter.bondedDevices?.toList() ?: emptyList()
        } catch (e: SecurityException) {
            Log.e(TAG, "bondedDevices sem permissão", e)
            mostrarStatus("Sem permissão de Bluetooth para listar os pareados. " +
                "Libere Dispositivos por perto nas permissões do app.")
            toast("Falta permissão de Bluetooth", longo = true)
            return null
        } catch (e: Throwable) {
            Log.e(TAG, "bondedDevices", e)
            mostrarStatus("Erro ao listar dispositivos pareados: ${e.message ?: e.javaClass.simpleName}")
            return null
        }
        if (lista.isEmpty()) {
            mostrarStatus("Nenhum dispositivo Bluetooth pareado. Pareie o ELM327 antes.")
            AlertDialog.Builder(this)
                .setTitle("Nenhum dispositivo pareado")
                .setMessage("O ELM327 precisa estar pareado no Android antes de " +
                    "aparecer aqui.\n\n1. Pluge o adaptador no veículo e ligue a ignição.\n" +
                    "2. Configurações → Bluetooth → parear o adaptador (PIN 1234 ou 0000).\n" +
                    "3. Volte aqui e toque de novo.")
                .setPositiveButton("Abrir Bluetooth") { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                    catch (e: Throwable) { Log.e(TAG, "abrir BT settings", e) }
                }
                .setNegativeButton("Cancelar", null)
                .show()
            return null
        }
        return lista
    }

    @SuppressLint("MissingPermission")
    private fun rotuloItem(d: BluetoothDevice): String {
        val nome = try { d.name } catch (e: Throwable) {
            Log.w(TAG, "nome do dispositivo", e); null
        }
        val salvo = if (d.address == Prefs.elmMac(this)) "  ✓ salvo" else ""
        return "${nome ?: "sem nome"}$salvo\n${d.address}"
    }

    @SuppressLint("MissingPermission")
    private fun nomeDe(d: BluetoothDevice): String? =
        try { d.name } catch (e: Throwable) { Log.w(TAG, "nome do dispositivo", e); null }

    /** Salva a seleção com confirmação visível; devolve se salvou. */
    private fun salvarElm(d: BluetoothDevice): Boolean {
        val ok = Prefs.setElm(this, d.address, nomeDe(d))
        val rotulo = FluxoConexao.rotuloDispositivo(Prefs.elmNome(this), Prefs.elmMac(this))
        if (ok) {
            mostrarStatus("ELM327 salvo: $rotulo")
            toast("ELM327 salvo: $rotulo", longo = true)
        } else {
            Log.e(TAG, "Prefs.setElm falhou para ${d.address}")
            mostrarStatus("Não consegui salvar o ELM327 ($rotulo). Tente selecionar de novo.")
            toast("Falha ao salvar o ELM327", longo = true)
        }
        renderizar()
        return ok
    }

    private fun definirElm() {
        val adapter = adaptadorPronto() ?: return
        val lista = pareados(adapter) ?: return
        mostrarStatus("Escolha o ELM327 do veículo na lista (${lista.size} pareado(s))…")
        AlertDialog.Builder(this)
            .setTitle("ELM327 do veículo (gatilho da automação)")
            .setItems(lista.map { rotuloItem(it) }.toTypedArray()) { _, i ->
                salvarElm(lista[i])
            }
            .setNegativeButton("Cancelar") { _, _ ->
                mostrarStatus("Seleção cancelada. ELM327 salvo: " +
                    FluxoConexao.rotuloDispositivo(Prefs.elmNome(this), Prefs.elmMac(this)))
            }
            .show()
    }

    /**
     * Connect manual: usa o ELM327 salvo direto (sem lista); sem salvo,
     * abre a lista, salva a escolha e já conecta nela.
     */
    private fun conectarManual() {
        val adapter = adaptadorPronto() ?: return
        val macSalvo = Prefs.elmMac(this)
        if (macSalvo != null) {
            val rotulo = FluxoConexao.rotuloDispositivo(Prefs.elmNome(this), macSalvo)
            mostrarStatus("Conectando em $rotulo… (pode levar alguns segundos)")
            toast("Conectando em $rotulo…")
            iniciar(simulada = false, mac = macSalvo)
            return
        }
        val lista = pareados(adapter) ?: return
        mostrarStatus("Nenhum ELM327 salvo ainda — escolha o adaptador para conectar.")
        AlertDialog.Builder(this)
            .setTitle("Escolha o adaptador OBD")
            .setItems(lista.map { rotuloItem(it) }.toTypedArray()) { _, i ->
                if (salvarElm(lista[i])) {
                    mostrarStatus("Conectando em ${rotuloItem(lista[i]).replace("\n", " ")}…")
                    iniciar(simulada = false, mac = lista[i].address)
                }
            }
            .setNegativeButton("Cancelar") { _, _ -> mostrarStatus("Conexão cancelada.") }
            .show()
    }

    // ---------------- automação ----------------

    private fun alternarAutomacao() {
        if (Prefs.automacaoLigada(this)) {
            Prefs.setAutomacaoLigada(this, false)
            parar()
            mostrarStatus("Automação desligada.")
            toast("Automação desligada")
            renderizar()
            return
        }
        if (Prefs.elmMac(this) == null) {
            mostrarStatus("Primeiro defina o ELM327 do veículo.")
            toast("Primeiro toque em Definir ELM327", longo = true)
            comPermissoes(FluxoConexao.Acao.DEFINIR_ELM) { definirElm() }
            return
        }
        comPermissoes(FluxoConexao.Acao.AUTOMACAO) {
            // Localização "sempre" é solicitada à parte (Android 11+); a
            // negação não bloqueia a automação, só avisa que o GPS em
            // segundo plano pode não gravar.
            if (Build.VERSION.SDK_INT >= 29 && !concedida(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
                mostrarStatus("Para gravar o GPS com a tela apagada, permita " +
                    "localização \"o tempo todo\" na próxima tela.")
                val codigo = proximoCodigo++
                pedidos[codigo] = PedidoPermissao(
                    FluxoConexao.Acao.AUTOMACAO,
                    listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
                    ligarAutomacaoDeFato()
                }
                try {
                    ActivityCompat.requestPermissions(
                        this, arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), codigo)
                } catch (e: Throwable) {
                    Log.e(TAG, "pedir localização em segundo plano", e)
                    pedidos.remove(codigo)
                    ligarAutomacaoDeFato()
                }
            } else {
                ligarAutomacaoDeFato()
            }
        }
    }

    private fun ligarAutomacaoDeFato() {
        // Bateria sem restrição: a Samsung mata serviço em segundo plano.
        try {
            val pm = getSystemService(android.os.PowerManager::class.java)
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                mostrarStatus("Permita bateria sem restrição para a Samsung não " +
                    "matar o vigia em segundo plano.")
                startActivity(Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")))
            }
        } catch (e: Throwable) {
            Log.w(TAG, "pedir bateria sem restrição", e)
        }
        Prefs.setAutomacaoLigada(this, true)
        if (iniciarServico(LoggingService.ACAO_VIGIA)) {
            val rotulo = FluxoConexao.rotuloDispositivo(Prefs.elmNome(this), Prefs.elmMac(this))
            mostrarStatus("Automação ligada: aguardando $rotulo. " +
                "Grava só com o ELM327 conectado e motor ligado.")
            toast("Automação ligada — aguardando o veículo", longo = true)
        }
        renderizar()
    }

    // ---------------- serviço ----------------

    private fun iniciarServico(acao: String): Boolean {
        return try {
            ContextCompat.startForegroundService(this,
                Intent(this, LoggingService::class.java).setAction(acao))
            true
        } catch (e: Throwable) {
            Log.e(TAG, "startForegroundService $acao", e)
            mostrarStatus("Não consegui iniciar o serviço de registro: " +
                "${e.message ?: e.javaClass.simpleName}")
            toast("Falha ao iniciar o registro — veja o status", longo = true)
            false
        }
    }

    private fun iniciar(simulada: Boolean, mac: String?) {
        centralizou = false
        val intent = Intent(this, LoggingService::class.java).apply {
            action = LoggingService.ACAO_INICIAR
            putExtra(LoggingService.EXTRA_SIMULADA, simulada)
            putExtra(LoggingService.EXTRA_MAC, mac)
        }
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (e: Throwable) {
            Log.e(TAG, "iniciar sessão", e)
            mostrarStatus("Não consegui iniciar a conexão: ${e.message ?: e.javaClass.simpleName}")
            toast("Falha ao iniciar — veja o status na tela", longo = true)
        }
    }

    private fun parar() {
        try {
            startService(Intent(this, LoggingService::class.java).apply {
                action = LoggingService.ACAO_PARAR
            })
        } catch (e: Throwable) {
            Log.e(TAG, "parar serviço", e)
            mostrarStatus("Erro ao encerrar: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ---------------- configuração de envio / Maps (v0.3/v0.4) ----------------

    private fun configurarEnvio() {
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        fun campo(rotulo: String, valor: String): EditText {
            layout.addView(TextView(this).apply { text = rotulo })
            val e = EditText(this).apply { setText(valor); setSingleLine(true) }
            layout.addView(e)
            return e
        }
        val nomeVeiculo = campo("Nome do veículo", Prefs.nomeVeiculo(this))
        val cilindrada = campo("Cilindrada do motor em litros (ex.: 1.4, 2.0)",
            Prefs.cilindradaL(this).toString())
        val combustivel = campo("Combustível: gasolina, etanol, flex ou diesel",
            Prefs.combustivel(this))
        // Client ID embutido nunca é exibido: campo vazio = manter o atual.
        val clientId = campo("Client ID OAuth do Drive (vazio = manter embutido)", "")
        val url = campo("URL do receptor no PC (Tailscale), ex.: http://100.x.x.x:8765/rota",
            Prefs.urlEnvio(this))
        val token = campo("Token do receptor (o mesmo do receptor_rotas.py)",
            Prefs.tokenEnvio(this))
        AlertDialog.Builder(this)
            .setTitle("Veículo e envio automático")
            .setView(layout)
            .setPositiveButton("Salvar") { _, _ ->
                Prefs.setVeiculo(this, nomeVeiculo.text.toString(),
                    cilindrada.text.toString().replace(',', '.').toDoubleOrNull() ?: 1.4,
                    combustivel.text.toString())
                if (clientId.text.toString().isNotBlank())
                    Prefs.setDriveClientId(this, clientId.text.toString())
                Prefs.setEnvioHttp(this, url.text.toString(), token.text.toString())
                mostrarStatus("Configuração de envio salva.")
                toast("Configuração salva")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun abrirMaps(navegar: Boolean) {
        val campo = findViewById<EditText>(R.id.destino)
        val aviso = findViewById<TextView>(R.id.avisoDestino)
        val destino = MapsLinks.normalizar(campo.text?.toString())
        if (destino == null) {
            aviso.text = "Digite um destino (endereço ou nome do lugar) antes de " +
                if (navegar) "navegar." else "buscar."
            aviso.visibility = View.VISIBLE
            campo.requestFocus()
            toast("Digite um destino primeiro")
            return
        }
        aviso.visibility = View.GONE
        // Perguntar toda vez qual app de
        // navegação usar, nunca abrir o Maps no automático.
        android.app.AlertDialog.Builder(this)
            .setTitle(if (navegar) "Navegar com qual app?" else "Buscar com qual app?")
            .setItems(arrayOf("Waze", "Google Maps")) { _, qual ->
                abrirNoApp(destino, navegar, waze = qual == 0)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun abrirNoApp(destino: String, navegar: Boolean, waze: Boolean) {
        val aviso = findViewById<TextView>(R.id.avisoDestino)
        val tentativas: List<Pair<String, String?>> = if (waze) listOf(
            MapsLinks.uriWaze(destino, navegar)!! to MapsLinks.PACOTE_WAZE,
            MapsLinks.uriWaze(destino, navegar)!! to null
        ) else if (navegar) listOf(
            MapsLinks.uriNavegacao(destino)!! to MapsLinks.PACOTE_MAPS,
            MapsLinks.uriDirecoesWeb(destino)!! to null,
            MapsLinks.uriGeoBusca(destino)!! to null
        ) else listOf(
            MapsLinks.uriBuscaMaps(destino)!! to MapsLinks.PACOTE_MAPS,
            MapsLinks.uriGeoBusca(destino)!! to null,
            MapsLinks.uriBuscaMaps(destino)!! to null
        )
        for ((uri, pacote) in tentativas) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                if (pacote != null) intent.setPackage(pacote)
                startActivity(intent)
                val nomeApp = if (waze) "Waze" else "Google Maps"
                mostrarStatus(if (navegar) "Abrindo navegação no $nomeApp…"
                    else "Abrindo busca no $nomeApp…")
                return
            } catch (e: Throwable) {
                Log.w(TAG, "abrir Maps $uri", e)
            }
        }
        aviso.text = "Não consegui abrir o app escolhido neste aparelho."
        aviso.visibility = View.VISIBLE
        toast("Nenhum app de mapa disponível", longo = true)
    }

    // ---------------- renderização ----------------

    override fun onResume() {
        super.onResume()
        try { mapa?.onResume() } catch (e: Throwable) { Log.w(TAG, "mapa onResume", e) }
        handler.post(atualizar)
    }

    override fun onPause() {
        handler.removeCallbacks(atualizar)
        try { mapa?.onPause() } catch (e: Throwable) { Log.w(TAG, "mapa onPause", e) }
        super.onPause()
    }

    private fun renderizar() {
        val noite = ehNoite()
        if (iconeNoite != noite) {
            iconeNoite = noite
            marcador?.icon = iconeCarro()
        }
        val s = SessionState.atual
        fun fmt(v: Double, casas: Int) = String.format(Locale("pt", "BR"), "%.${casas}f", v)
        val local = mensagemLocal
        findViewById<TextView>(R.id.status).text =
            if (local != null && System.currentTimeMillis() < mensagemLocalAteMs) local
            else s.status + if (s.rodando) " · método: ${s.metodo}" +
                (s.precisaoGpsM?.let { " · GPS ±${it.toInt()} m" } ?: "") else ""
        findViewById<TextView>(R.id.velocidade).text = "${s.velocidadeKmh.toInt()} km/h"
        findViewById<TextView>(R.id.rpm).text = "${s.rpm.toInt()} rpm"
        findViewById<TextView>(R.id.consumoAtual).text =
            s.kmPorLitroAtual?.let { "${fmt(it, 1)} km/L" }
                ?: if (s.litrosHoraAtual > 0) "${fmt(s.litrosHoraAtual, 1)} L/h" else "—"
        findViewById<TextView>(R.id.consumoMedio).text =
            "Média: " + (s.kmPorLitroSessao?.let { "${fmt(it, 2)} km/L" } ?: "—")
        findViewById<TextView>(R.id.kmRodados).text = "${fmt(s.kmSessao, 1)} km"
        findViewById<TextView>(R.id.litrosSessao).text = "${fmt(s.litrosSessao, 2)} L"
        findViewById<Button>(R.id.btnConnect).text = when {
            s.rodando -> "Desconectar"
            s.conectando -> "Conectando…"
            else -> "Conectar"
        }
        val rotuloElm = FluxoConexao.rotuloDispositivo(Prefs.elmNome(this), Prefs.elmMac(this))
        findViewById<TextView>(R.id.statusAuto).text = buildString {
            append(if (Prefs.automacaoLigada(this@MainActivity)) "Automação LIGADA" else "Automação desligada")
            append(" · ELM327 salvo: ").append(rotuloElm)
            append("\nEstado: ").append(
                when {
                    s.conectando -> "conectando no ELM327…"
                    s.estadoRota == "GRAVANDO" -> "gravando rota"
                    s.estadoRota == "QUEDA_TOLERADA" -> "Bluetooth caiu, aguardando reconexão"
                    s.estadoRota == "CONECTADO_SEM_MOTOR" -> "conectado, aguardando motor"
                    else -> "aguardando o veículo"
                })
            append(" · fila de envio: ").append(s.filaPendente)
            append(" · Drive: ").append(if (DriveAuth.conectado(this@MainActivity)) "conectado" else "não")
            s.ultimaRota?.let { append("\n").append(it) }
        }
        findViewById<Button>(R.id.btnAutomacao).text =
            if (Prefs.automacaoLigada(this)) "Desligar automação" else "Ligar automação"
        findViewById<Button>(R.id.btnDrive).text =
            if (DriveAuth.conectado(this)) "Desconectar Drive" else "Conectar Drive"

        val m = mapa
        if (m != null && s.lat != null && s.lon != null) {
            try {
                val p = GeoPoint(s.lat, s.lon)
                marcador?.position = p
                synchronized(SessionState.trajeto) {
                    linhaTrajeto?.setPoints(SessionState.trajeto.map { GeoPoint(it.first, it.second) })
                }
                ultimaLat = s.lat; ultimaLon = s.lon
                if (!centralizou) { m.controller.setCenter(p); centralizou = true }
                else if (seguindo) m.controller.animateTo(p)
                m.invalidate()
            } catch (e: Throwable) {
                Log.w(TAG, "renderizar mapa", e)
            }
        }
    }

    // ---------------- ícone do carro orientado ----------------

    private var rumoAtual = 0f
    private var iconeNoite: Boolean? = null

    /** Noite = 18h30 às 6h30 (aproximação simples, sem API). */
    private fun ehNoite(): Boolean {
        val agora = java.util.Calendar.getInstance()
        val minutos = agora.get(java.util.Calendar.HOUR_OF_DAY) * 60 +
            agora.get(java.util.Calendar.MINUTE)
        return minutos >= 18 * 60 + 30 || minutos < 6 * 60 + 30
    }

    /** Carro visto de cima, desenhado na identidade do app (frente para cima). */
    private fun iconeCarro(): android.graphics.drawable.Drawable {
        val tam = 180
        val bmp = android.graphics.Bitmap.createBitmap(
            tam, 260, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.translate(0f, 60f)
        if (ehNoite()) {
            // Feixe dos faróis: dois cones de luz amarelada à frente.
            for (cx in listOf(61f, 119f)) {
                val feixe = android.graphics.Path().apply {
                    moveTo(cx - 7f, 18f)
                    lineTo(cx + 7f, 18f)
                    lineTo(cx + 34f, -70f)
                    lineTo(cx - 34f, -70f)
                    close()
                }
                c.drawPath(feixe, android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    shader = android.graphics.LinearGradient(0f, 18f, 0f, -70f,
                        android.graphics.Color.parseColor("#99FFE9A8"),
                        android.graphics.Color.parseColor("#00FFE9A8"),
                        android.graphics.Shader.TileMode.CLAMP)
                })
            }
            // brilho nos faróis
            for (cx in listOf(61f, 119f)) {
                c.drawCircle(cx, 20f, 16f, android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    shader = android.graphics.RadialGradient(cx, 20f, 16f,
                        android.graphics.Color.parseColor("#CCFFF3C4"),
                        android.graphics.Color.parseColor("#00FFF3C4"),
                        android.graphics.Shader.TileMode.CLAMP)
                })
            }
        }
        fun tinta(cor: String) = android.graphics.Paint(
            android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor(cor)
        }
        // sombra suave
        c.drawOval(38f, 22f, 146f, 168f, tinta("#33000000"))
        // rodas discretas
        val roda = tinta("#101820")
        for (x in listOf(34f, 132f)) for (y in listOf(38f, 118f))
            c.drawRoundRect(x, y, x + 14f, y + 30f, 6f, 6f, roda)
        // carroceria com degradê (verde-menta escuro -> claro)
        val corpo = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(45f, 0f, 135f, 0f,
                android.graphics.Color.parseColor("#0B5C46"),
                android.graphics.Color.parseColor("#17B98A"),
                android.graphics.Shader.TileMode.CLAMP)
        }
        val silhueta = android.graphics.Path().apply {
            moveTo(62f, 14f)
            cubicTo(78f, 6f, 102f, 6f, 118f, 14f)
            cubicTo(134f, 24f, 140f, 44f, 140f, 76f)
            lineTo(140f, 128f)
            cubicTo(140f, 152f, 128f, 166f, 108f, 168f)
            lineTo(72f, 168f)
            cubicTo(52f, 166f, 40f, 152f, 40f, 128f)
            lineTo(40f, 76f)
            cubicTo(40f, 44f, 46f, 24f, 62f, 14f)
            close()
        }
        c.drawPath(silhueta, corpo)
        // contorno claro fino
        c.drawPath(silhueta, android.graphics.Paint(
            android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 3f
            color = android.graphics.Color.parseColor("#E8FFF6")
        })
        // vidros com degradê azulado
        val vidro = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(0f, 40f, 0f, 140f,
                android.graphics.Color.parseColor("#DFF6FF"),
                android.graphics.Color.parseColor("#7FB6CC"),
                android.graphics.Shader.TileMode.CLAMP)
        }
        // para-brisa
        c.drawRoundRect(54f, 46f, 126f, 74f, 14f, 14f, vidro)
        // teto
        c.drawRoundRect(56f, 78f, 124f, 118f, 12f, 12f, tinta("#0E7A5B"))
        // vidro traseiro
        c.drawRoundRect(58f, 122f, 122f, 142f, 10f, 10f, vidro)
        // retrovisores
        c.drawRoundRect(30f, 58f, 44f, 72f, 6f, 6f, tinta("#0B5C46"))
        c.drawRoundRect(136f, 58f, 150f, 72f, 6f, 6f, tinta("#0B5C46"))
        // faróis
        val farol = tinta("#FFE9A8")
        c.drawOval(50f, 14f, 72f, 26f, farol)
        c.drawOval(108f, 14f, 130f, 26f, farol)
        // lanternas traseiras
        val lanterna = tinta("#FF6B5E")
        c.drawRoundRect(50f, 156f, 72f, 164f, 4f, 4f, lanterna)
        c.drawRoundRect(108f, 156f, 130f, 164f, 4f, 4f, lanterna)
        return android.graphics.drawable.BitmapDrawable(resources, bmp)
    }

    private fun girarCarro(rumoGraus: Float, firme: Boolean = false) {
        // Suaviza a virada; em movimento (firme) ignora tremida pequena
        // e acompanha a rua sem balançar.
        var delta = ((rumoGraus - rumoAtual + 540f) % 360f) - 180f
        if (firme && kotlin.math.abs(delta) < 3f) return
        val fator = if (firme) 0.6f else 0.35f
        rumoAtual = (rumoAtual + delta * fator + 360f) % 360f
        marcador?.rotation = rumoAtual
        mapa?.invalidate()
    }

    /** Bússola do aparelho: o carro aponta para onde o dispositivo está virado. */
    private fun iniciarBussola() {
        try {
            val sm = getSystemService(android.hardware.SensorManager::class.java)
            val acelerometro = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
            val magnetico = sm.getDefaultSensor(android.hardware.Sensor.TYPE_MAGNETIC_FIELD)
            if (acelerometro == null || magnetico == null) return
            val gravidade = FloatArray(3); val campo = FloatArray(3)
            var temGravidade = false; var temCampo = false
            val listener = object : android.hardware.SensorEventListener {
                override fun onSensorChanged(e: android.hardware.SensorEvent) {
                    when (e.sensor.type) {
                        android.hardware.Sensor.TYPE_ACCELEROMETER -> {
                            System.arraycopy(e.values, 0, gravidade, 0, 3); temGravidade = true
                        }
                        android.hardware.Sensor.TYPE_MAGNETIC_FIELD -> {
                            System.arraycopy(e.values, 0, campo, 0, 3); temCampo = true
                        }
                    }
                    if (!temGravidade || !temCampo) return
                    // Acima de 10 km/h quem manda é o rumo do GPS (rua);
                    // abaixo disso, a bússola do aparelho.
                    if (SessionState.atual.velocidadeKmh > 10) return
                    val rot = FloatArray(9); val orient = FloatArray(3)
                    if (android.hardware.SensorManager.getRotationMatrix(
                            rot, null, gravidade, campo)) {
                        android.hardware.SensorManager.getOrientation(rot, orient)
                        val azimute = Math.toDegrees(orient[0].toDouble()).toFloat()
                        girarCarro((azimute + 360f) % 360f)
                    }
                }
                override fun onAccuracyChanged(sensor: android.hardware.Sensor?, acc: Int) {}
            }
            sm.registerListener(listener, acelerometro,
                android.hardware.SensorManager.SENSOR_DELAY_UI)
            sm.registerListener(listener, magnetico,
                android.hardware.SensorManager.SENSOR_DELAY_UI)
        } catch (e: Throwable) {
            Log.w(TAG, "bússola", e)
        }
    }

    // ---------------- menu, abas, rotas, localização ----------------

    private fun abrirMenu(abrir: Boolean) {
        findViewById<View>(R.id.menuLateral).visibility =
            if (abrir) View.VISIBLE else View.GONE
        findViewById<View>(R.id.scrim).visibility =
            if (abrir) View.VISIBLE else View.GONE
        if (abrir) findViewById<TextView>(R.id.menuVeiculo).text =
            "${Prefs.nomeVeiculo(this)} · ${Prefs.cilindradaL(this)} · ${Prefs.combustivel(this)}"
    }

    private fun mostrarAba(rotas: Boolean) {
        findViewById<View>(R.id.painelRotas).visibility =
            if (rotas) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.abaMapa).setTextColor(
            android.graphics.Color.parseColor(if (rotas) "#8FA6BC" else "#2EE6A8"))
        findViewById<TextView>(R.id.abaRotas).setTextColor(
            android.graphics.Color.parseColor(if (rotas) "#2EE6A8" else "#8FA6BC"))
        if (rotas) carregarRotas()
    }

    private fun atualizarBotaoSeguir() {
        findViewById<TextView>(R.id.btnSeguir).setTextColor(
            android.graphics.Color.parseColor(if (seguindo) "#2EE6A8" else "#8FA6BC"))
    }

    /** Localização atual do aparelho para o mapa acompanhar mesmo sem rota. */
    private fun iniciarLocalizacao() {
        try {
            if (ContextCompat.checkSelfPermission(this,
                    Manifest.permission.ACCESS_FINE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED) return
            val lm = getSystemService(android.location.LocationManager::class.java)
            val listener = object : android.location.LocationListener {
                override fun onLocationChanged(loc: android.location.Location) {
                    ultimaLat = loc.latitude; ultimaLon = loc.longitude
                    val m = mapa ?: return
                    val p = GeoPoint(loc.latitude, loc.longitude)
                    if (SessionState.atual.lat == null) marcador?.position = p
                    // Acima de 10 km/h o ícone segue a rua (rumo do GPS), firme.
                    if (loc.hasBearing() && loc.speed * 3.6f > 10f)
                        girarCarro(loc.bearing, firme = true)
                    if (!centralizou) { m.controller.setCenter(p); centralizou = true }
                    else if (seguindo && SessionState.atual.lat == null)
                        m.controller.animateTo(p)
                    m.invalidate()
                }
                @Deprecated("compat") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
                override fun onProviderEnabled(p: String) {}
                override fun onProviderDisabled(p: String) {}
            }
            for (prov in listOf(android.location.LocationManager.GPS_PROVIDER,
                    android.location.LocationManager.NETWORK_PROVIDER)) {
                runCatching {
                    lm.getLastKnownLocation(prov)?.let { listener.onLocationChanged(it) }
                    lm.requestLocationUpdates(prov, 2_000L, 5f, listener)
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "localização", e)
        }
    }

    private fun confirmarApagarRotas() {
        AlertDialog.Builder(this)
            .setTitle("Apagar todas as rotas?")
            .setMessage("O histórico gravado neste aparelho será removido. " +
                "Arquivos já enviados ao Drive não são apagados.")
            .setPositiveButton("Apagar") { _, _ ->
                Thread {
                    val n = runCatching { Db(this).apagarTodasRotas() }.getOrDefault(0)
                    runOnUiThread {
                        abrirMenu(false)
                        mostrarStatus("$n rota(s) apagada(s).")
                        toast("$n rota(s) apagada(s)")
                        if (findViewById<View>(R.id.painelRotas).visibility == View.VISIBLE)
                            carregarRotas()
                    }
                }.start()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun carregarRotas() {
        val lista = findViewById<android.widget.LinearLayout>(R.id.listaRotas)
        lista.removeAllViews()
        Thread {
            val rotas = runCatching { Db(this).listarRotas() }.getOrDefault(emptyList())
            runOnUiThread {
                val totalKm = rotas.sumOf { maxOf(it.kmObd, it.kmGps) }
                val totalL = rotas.sumOf { it.litros }
                findViewById<TextView>(R.id.resumoRotas).text =
                    "${rotas.size} rota(s) · ${fmtPt(totalKm, 1)} km · ${fmtPt(totalL, 2)} L" +
                    if (totalL > 0) " · média ${fmtPt(totalKm / totalL, 2)} km/L" else ""
                if (rotas.isEmpty()) {
                    lista.addView(TextView(this).apply {
                        text = "Nenhuma rota gravada ainda. Ligue a automação no menu ☰ e dirija com o ELM327 conectado."
                        setTextColor(android.graphics.Color.parseColor("#8FA6BC"))
                        textSize = 14f
                    })
                }
                for (r in rotas) lista.addView(cartaoRota(r))
            }
        }.start()
    }

    private fun fmtPt(v: Double, casas: Int) =
        String.format(Locale("pt", "BR"), "%.${casas}f", v)

    private fun cartaoRota(r: RotaResumo): View {
        val km = maxOf(r.kmObd, r.kmGps)
        val data = java.text.SimpleDateFormat("dd/MM/yyyy · HH:mm", Locale("pt", "BR"))
            .format(java.util.Date(r.inicioMs))
        val durMin = ((r.fimMs ?: r.inicioMs) - r.inicioMs) / 60_000
        val media = if (r.litros > 0) "${fmtPt(km / r.litros, 2)} km/L" else "— km/L"
        val card = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card)
            setPadding(40, 32, 40, 32)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 24 }
            isClickable = true
            setOnClickListener { abrirRotaNoMapa(r) }
        }
        card.addView(TextView(this).apply {
            text = data + if (r.simulada) "  ·  demo" else ""
            setTextColor(android.graphics.Color.parseColor("#F2F7FB"))
            textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = "${fmtPt(km, 1)} km · ${fmtPt(r.litros, 2)} L · $media · $durMin min" +
                if (r.paradoTransitoMs > 0) " · parado ${r.paradoTransitoMs / 60_000} min" else ""
            setTextColor(android.graphics.Color.parseColor("#2EE6A8"))
            textSize = 14f
        })
        card.addView(TextView(this).apply {
            text = if (r.pontosGps > 0) "Toque para ver o trajeto no mapa"
                   else "Sem trajeto GPS nesta rota"
            setTextColor(android.graphics.Color.parseColor("#5E748C"))
            textSize = 12f
        })
        return card
    }

    private fun abrirRotaNoMapa(r: RotaResumo) {
        Thread {
            val pontos = runCatching { Db(this).pontosDaRota(r.id) }.getOrDefault(emptyList())
            runOnUiThread {
                mostrarAba(rotas = false)
                seguindo = false; atualizarBotaoSeguir()
                val m = mapa
                if (m != null && pontos.isNotEmpty()) {
                    val geo = pontos.map { GeoPoint(it.first, it.second) }
                    linhaTrajeto?.setPoints(geo)
                    marcador?.position = geo.first()
                    val box = org.osmdroid.util.BoundingBox.fromGeoPoints(geo)
                    runCatching { m.zoomToBoundingBox(box, true, 80) }
                    m.invalidate()
                }
                val km = maxOf(r.kmObd, r.kmGps)
                mostrarStatus("Rota ${fmtPt(km, 1)} km · ${fmtPt(r.litros, 2)} L" +
                    if (r.litros > 0) " · ${fmtPt(km / r.litros, 2)} km/L" else "")
            }
        }.start()
    }

    companion object {
        private const val TAG = "AutoObd"
    }
}
