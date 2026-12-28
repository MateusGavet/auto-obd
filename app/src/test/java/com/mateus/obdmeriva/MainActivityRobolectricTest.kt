package com.mateus.obdmeriva

import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.mateus.obdmeriva.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Regressão do crash de abertura da v0.1: o APK manual não tinha as classes
 * R das bibliotecas (org.osmdroid.library.R / androidx.core.R) e o app
 * fechava ao inflar o MapView. Este teste executa onCreate/onStart/onResume
 * de verdade (Robolectric, SDK 34) e exige a tela aberta com o botão Connect.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityRobolectricTest {
    @Test
    fun abreSemCrash() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertFalse(activity.isFinishing)
        assertEquals("Connect", activity.findViewById<Button>(R.id.btnConnect).text.toString())
        controller.pause().stop().destroy()
    }

    /** v0.3: destino vazio não abre nada e avisa na tela (sem crash). */
    @Test
    fun navegarSemDestinoAvisaENaoAbre() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        // Drena intents da abertura (ex.: pedido de permissões do onCreate).
        while (shadowOf(activity).nextStartedActivity != null) { /* descarta */ }
        activity.findViewById<Button>(R.id.btnNavegar).performClick()
        val aviso = activity.findViewById<TextView>(R.id.avisoDestino)
        assertEquals(View.VISIBLE, aviso.visibility)
        assertTrue(aviso.text.toString().contains("Digite um destino"))
        assertNull(shadowOf(activity).nextStartedActivity)
        controller.pause().stop().destroy()
    }

    /** v0.3: com destino, Navegar dispara o intent google.navigation no pacote do Maps. */
    @Test
    fun navegarComDestinoAbreIntentDoMaps() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        while (shadowOf(activity).nextStartedActivity != null) { /* descarta abertura */ }
        activity.findViewById<EditText>(R.id.destino).setText("Pátio Batel, Curitiba")
        activity.findViewById<Button>(R.id.btnNavegar).performClick()
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals("com.google.android.apps.maps", intent.`package`)
        assertEquals(
            "google.navigation:q=P%C3%A1tio%20Batel%2C%20Curitiba",
            intent.dataString)
        controller.pause().stop().destroy()
    }
}
