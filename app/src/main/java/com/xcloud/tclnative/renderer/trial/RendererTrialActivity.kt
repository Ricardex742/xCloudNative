package com.xcloud.tclnative.renderer.trial

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.AppearanceSettingsStore
import com.xcloud.tclnative.ui.ImmersiveWindow
import com.xcloud.tclnative.ui.dashboard.ConsoleDialog
import com.xcloud.tclnative.ui.dashboard.DashboardTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnectionFactory
import org.webrtc.FsrWindowOrientation

class RendererTrialActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var stage: FrameLayout
    private lateinit var status: TextView
    private var active: Job? = null
    private var panel: ConsoleDialog? = null
    private val titleText get() = UiText.text("Comparar renderizadores")
    private val token by lazy { intent.getStringExtra("trial_id")?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,50}")) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiText.install(this)
        DashboardTheme.apply(this, AppearanceSettingsStore(this).read())
        ImmersiveWindow.apply(window)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        stage = FrameLayout(this)
        root.addView(stage, FrameLayout.LayoutParams(-1,-1))
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xCC181818.toInt())
            setPadding(16,6,16,6)
        }
        root.addView(status, FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.START))
        setContentView(root)
        root.post {
            if (!isFinishing && !isDestroyed) {
                if (token != null) startTrial() else showPanel(null, null)
            }
        }
    }

    private fun label(path: TrialPath) = when (path) {
        TrialPath.ORIGINAL -> UiText.text("Imagem original")
        TrialPath.DIRECT -> UiText.text("Saída direta")
        TrialPath.SHARP_100 -> UiText.join(UiText.text("Nitidez simples"), " 100%")
        TrialPath.FSR1 -> path.upscale.label
    }

    private fun startTrial() {
        if (active?.isActive == true) return
        active = scope.launch {
            val runs = JSONArray()
            val report = JSONObject().put("device", Build.MODEL).put("sdk", Build.VERSION.SDK_INT)
                .put("clip", "1080p60-avc-v1").put("runs", runs)
            try {
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                    .createInitializationOptions())
                val reference = withContext(Dispatchers.IO) {
                    assets.open("renderer-trial/reference.png").use { checkNotNull(BitmapFactory.decodeStream(it)) }
                }
                try {
                    val trial = RendererTrial(stage, reference)
                    val order = TrialPath.entries + TrialPath.entries.reversed()
                    for ((index, path) in order.withIndex()) {
                        status.text = getString(com.xcloud.tclnative.R.string.renderer_trial_progress, index+1, order.size, label(path))
                        val result = try {
                            trial.run(path)
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (error: Exception) {
                            Log.w("RendererTrial", path.name, error)
                            JSONObject().put("path", path.name).put("error", error.message ?: error.javaClass.simpleName)
                        }
                        runs.put(result)
                        Log.i("RendererTrial", "PASS ${token.orEmpty()} $index $result")
                    }
                    // Keep both original measurements, even on devices where a third
                    // draw verifies a correction for subsequent playback.
                    val rows = List(runs.length()) { runs.getJSONObject(it) }
                    val proposed = proposedReversal(rows)
                    if (proposed != null) {
                        val verification = trial.run(TrialPath.FSR1, proposed)
                        if (confirmsOrientation(verification, proposed, rows.first().getString("decoder"))) {
                            val saved = withContext(Dispatchers.IO) {
                                FsrWindowOrientation.save(applicationContext, proposed)
                            }
                            report.put("orientationSaved", saved)
                        }
                    }
                } finally { reference.recycle() }
                report.put("complete", true)
                logCompletion(report)
                showPanel(report,null)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                val failure = error.javaClass.simpleName + " " + error.message.orEmpty().take(160)
                report.put("complete", false).put("error",failure)
                Log.w("RendererTrial", failure, error)
                logCompletion(report)
                showPanel(report,failure)
            }
        }
    }

    // Android caps individual log entries. Keep the driver summary independent of report size.
    private fun logCompletion(report: JSONObject) {
        val header = JSONObject()
        report.keys().forEach { if (it != "runs") header.put(it, report.get(it)) }
        Log.i("RendererTrial", "RESULT ${token.orEmpty()} $header")
    }

    private fun showPanel(report: JSONObject?, error: String?) {
        status.text = ""
        if (isFinishing || isDestroyed) return
        panel = ConsoleDialog(this,titleText).apply {
            if (report == null) {
                body.addView(text(UiText.text("O mesmo clipe 1080p60 passa duas vezes por cada renderizador. Aguarde com a tela aberta.")))
            } else {
                error?.let { body.addView(text(it)) }
                val rows = report.getJSONArray("runs")
                for (path in TrialPath.entries) {
                    val matching = (0 until rows.length()).map { rows.getJSONObject(it) }.filter { it.getString("path") == path.name }
                    if (matching.isEmpty()) continue
                    val valid = matching.filterNot { it.has("error") || it.optBoolean("verticallyInverted") }
                    fun mean(key: String): String {
                        val numbers = valid.filterNot { it.isNull(key) }.map { it.getDouble(key) }
                        return if (numbers.isEmpty()) "—" else String.format(UiText.locale,"%.1f",numbers.average())
                    }
                    matching.firstOrNull { it.has("error") }?.let {
                        body.addView(text(UiText.join(label(path), " · ", UiText.text("Indisponível"), "\n", it.getString("error")), 16))
                    }
                    if (matching.any { it.optBoolean("verticallyInverted") }) {
                        body.addView(text(UiText.join(label(path), " · ", getString(com.xcloud.tclnative.R.string.renderer_trial_inverted)), 16))
                    }
                    if (valid.isEmpty()) continue
                    body.addView(text("${label(path)} · ${path.width}×${path.height} · ${valid.size}/${matching.size}\nCPU ${mean("cpuMsPerSecond")} ms/s   ·   P95 ${mean("ageP95ms")} ms   ·   PSNR ${mean("surfacePsnr")} dB",18))
                }
                body.addView(text(UiText.text("P95 mede da entrada no decoder até a leitura da superfície. PSNR compara a captura com a referência antes do painel."),16))
                addMenuItem(UiText.text("Copiar diagnóstico")) {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(titleText, report.toString(2)))
                    showPanel(report,error)
                }
            }
            addAction(if (report == null) UiText.text("Iniciar") else UiText.text("Testar novamente")) { startTrial() }
            addAction(UiText.text("Voltar")) { finish() }
            setOnCancelListener { finish() }
            show()
        }
    }

    override fun onStop() {
        super.onStop()
        if (active?.isActive == true) { active?.cancel(); finish() }
    }

    override fun onDestroy() {
        scope.cancel()
        panel?.dismiss()
        super.onDestroy()
    }
}
