package com.xcloud.tclnative

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Parcel
import android.os.Looper
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.xcloud.tclnative.diagnostics.*
import com.xcloud.tclnative.renderer.FrameGenerationPhase
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.ui.MainActivity
import com.xcloud.tclnative.ui.dashboard.*
import com.xcloud.tclnative.webrtc.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.io.ByteArrayOutputStream
import org.json.JSONObject

class DiagnosticDownloadProvider : ContentProvider() {
    val bytes = ByteArrayOutputStream()
    lateinit var entry: ContentValues
    lateinit var collection: Uri
    @Volatile var published = false
    @Volatile var removed = false
    var rejectPublication = false

    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        collection = uri
        entry = ContentValues(values)
        assertEquals(1, entry.getAsInteger(MediaStore.MediaColumns.IS_PENDING).toInt())
        return uri.buildUpon().appendPath("1").build()
    }
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
        if (rejectPublication) return 0
        assertEquals(0, values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        published = true
        return 1
    }
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
        removed = true
        return 1
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?,
                       sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri) = "application/json"
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],qualifiers="w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SessionReportUiTest {
    class NoDocumentPickerActivity : MainActivity() {
        override fun startActivityForResult(intent: Intent, requestCode: Int) {
            if (intent.action == Intent.ACTION_CREATE_DOCUMENT) throw ActivityNotFoundException()
            super.startActivityForResult(intent, requestCode)
        }
    }

    private fun all(v: View): List<View> = listOf(v)+if(v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun label(v: View,s: String)=all(v).filterIsInstance<TextView>().single { it.text.toString()==s }
    private fun demo(): SessionReport {
        val t=SessionReportTracker("PARTIDA DE DEMONSTRAÇÃO","Android TV • exemplo","720p • Compatibilidade",30) { 10000 }
        t.begin(0,"Ethernet • dados de demonstração")
        t.timeline = PlaybackTimeline(2, PlaybackOrigin.CATALOG) { 0 }
        repeat(10) { i -> t.add((i+1)*1000L,StreamMetrics(width=1280,height=720,codec="H264",decoder="MediaCodec",
            rttMs=42.0,jitterMs=4.0,packetLossPercent=.2,fps=30.0,bitrateMbps=5.0,decodeMs=7.0,intervalSeconds=1.0,
            totalReceivedVideoBytes=(i+1)*625000L,videoStreamId="v",transportId="t",transportReceivedBytes=(i+1)*650000L,
            transportSentBytes=(i+1)*20000L,droppedFrames=0),InputMetrics(sentBytes=(i+1)*2280L)) }
        return t.finish(10000,SessionEnd.USER)!!
    }
    @Test fun startupShowsMeasuredStagesAndKeepsMissingStagesUnavailable() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val timeline = PlaybackTimeline(1, PlaybackOrigin.CATALOG) { 1_000L }
            timeline.enableFilterTiming()
            timeline.mark(0, PlaybackStage.FIRST_TRACK_FRAME, 1_040L)
            timeline.recordFilterCompile(1_042_000_000L, 1_045_500_000L, true)
            timeline.markFirstSubmission(0, 1_060_000_000L)
            var exports = 0
            val diag = StartupTimingPanel.show(controller.get(), "Jogo de teste", timeline.snapshot(), export = { exports++ }) {}
            try {
                label(diag.body, "Conexão de mídia pronta")
                label(diag.body, "Medição indisponível")
                label(diag.body, "20 ms")
                label(diag.body, "3,5 ms · Programas: 1 · Falhas: 0")
                label(diag.panel, "EXPORTAR DIAGNÓSTICO").performClick()
                assertEquals(1, exports)
                assertTrue(diag.isShowing)
            } finally { diag.dismiss() }
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun interruptionSurvivesStorageEvenWhenTheUserEndsTheSession() {
        val app=org.robolectric.RuntimeEnvironment.getApplication()
        val reason=SessionFailure.from(java.io.IOException("ICE: FAILED"))
        val report=demo().copy(end=SessionEnd.USER,interruption=reason,interruptionDetails="Toque 1920x1080; enviados 185")
        val store=SessionReportStore(app);store.save(report)
        assertEquals(reason,store.read()!!.interruption)
        assertEquals(report.interruptionDetails,store.read()!!.interruptionDetails)
        assertTrue(store.read()!!.text().contains("Primeira interrupção observada"))
        val prefs=app.getSharedPreferences("session_diagnostic",0)
        val legacy=org.json.JSONObject(prefs.getString("last",null)!!).apply { remove("interruption") }
        prefs.edit().putString("last",legacy.toString()).commit()
        assertNull(store.read()!!.interruption)
    }
    @Test fun latestReportSurvivesActivityRecreationAndCorruptOrFutureRecordsAreIgnored() {
        var c=Robolectric.buildActivity(Activity::class.java).setup()
        val original=demo(); SessionReportStore(c.get()).save(original)
        c.pause().stop().destroy(); c=Robolectric.buildActivity(Activity::class.java).setup()
        val context=c.get(); assertEquals(original,SessionReportStore(context).read())
        val withInput=original.copy(inputDetails="xCLOUD 0.24 • Entrada inicial: nativo • desativado para HUD • 1280×720")
        SessionReportStore(context).save(withInput)
        assertEquals(withInput,SessionReportStore(context).read())
        for(invalid in listOf("bad JSON","{\"schema\":2}","{\"schema\":1,\"end\":\"UNKNOWN\"}")) {
            context.getSharedPreferences("session_diagnostic",0).edit().putString("last",invalid).commit()
            assertNull(SessionReportStore(context).read())
        }
        c.pause().stop().destroy()
    }
    @Test fun imageHistoryShowsRequestedAndObservedStageEvenWithoutChartPoints() {
        val c = Robolectric.buildActivity(Activity::class.java).setup()
        val request = ImageRequest.from(ImageProfiles.apply(PlaybackSettings(), ImageProfile.FSR))
        val filter = ImageFilterSample(false, ImageProfile.FSR, 100, FsrMode.FSR1, 100, 0,
            2112,974,false,requested=request,fsrStage=org.webrtc.FsrUpscaler.Stage.RCAS,
            sourceWidth=2112,sourceHeight=976)
        val report = demo().copy(health = SessionHealth(profileChanges = listOf(
            ImageProfileChange(500,request,filter), ImageProfileChange(3500,request.copy(profile=ImageProfile.HDR)))))
        try {
            val dialog = SessionHealthPanel(c.get(), {}, {}).details(report) {}
            assertTrue(label(dialog.body,"Mudanças de perfil").performClick())
            val changes = ShadowDialog.getLatestDialog() as ConsoleDialog
            val text = all(changes.body).filterIsInstance<TextView>().joinToString { it.text }
            for (part in listOf("0:00:03","Perfil solicitado","HDR10+","não confirmado","Tratamento aplicado","RCAS"))
                assertTrue("Missing $part in $text",text.contains(part))
        } finally { c.pause().stop().destroy() }
    }

    @Test fun theTimelineCanGraphSavedLossAndKeepsTheChoiceAfterOpeningAnEvent() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val legacy = demo().copy(health = SessionHealth(listOf(
            HealthPoint(1_000, 40.0, 0.0, 10.0, 60.0, null),
            HealthPoint(3_000, 48.0, 2.0, 15.0, 56.0, 55.0),
            HealthPoint(5_000, 42.0, 4.0, null, 58.0, 57.0)
        ), listOf(HealthEvent(3_000, HealthEventKind.NETWORK))))
        fun latest() = ShadowDialog.getLatestDialog() as ConsoleDialog
        fun clickRow(dialog: ConsoleDialog, prefix: String) = all(dialog.body).filterIsInstance<TextView>()
            .single { it.isClickable && it.text.startsWith(prefix) }.performClick()
        try {
            val dialog = SessionHealthPanel(controller.get(), {}, {}).details(legacy) {}
            assertTrue(clickRow(dialog, "Estatística do gráfico"))
            val selection = latest()
            assertFalse(all(selection.body).filterIsInstance<TextView>().any { it.text.contains("Jitter") })
            assertTrue(clickRow(selection, "Perda de pacotes"))
            assertTrue(all(latest().body).filterIsInstance<TextView>().any {
                it.text.contains("Mín. 0.00% · Média 2.00% · Máx. 4.00%")
            })
            assertTrue(clickRow(latest(), "0:00:03 ·"))
            label(latest().panel, "VOLTAR").performClick()
            assertTrue(all(latest().body).filterIsInstance<TextView>().any {
                it.text.startsWith("Estatística do gráfico") && it.text.contains("Perda de pacotes")
            })
            latest().dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }
    private fun <T : Any> awaitValue(read: () -> T?): T {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            read()?.let { return it }
            Thread.sleep(5)
        }
        error("Timed out waiting for export")
    }

    @Test @Config(sdk=[28, 34, 35])
    fun largeSessionExportSurvivesRecreationWithSmallSavedState() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val request = ImageRequest(ImageProfile.HDR,100,100,FsrMode.FSR1,FsrOutput.AUTO,ImageComparison.PROCESSED)
        val filter = ImageFilterSample(false, ImageProfile.HDR, 100, FsrMode.FSR1, 100, 1,
            1920,1080,false,autoStrength=50,nativeSharpness=0,
            labStage=LabStageSample(1920,1080,1f,35,false),requested=request,
            fsrStage=org.webrtc.FsrUpscaler.Stage.RCAS,sourceWidth=1920,sourceHeight=1080)
        val performance = ImagePerformance().apply {
            begin(0)
            repeat(ImageMinute.LIMIT) { i ->
                val ms = i * 60000L + 100
                val ns = ms * 1_000_000
                submitted(ns, ns - 4500000, ns - 2000000, i * 1024L, org.webrtc.ImageGpuTimer.State.ACTIVE)
                for (stage in org.webrtc.ImageGpuTimer.Stage.entries) result(ns, stage, 1500000L + i * 11000)
                sample(ms, StreamMetrics(receivedFrames=60, decodedFrames=59, droppedFrames=1,
                    processCpuMsPerSecond=170.0, decodeMs=7.75), 2)
                resources(ms, ImageResources(150000L + i, 80000L + i, 9000, 550, false, 0.75f))
            }
        }
        val report = demo().copy(sessionVersion = "test", health = SessionHealth(List(SessionHealth.MAX_POINTS) { i ->
            val n = i.toLong()
            HealthPoint(n * 8000, 42.5, 0.0, 12.5, 59.8, 89.0, 2.1, 4.1, 6.2, 0.2, 60.0, 59.8,
                generation = GenerationSample(90.0, 90, FrameGenerationPhase.ACTIVE, n*240, n*480, n,
                    workP95Ms = 9.25, sourceFps = 60, thermalStatus = 1, late = n, unavailable = 0,
                    lateDuringPrepare = 0, gpuQueued = n*240, gpuDrawn = n*240, gpuDiscarded = 0,
                    syncFailures = 0, originalSubmitP95Ms = 7.25, workloadRecoveries = 0, originals = n*480,
                    duplicates = 0, idleSkips = 0, overloadSkips = 0, thermalSearch = false, fastSearch = true,
                    inputFrames = n*480, queueP95Ms = 1.5, backlogSkips = 0, backlogDiscards = 0),
                imageFilter = filter,
                cpuMsPerSecond = 208.0, inputSchedulerMaxMs = 2.25, thermalStatus = 1, h264Qp = 22.0, segment = 1)
        }, profileChanges = List(SessionHealth.MAX_PROFILE_CHANGES) { i ->
            val selection = request.copy(intensity=i)
            ImageProfileChange(i*1500L,selection,filter.copy(intensity=i,requested=selection))
        }, imageMinutes = performance.finish()))
        val activity = c.get()
        val store = SessionReportStore(activity)
        store.save(report)
        assertEquals(report.health,store.read()?.health)
        val version = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty()
        val expected = report.shareableJson(version).toString(2).toByteArray()
        MainActivity::class.java.getDeclaredMethod("exportSessionHealth", SessionReport::class.java)
            .apply { isAccessible = true }.invoke(activity, report)
        val picker = awaitValue { shadowOf(activity).nextStartedActivityForResult }
        val state = Bundle()
        c.pause().saveInstanceState(state).stop().destroy()
        val parcel = Parcel.obtain()
        val size = try { parcel.writeBundle(state); parcel.dataSize() } finally { parcel.recycle() }
        assertTrue("Export must exercise a long timeline", expected.size > 400 * 1024)
        assertTrue("Saved state bytes=$size", size < 64 * 1024)
        val restored = Robolectric.buildActivity(MainActivity::class.java).setup(state)
        try {
            val output = ByteArrayOutputStream()
            val uri = Uri.parse("content://diagnostic-test/large.json")
            shadowOf(restored.get().contentResolver).registerOutputStream(uri, output)
            MainActivity::class.java.getDeclaredMethod("onActivityResult", Integer.TYPE, Integer.TYPE, Intent::class.java)
                .apply { isAccessible = true }.invoke(restored.get(), picker.requestCode, Activity.RESULT_OK, Intent().setData(uri))
            val dir = File(activity.noBackupFilesDir, "diagnostic-exports")
            awaitValue { dir.listFiles()?.takeIf { it.isEmpty() } }
            assertArrayEquals(expected, output.toByteArray())
        } finally {
            restored.pause().stop().destroy()
        }
    }

    @Test fun canceledAndMissingExportsNeverReportSuccessOrCopyData() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val dir = File(activity.noBackupFilesDir, "diagnostic-exports")
        val export = MainActivity::class.java.getDeclaredMethod("exportDiagnostic", String::class.java)
            .apply { isAccessible = true }
        val output = ByteArrayOutputStream()
        val uri = Uri.parse("content://diagnostic-test/missing.json")
        shadowOf(activity.contentResolver).registerOutputStream(uri, output)
        try {
            export.invoke(activity, """{"schema":1}""")
            val first = awaitValue { shadowOf(activity).nextStartedActivityForResult }
            assertEquals(1, dir.listFiles()!!.size)
            shadowOf(activity).receiveResult(first.intent, Activity.RESULT_CANCELED, Intent())
            awaitValue { dir.listFiles()?.takeIf { it.isEmpty() } }
            awaitValue { ReflectionHelpers.getField<kotlinx.coroutines.Job>(activity, "diagnosticExportJob").takeIf { it.isCompleted } }
            export.invoke(activity, """{"schema":2}""")
            val second = awaitValue { shadowOf(activity).nextStartedActivityForResult }
            assertTrue(dir.listFiles()!!.single().delete())
            shadowOf(activity).receiveResult(second.intent, Activity.RESULT_OK, Intent().setData(uri))
            val error = awaitValue { (ShadowDialog.getLatestDialog() as? ConsoleDialog)?.takeIf { it.isShowing } }
            label(error.panel, "Não foi possível salvar o diagnóstico neste aparelho.")
            assertEquals(0, output.size())
            assertFalse(activity.getSystemService(ClipboardManager::class.java)!!.hasPrimaryClip())
            assertFalse(all(error.panel).filterIsInstance<TextView>().any { it.text.toString() == "COPIAR" })
            error.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun failedProviderCanRetryLargeExportWithoutSendingItToClipboard() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val payload = """{"text":"${"vídeo".repeat(40000)}"}"""
        val uri = Uri.parse("content://diagnostic-test/retry.json")
        val output = ByteArrayOutputStream()
        try {
            MainActivity::class.java.getDeclaredMethod("exportDiagnostic", String::class.java)
                .apply { isAccessible = true }.invoke(activity, payload)
            val first = awaitValue { shadowOf(activity).nextStartedActivityForResult }
            shadowOf(activity.contentResolver).registerOutputStream(uri, object : java.io.OutputStream() {
                override fun write(b: Int) { throw java.io.IOException("write failed") }
            })
            shadowOf(activity).receiveResult(first.intent, Activity.RESULT_OK, Intent().setData(uri))
            val error = awaitValue { (ShadowDialog.getLatestDialog() as? ConsoleDialog)?.takeIf { it.isShowing } }
            assertFalse(all(error.panel).filterIsInstance<TextView>().any { it.text.toString() == "COPIAR" })
            label(error.panel, "TENTAR NOVAMENTE").performClick()
            val second = awaitValue { shadowOf(activity).nextStartedActivityForResult }
            shadowOf(activity.contentResolver).registerOutputStream(uri, output)
            shadowOf(activity).receiveResult(second.intent, Activity.RESULT_OK, Intent().setData(uri))
            val dir = File(activity.noBackupFilesDir, "diagnostic-exports")
            awaitValue { dir.listFiles()?.takeIf { it.isEmpty() } }
            assertEquals(payload, output.toString("UTF-8"))
            assertFalse(activity.getSystemService(ClipboardManager::class.java)!!.hasPrimaryClip())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun exportRequestsAFileAndWritesOnlyTheStructuredStartupDiagnostic() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = c.get()
        try {
            val recorder = PlaybackTimeline(8, PlaybackOrigin.SHORTCUT) { 42 }
            recorder.mark(0, PlaybackStage.PLAY_REQUEST)
            StartupDiagnosticsStore(activity).save("private title", "private detail", recorder.snapshot())
            MainActivity::class.java.getDeclaredMethod("showLatestReport", Function0::class.java).apply {
                isAccessible = true
            }.invoke(activity, null)
            val dialog = ShadowDialog.getLatestDialog() as ConsoleDialog
            label(dialog.panel, "EXPORTAR DIAGNÓSTICO").performClick()
            val picker = awaitValue { shadowOf(activity).nextStartedActivityForResult }
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.action)
            assertEquals("application/json", picker.intent.type)
            val output = ByteArrayOutputStream()
            val uri = Uri.parse("content://diagnostic-test/xcloud.json")
            shadowOf(activity.contentResolver).registerOutputStream(uri, output)
            shadowOf(activity).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(uri))
            val deadline = System.nanoTime() + 3_000_000_000L
            while (output.size() == 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            val text = output.toString(Charsets.UTF_8.name())
            assertFalse(text.contains("private"))
            assertEquals("SHORTCUT", JSONObject(text).getString("origin"))
            dialog.dismiss()
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test @Config(sdk=[29, 34])
    fun tvExportsToDownloadsEvenWithoutADocumentPicker() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val provider = Robolectric.buildContentProvider(DiagnosticDownloadProvider::class.java).create(MediaStore.AUTHORITY).get()
        val controller = Robolectric.buildActivity(NoDocumentPickerActivity::class.java).setup()
        val activity = controller.get()
        try {
            shadowOf(activity.contentResolver).registerOutputStream(diagnosticDownloadUri(), provider.bytes)
            ReflectionHelpers.setField(activity, "latestMetrics", StreamMetrics(width = 1920, height = 1080))
            ReflectionHelpers.setField(activity, "sessionSettings", PlaybackSettings(resolution = StreamResolution.HD_1080_HQ))
            MainActivity::class.java.getDeclaredMethod("showLiveDiagnostics", Function0::class.java).apply {
                isAccessible = true
            }.invoke(activity, {})
            val dialog = ShadowDialog.getLatestDialog() as ConsoleDialog
            label(dialog.panel, "EXPORTAR DIAGNÓSTICO").performClick()
            val deadline = System.nanoTime() + 3_000_000_000L
            while (!provider.published && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(provider.published)
            assertEquals(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), provider.collection)
            assertEquals("Download/xCLOUD", provider.entry.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
            assertTrue(provider.entry.getAsString(MediaStore.MediaColumns.DISPLAY_NAME).matches(Regex("xcloud-diagnostics-[0-9]+[.]json")))
            val content = provider.bytes.toString(Charsets.UTF_8.name())
            val diagnostic = JSONObject(content)
            assertEquals("live-video", diagnostic.getString("kind"))
            assertEquals("HD_1080_HQ", diagnostic.getString("requestedResolution"))
            assertEquals(1920, diagnostic.getInt("receivedWidth"))
            assertEquals(1080, diagnostic.getInt("receivedHeight"))
            assertTrue(diagnostic.getString("renderer").contains("Surface"))
            assertFalse(diagnostic.has("input"))
            assertNull(shadowOf(activity).nextStartedActivityForResult)
            dialog.dismiss()
        } finally {
            ShadowDialog.getLatestDialog()?.dismiss()
            controller.pause().stop().destroy()
            shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
        }
    }

    @Test @Config(sdk=[29, 34])
    fun failedDownloadPublicationRemovesItsPendingFile() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val provider = Robolectric.buildContentProvider(DiagnosticDownloadProvider::class.java).create(MediaStore.AUTHORITY).get()
        provider.rejectPublication = true
        shadowOf(app.contentResolver).registerOutputStream(diagnosticDownloadUri(), provider.bytes)
        assertThrows(java.io.IOException::class.java) {
            publishDiagnostic(app.contentResolver, """{"text":"vídeo"}""")
        }
        assertEquals("""{"text":"vídeo"}""", provider.bytes.toString(Charsets.UTF_8.name()))
        assertTrue(provider.removed)
        assertFalse(provider.published)
    }

    @android.annotation.SuppressLint("NewApi") // Called only by tests configured for API 29 and newer.
    private fun diagnosticDownloadUri(): Uri =
        MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY).buildUpon().appendPath("1").build()

    @Test fun devicesWithoutADocumentPickerCanExplicitlyCopyTheStructuredExport() {
        val controller = Robolectric.buildActivity(NoDocumentPickerActivity::class.java).setup()
        val activity = controller.get()
        try {
            val timeline = PlaybackTimeline(3, PlaybackOrigin.REMOTE_PLAY) { 42 }
            StartupDiagnosticsStore(activity).save("private title", "private details", timeline.snapshot())
            MainActivity::class.java.getDeclaredMethod("showStartupTiming", Function0::class.java).apply {
                isAccessible = true
            }.invoke(activity, {})
            val timing = ShadowDialog.getLatestDialog() as ConsoleDialog
            label(timing.panel, "EXPORTAR DIAGNÓSTICO").performClick()
            val clipboard = activity.getSystemService(ClipboardManager::class.java)!!
            assertFalse(clipboard.hasPrimaryClip())
            val fallback = awaitValue { (ShadowDialog.getLatestDialog() as? ConsoleDialog)?.takeIf { it !== timing } }
            label(fallback.panel, "COPIAR").performClick()
            val copied = clipboard.primaryClip!!.getItemAt(0).text.toString()
            assertEquals("REMOTE_PLAY", JSONObject(copied).getString("origin"))
            assertFalse(copied.contains("private"))
            assertTrue(timing.isShowing)
            timing.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun reportCanBeCopiedAndAutoDisplayDisabledWithoutChangingOtherSettings() {
        val c=Robolectric.buildActivity(Activity::class.java).setup(); val a=c.get()
        val r=demo().copy(inputDetails="Toque nativo: desativado para HUD; espaço de input: 1280×720")
        val store=PlaybackSettingsStore(a); val original=PlaybackSettings(resolution=StreamResolution.HD_720,saturation=125)
        store.save(original)
        var d=SessionReportPanel.show(a,r)
        assertTrue(all(d.body).filterIsInstance<TextView>().any { it.text.toString()==ReportMetric.BUFFER.label.uppercase() })
        assertTrue(all(d.body).filterIsInstance<TextView>().any { it.text.toString()==ReportMetric.BUFFER_TARGET.label.uppercase() })
        assertTrue(all(d.body).filterIsInstance<TextView>().any { it.text.contains("desativado para HUD") })
        label(d.panel,"COPIAR").performClick()
        assertEquals(r.text(),(a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString())
        d=SessionReportPanel.show(a,r) { store.save(store.read().copy(sessionReport=false)) }
        label(d.panel,"NÃO ABRIR AUTOMATICAMENTE").performClick()
        assertEquals(original.copy(sessionReport=false),PlaybackSettingsStore(a).read())
        assertEquals(0,StatisticsVisibility().mode)
        c.pause().stop().destroy()
    }
    @Test fun controllerSurfaceAndCodecDetailsSurviveTheOldLengthLimitAndStayBounded() {
        val c=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val store=SessionReportStore(c.get())
            val details="Evento Android e saída da TV: "+"dado ".repeat(300)+" | Codec recebido HEVC Main"
            val report=demo().copy(inputDetails=details)
            store.save(report)
            assertEquals(details,store.read()!!.inputDetails)
            val audio = "Áudio RTP: Opus | buffer WebRTC 100 ms | perdas 0"
            val updated = report.copy(inputDetails="x".repeat(6000),
                mediaDetails=audio + "\n" + "renderer details\n".repeat(900), videoDelivery=VideoDelivery(300, 280, 270))
            store.save(updated)
            val saved = checkNotNull(store.read())
            assertEquals(SessionReport.MAX_INPUT_DETAILS,saved.inputDetails!!.length)
            assertEquals(updated.videoDelivery, saved.videoDelivery)
            assertTrue(checkNotNull(saved.mediaDetails).length <= SessionReport.MAX_MEDIA_DETAILS)
            assertTrue(saved.text().contains(audio))
            assertFalse(saved.shareableJson("test").toString().contains(audio))
        } finally { c.pause().stop().destroy() }
    }
    @Test fun failureReasonSurvivesRecreationAndIsVisibleAndCopyableWithoutRequiringAPhonePaste() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val activity=c.get()
        try {
            val reason=SessionFailure(FailureStage.KEEPALIVE,FailureKind.HTTP,503,"ServiceUnavailable","CloudHttpException")
            val report=demo().copy(end=SessionEnd.FAILURE,failure=reason)
            val store=SessionReportStore(activity);store.save(report)
            assertEquals(report,SessionReportStore(activity).read())
            val dialog=SessionReportPanel.show(activity,report)
            val reasonView=all(dialog.body).filterIsInstance<TextView>().single { it.text.contains("MOTIVO DO ENCERRAMENTO") }
            assertTrue(reasonView.text.contains("KEEPALIVE/HTTP_503"));assertTrue(reasonView.isFocusable)
            label(dialog.panel,"COPIAR").performClick()
            assertTrue((activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .primaryClip!!.getItemAt(0).text.toString().contains("KEEPALIVE/HTTP_503"))
            val decor=dialog.window!!.decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(1050,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(648,View.MeasureSpec.EXACTLY))
            decor.layout(0,0,1050,648)
            val bitmap=Bitmap.createBitmap(decor.width,decor.height,Bitmap.Config.ARGB_8888);decor.draw(Canvas(bitmap))
            val output=File("build/reports/dashboard/session-failure-reason.png");output.parentFile?.mkdirs()
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle()
            dialog.dismiss()
            val legacy=demo().copy(end=SessionEnd.FAILURE)
            store.save(legacy);assertNull(store.read()!!.failure)
            val old=SessionReportPanel.show(activity,store.read()!!)
            assertTrue(all(old.body).filterIsInstance<TextView>().any { it.text.contains("Não registrado nesta versão") })
            old.dismiss()
        } finally { c.pause().stop().destroy() }
    }
    @Test fun settingsOfferExplicitAutomaticReportChoiceAndLastReportAction() {
        val c=Robolectric.buildActivity(Activity::class.java).setup(); val a=c.get(); val store=PlaybackSettingsStore(a)
        store.save(PlaybackSettings()); var opened=0
        val panel=PlaybackSettingsPanel(a,store,{},{},{},{},lastReport={opened++})
        var d=panel.showDiagnostics()
        label(d.body,"Diagnóstico pós-partida: Ativado").performClick()
        d=ShadowDialog.getLatestDialog() as ConsoleDialog
        assertTrue(store.read().sessionReport)
        all(d.body).filterIsInstance<TextView>().single { it.text.contains("○  Desativado") }.performClick()
        assertFalse(store.read().sessionReport)
        d=ShadowDialog.getLatestDialog() as ConsoleDialog
        label(d.body,"Último diagnóstico").performClick(); assertEquals(1,opened)
        c.pause().stop().destroy()
    }
    @Test fun oldWebModeMigratesToNativeTouchAndNoBrowserActivityRemains() {
        val c=Robolectric.buildActivity(Activity::class.java).setup(); val a=c.get()
        a.getSharedPreferences("stream_preferences",0).edit().clear().putString("touch_mode","WEB_NATIVE").commit()
        assertEquals(TouchMode.NATIVE,PlaybackSettingsStore(a).read().touchMode)
        assertEquals(TouchMode.NATIVE,PlaybackSettingsStore(a).read().touchMode)
        val activities=a.packageManager.getPackageInfo(a.packageName,android.content.pm.PackageManager.GET_ACTIVITIES).activities
        assertFalse(activities.any { it.name.contains("OfficialCloud") })
        c.pause().stop().destroy()
    }
    @Test fun reportFitsLandscapeAndEveryMetricAndFindingIsReachableByFocus() {
        val c=Robolectric.buildActivity(Activity::class.java).setup(); val a=c.get()
        val d=SessionReportPanel.show(a,demo()) {}
        shadowOf(Looper.getMainLooper()).idle()
        val decor=d.window!!.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(1050,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(648,View.MeasureSpec.EXACTLY))
        decor.layout(0,0,1050,648)
        assertTrue(d.panel.measuredHeight<=648)
        assertTrue(label(d.panel,"CONCLUIR").hasFocus())
        val cards=all(d.body).filterIsInstance<android.widget.LinearLayout>().filter { it.isFocusable }
        assertEquals(9,cards.size)
        cards.forEach { assertTrue(it.requestFocus()); assertFalse(it.defaultFocusHighlightEnabled) }
        val scroll=all(d.panel).filterIsInstance<ScrollView>().single()
        val last=all(d.body).filterIsInstance<TextView>().last { it.isFocusable }
        assertTrue(last.requestFocus()); shadowOf(Looper.getMainLooper()).idle()
        scroll.fullScroll(View.FOCUS_UP); label(d.panel,"CONCLUIR").requestFocus()
        val bitmap=Bitmap.createBitmap(decor.width,decor.height,Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        val output=File("build/reports/dashboard/session-report.png"); output.parentFile?.mkdirs()
        output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
        label(d.panel,"CONCLUIR").performClick(); assertFalse(d.isShowing)
        c.pause().stop().destroy()
    }
}
