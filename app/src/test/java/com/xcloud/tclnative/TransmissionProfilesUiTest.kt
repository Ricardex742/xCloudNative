package com.xcloud.tclnative

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import com.xcloud.tclnative.i18n.AppLanguage
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.net.NetworkAnalysisResult
import com.xcloud.tclnative.net.NetworkAnalysisStage
import com.xcloud.tclnative.settings.SessionOptionsStore
import com.xcloud.tclnative.settings.StreamNetworkMode
import com.xcloud.tclnative.settings.TransmissionPreset
import com.xcloud.tclnative.settings.UiTheme
import com.xcloud.tclnative.ui.dashboard.ConsoleDialog
import com.xcloud.tclnative.ui.dashboard.DashboardTheme
import com.xcloud.tclnative.ui.dashboard.NetworkAnalysisPanel
import com.xcloud.tclnative.ui.dashboard.TransmissionProfilePanel
import com.xcloud.tclnative.webrtc.StreamResolution
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class TransmissionProfilesUiTest {
    private val looper get() = shadowOf(Looper.getMainLooper())

    @Test fun nativeProfilesAndNetworkLoadingUseEveryTheme() = withActivity { activity ->
        val store = SessionOptionsStore(activity, "transmission-ui-themes")
        val scope = CoroutineScope(Dispatchers.Main)
        val profiles = mutableSetOf<Int>()
        val loading = mutableSetOf<Int>()
        try {
            for (theme in UiTheme.entries) {
                DashboardTheme.apply(activity, theme)
                val profile = TransmissionProfilePanel(activity, store, "game", "Demo", null) {}.show()
                assertTrue(views(profile.body).filterIsInstance<TextView>().any { it.text.toString() == "Ajustes de rede" })
                profiles += capture(profile, "profile-${theme.name.lowercase()}")
                profile.dismiss()

                val pending = CompletableDeferred<NetworkAnalysisResult>()
                val network = NetworkAnalysisPanel(activity, scope, "Wi-Fi", "Xbox Cloud Gaming", false, {
                    it(NetworkAnalysisStage.SERVER)
                    pending.await()
                }, opened = {}, back = {}).show()
                looper.idle()
                assertTrue(views(network.body).filterIsInstance<TextView>().any { it.text.toString() == "Analisando a rede" })
                loading += capture(network, "network-${theme.name.lowercase()}")
                pending.complete(NetworkAnalysisResult(32.5, 56.0))
                looper.idle()
                assertTrue(views(network.body).filterIsInstance<TextView>().any { it.text.contains("Indisponível") })
                network.dismiss()
                looper.idle()
            }
        } finally {
            scope.cancel()
        }
        assertEquals(UiTheme.entries.size, profiles.size)
        assertEquals(UiTheme.entries.size, loading.size)
    }

    @Test fun customSettingsKeepImageAndNetworkIndependentAndUseTheSelectedScope() = withActivity { activity ->
        val store = SessionOptionsStore(activity, "transmission-ui-actions")
        val profile = TransmissionProfilePanel(activity, store, "game", "Demo", null) {}
        click(profile.show(), "Resolução da transmissão")
        click(latest(), "1080p HQ")
        click(latest(), "Adaptação à conexão")
        click(latest(), "Priorizar qualidade")
        click(latest(), "Bitrate máximo")
        val slider = latest().body.findViewWithTag<SeekBar>("transmission-bitrate")
        slider.progress = 11
        click(latest(), "Salvar")
        assertEquals(StreamNetworkMode.QUALITY, store.read().networkMode)
        assertEquals(StreamResolution.HD_1080_HQ, store.read().resolution)
        assertEquals(12000, store.read().maxBitrateKbps)
        click(latest(), "Este jogo: Demo")
        click(latest(), "Economia de dados")
        assertEquals(TransmissionPreset.ECONOMY, store.read("game").preset)
        assertEquals(5000, store.read("game").maxBitrateKbps)
        assertEquals(12000, store.read().maxBitrateKbps)
        click(latest(), "Usar o padrão das partidas")
        assertEquals(store.read(), store.read("game"))
    }

    private fun latest() = ShadowDialog.getLatestDialog() as ConsoleDialog

    private fun click(dialog: ConsoleDialog, label: String) {
        views(dialog.body).filterIsInstance<TextView>().single {
            it.isClickable && it.text.toString().removePrefix("✓").removePrefix("○").trimStart().startsWith(label)
        }.performClick()
        looper.idle()
    }

    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup) {
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) }
    } else emptyList()

    private fun capture(dialog: ConsoleDialog, file: String): Int {
        val view = dialog.panel
        view.measure(View.MeasureSpec.makeMeasureSpec(1060, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(648, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertTrue(view.height in 1..648)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        return try {
            view.draw(canvas)
            val output = File("build/reports/themes/transmission/$file.png")
            output.parentFile.mkdirs()
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            IntArray(bitmap.width * bitmap.height).also {
                bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            }.contentHashCode()
        } finally {
            canvas.setBitmap(null)
            bitmap.recycle()
        }
    }

    private fun withActivity(run: (Activity) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        activity.setContentView(FrameLayout(activity))
        UiText.apply(activity, AppLanguage.PORTUGUESE)
        try {
            run(activity)
        } finally {
            ShadowDialog.getLatestDialog()?.dismiss()
            DashboardTheme.apply(activity, UiTheme.GREEN)
            looper.idle()
            controller.pause().stop().destroy()
        }
    }
}
