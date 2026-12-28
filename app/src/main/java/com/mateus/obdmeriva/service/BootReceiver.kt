package com.mateus.obdmeriva.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.mateus.obdmeriva.auto.Prefs

/**
 * Após reiniciar o celular, religa o vigia se a automação estiver ligada
 * (BOOT_COMPLETED é exceção permitida para iniciar foreground service).
 * Também acorda o vigia quando o ELM327 conhecido conecta via Bluetooth,
 * para encurtar a detecção — quem decide gravar é sempre a conexão OBD
 * com motor ligado, nunca movimento.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!Prefs.automacaoLigada(context)) return
        val acao = intent?.action
        if (acao == Intent.ACTION_BOOT_COMPLETED ||
            acao == "android.bluetooth.device.action.ACL_CONNECTED" ||
            acao == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, LoggingService::class.java)
                        .setAction(LoggingService.ACAO_VIGIA))
            }
        }
    }
}
