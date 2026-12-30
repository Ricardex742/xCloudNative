package com.xcloud.tclnative.ui

import com.xcloud.tclnative.i18n.FeatureStatus
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.net.requiresSystemDns
import com.xcloud.tclnative.capture.GameRecording
import com.xcloud.tclnative.capture.captureFile
import com.xcloud.tclnative.capture.captureMime
import com.xcloud.tclnative.capture.copyCapture
import com.xcloud.tclnative.capture.publishCapture

import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.webrtc.*
import android.app.Activity
import android.app.Dialog
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.util.Rational
import android.net.Network
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.InputDevice
import android.hardware.input.InputManager
import android.content.pm.PackageManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.doOnPreDraw
import kotlin.coroutines.resume
import com.xcloud.tclnative.diagnostics.*
import com.xcloud.tclnative.ui.dashboard.SessionReportPanel
import com.xcloud.tclnative.ui.dashboard.SessionTransitionView
import com.xcloud.tclnative.ui.dashboard.PlaybackSettingsPanel
import com.xcloud.tclnative.ui.dashboard.SettingsPage
import com.xcloud.tclnative.catalog.CatalogCard
import com.xcloud.tclnative.catalog.OfficialGalleryCards
import com.xcloud.tclnative.catalog.CatalogCache
import com.xcloud.tclnative.catalog.CatalogHome
import com.xcloud.tclnative.catalog.withMetadataFallback
import java.io.File
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.signaling.SessionTimeLimit
import com.xcloud.tclnative.touch.OfficialTouchLoad
import com.xcloud.tclnative.touch.OfficialTouchSession
import com.xcloud.tclnative.touch.MinecraftDungeonsTouchLayout
import com.xcloud.tclnative.net.NetworkAnalysis
import com.xcloud.tclnative.net.NetworkAnalysisStage
import com.xcloud.tclnative.net.FixedNetworkUnavailableException
import com.xcloud.tclnative.net.PlaybackNetwork
import com.xcloud.tclnative.net.RemoteRouteObservation
import com.xcloud.tclnative.net.summarizeLiveNetwork
import com.xcloud.tclnative.ui.dashboard.GameLoadingView
import com.xcloud.tclnative.ui.dashboard.GameMediaPanel
import com.xcloud.tclnative.ui.dashboard.AppControllerWindows
import com.xcloud.tclnative.ui.dashboard.GameMenuPanel
import com.xcloud.tclnative.ui.dashboard.guardDirectMenu
import com.xcloud.tclnative.ui.dashboard.GameShortcutBar
import com.xcloud.tclnative.ui.dashboard.GameShortcutEditor
import com.xcloud.tclnative.ui.dashboard.GameNetworkPanel
import com.xcloud.tclnative.ui.dashboard.GameHudLibraryPanel
import com.xcloud.tclnative.touch.MAX_DOCUMENT_BYTES
import com.xcloud.tclnative.ui.dashboard.NetworkAnalysisPanel
import com.xcloud.tclnative.ui.dashboard.RegionComparisonPanel
import com.xcloud.tclnative.ui.dashboard.SessionDataPanel
import com.xcloud.tclnative.ui.dashboard.SessionHealthPanel
import com.xcloud.tclnative.ui.dashboard.StartupTimingPanel
import com.xcloud.tclnative.ui.dashboard.StartupFailurePanel
import com.xcloud.tclnative.ui.dashboard.TransmissionRecoveryPanel
import com.xcloud.tclnative.ui.dashboard.NetworkIndicator
import com.xcloud.tclnative.ui.dashboard.StatisticsOverlay
import com.xcloud.tclnative.ui.dashboard.SessionOptionsPanel
import com.xcloud.tclnative.ui.dashboard.ConsoleLoginView
import com.xcloud.tclnative.ui.dashboard.ConsoleDialog
import com.xcloud.tclnative.ui.dashboard.ConsoleDialogs
import com.xcloud.tclnative.ui.dashboard.ConsolePanelPurpose
import com.xcloud.tclnative.ui.dashboard.ConsoleAction
import com.xcloud.tclnative.ui.dashboard.ConsoleGlyph
import com.xcloud.tclnative.ui.dashboard.DashboardTheme
import com.xcloud.tclnative.ui.dashboard.GameMenuShortcut
import com.xcloud.tclnative.ui.dashboard.NanoCloudConnectPanel
import com.xcloud.tclnative.catalog.CatalogService
import com.xcloud.tclnative.catalog.GalleryProduct
import com.xcloud.tclnative.catalog.GameLibrary
import com.xcloud.tclnative.catalog.CloudPlaytimeService
import com.xcloud.tclnative.catalog.CloudPlaytime
import com.xcloud.tclnative.catalog.CloudPlaytimeStatus
import com.xcloud.tclnative.catalog.OwnershipFilter
import com.xcloud.tclnative.home.GameShortcutInstaller
import com.xcloud.tclnative.home.HomeChannel
import com.xcloud.tclnative.home.HomePublicationJobs
import com.xcloud.tclnative.home.PendingGameLaunch
import com.xcloud.tclnative.home.HomeShortcuts
import com.xcloud.tclnative.ui.dashboard.PosterLoader
import android.graphics.drawable.BitmapDrawable
import android.widget.ImageView
import com.xcloud.tclnative.ui.dashboard.LiveResolutionPanel
import com.xcloud.tclnative.ui.dashboard.GameDashboardView
import com.xcloud.tclnative.auth.XCloudSession
import com.xcloud.tclnative.auth.XalAuthenticator
import com.xcloud.tclnative.renderer.AiPqSurfaceRenderer
import com.xcloud.tclnative.signaling.XCloudSignalingClient
import com.xcloud.tclnative.signaling.RemoteConsole
import com.xcloud.tclnative.ui.dashboard.RemotePlayPanel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.*
import kotlinx.coroutines.launch
import org.json.JSONObject

open class MainActivity : Activity() {
    protected open fun createAuthenticator() = XalAuthenticator(this)
    protected open fun createCatalogService(cache: CatalogCache? = null, beforeRequest: suspend () -> Unit = {}) =
        CatalogService(cache=cache,beforeRequest=beforeRequest)

    private lateinit var rootLayout: PlaybackRoot
    private val playbackDisplay by lazy { com.xcloud.tclnative.renderer.PlaybackDisplayPreference(window) }
    private val joystickDispatch by lazy { com.xcloud.tclnative.webrtc.JoystickDispatchPreference(window.decorView) }
    private var immediateJoystickForSession=false
    private lateinit var surfaceRenderer: AiPqSurfaceRenderer
    private lateinit var hudTextView: TextView
    private lateinit var statsView: StatisticsOverlay
    private lateinit var networkIndicator: NetworkIndicator
    private val shortcutSettings by lazy { GameShortcutSettings(this) }
    private var shortcutEditor: GameShortcutEditor? = null
    private var networkPanel: GameNetworkPanel? = null
    private var networkAnalysisDialog: com.xcloud.tclnative.ui.dashboard.ConsoleDialog? = null
    private val networkAnalysis by lazy { NetworkAnalysis() }
    private val sessionDataStore by lazy { SessionDataStore(this) }
    private val streamWifi by lazy { com.xcloud.tclnative.net.StreamingWifi.android(this) }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    @Volatile private var dataSettings = SessionDataSettings()
    private val playbackNetwork by lazy { PlaybackNetwork({ dataSettings.wifiOnly }, ::currentFixedNetwork) }
    private var dataNoticeShown = false
    private var holdingForFixedNetwork = false
    private var fixedNetworkReturnShown = false
    private var restrictCurrentTransport: (() -> Unit)? = null
    private var miniPlayerSession = false
    private var observingDataNetwork = false
    private val dataNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            mainScope.launch { updateDataNetwork() }
        }
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            // Use the default network callback only for the optional radio lock.
            // Fixed-network enforcement still verifies the live route independently.
            val wifi = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            mainScope.launch { updateDataNetwork(wifi) }
        }
        override fun onLost(network: Network) {
            mainScope.launch { updateDataNetwork() }
        }
    }
    private val networkQuality = NetworkQualityMonitor()
    private var networkWarningsEnabled = false
    private val statistics = StatisticsVisibility()
    private val statisticsStore by lazy { StatisticsSettingsStore(this) }
    private var statisticsSettings=StatisticsSettings()
    private var latestMetrics: StreamMetrics?=null
    private var liveResolutionAttempt: LiveResolutionAttempt? = null
    private var latestInput=InputMetrics()
    private var activityResumed = false
    private var transmissionReady = false
        set(value) {
            field = value
            syncStreamWifi()
            syncGameplayNotificationCondition()
        }
    private var sessionSaved = false
        set(value) {
            field = value
            syncStreamWifi()
            updatePlaybackScreenAwake()
            syncGameplayNotificationCondition()
        }
    private var pendingResumeResolution: com.xcloud.tclnative.webrtc.StreamResolution? = null
    private var transmissionRecovery: TransmissionRecoveryState?=null
    private var transmissionReloadJob: Job?=null
    private var recoverImage: (() -> Unit)?=null
    private var reloadTransmission: ((Int?) -> Unit)?=null
    private lateinit var settingsStore: PlaybackSettingsStore
    private var playbackSettings = PlaybackSettings()
    private lateinit var controlPanel: LinearLayout
    private lateinit var authenticator: XalAuthenticator
    private val webrtcClient get() = playback.peer
    private val mainScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val playback = PlaybackCoordinator(mainScope,
        clearRenderer = { surfaceRenderer.clearSession() },
        detachTrack = { surfaceRenderer.detachTransportTrack() },
        closePeer = XCloudWebRtcClient::close,
        stopAllocation = XCloudSignalingClient::stop,
        clockMs = android.os.SystemClock::elapsedRealtime,
        onCleanupFailure = { android.util.Log.w("xCloudMedia", "SESSION_RELEASE/${it.javaClass.simpleName}") })
    private val micCheck by lazy { MicrophoneCheck(this, mainScope) }
    private var holdToTalk = false
    private var talking = false
    private lateinit var talkButton: android.widget.Button
    private var microphoneJob: Job?=null
    private var pendingMicrophoneGeneration: Int?=null
    private var sessionSettings: PlaybackSettings?=null
    private var sessionOptionsSnapshot: SessionOptions? = null
    private var sessionDesktopMode=DesktopInputMode.OFF
    private var desktopCaptured=false
    private var desktopFocusState: Pair<Boolean,Boolean>?=null
    private var lastMousePosition: Pair<Float,Float>?=null
    private val desktopGamepad=DesktopGamepad()
    private val auxiliaryHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private val releaseMouseMotion=Runnable { desktopGamepad.releaseMotion();if(gameplayInputEnabled()) publishGamepad(0) }
    private val controllerProfiles by lazy { ControllerProfileStore(this) }
    private val gyro by lazy { GyroController(this,{ window.decorView.display?.rotation ?: android.view.Surface.ROTATION_0 }) {
        if(gameplayInputEnabled()) publishGamepad(0)
    } }
    private val playbackGeneration get() = playback.generation
    private val controllers=ControllerRouter()
    private var xboxButtonJob: Job? = null
    private val controllerPath=ControllerPathTrace()
    private var nanoCloudConnectTest: NanoCloudConnectTest? = null
    private val usbNavigation by lazy { com.xcloud.tclnative.ui.dashboard.UsbMenuNavigation(this) }
    private var usbBlockedButtons=0
    private var usbShortcutHeld=0
    private val usbDirect: UsbDirectController by lazy { UsbDirectController(this,
        connected={ source,androidId ->
            val aliases=usbDirect.androidAliases()
            val retired=(aliases+listOfNotNull(androidId)).mapNotNull { controllers.existingSlot(ControllerSource.Android(it)) }.toSet()
            controllers.attachUsb(source,androidId,aliases)?.let { slot ->
                retired.filter { it!=slot }.forEach { webrtcClient?.removeGamepad(it) }
                if(slot==0) refreshControllerGyro()
                if(gameplayInputEnabled()) publishGamepad(slot)
            }
        },input=::handleUsbInput,disconnected=::removeUsbController).also {
            com.xcloud.tclnative.ui.dashboard.AppControllerWindows.usb(this,it)
        }
    }
    private val usbRumble by lazy { com.xcloud.tclnative.webrtc.UsbControllerRumble(this) }
    private val motors by lazy { com.xcloud.tclnative.ui.dashboard.TriggerMotors(this) }
    private val rumble by lazy { ControllerRumble(controllers::deviceFor,usbRumble) {
        if(InputDeviceProfile.read(this, devicePlatform).touchDevice && currentTouchMode!=TouchMode.OFF)
            getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator else null
    }.apply {
        motorOrder = { pad -> motors.read(pad) }
        systemMotor = {
            if (devicePlatform.television) null else getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
        }
        directRumble={ command ->
            val source=controllers.sourceFor(command.player) as? ControllerSource.Usb
            if(source==null) false else { usbDirect.play(command,source);true }
        }
        stopDirect=usbDirect::stopRumble
        directDiagnostics={ if(usbDirect.source!=null) usbDirect.snapshot().status.label else null }
    } }
    private lateinit var touchView: GameTouchView
    private var officialTouch: OfficialTouchSession? = null
    private var loadOfficialTouch: (() -> Unit)? = null
    private lateinit var sessionTimeView: TextView
    private lateinit var sessionStartNotice: SessionStartNotice
    private var activeSessionTime: SessionTimeLimit? = null
    private var accountSwitchJob: Job? = null
    private val dismissSessionTimeNotice = Runnable { sessionTimeView.visibility = View.GONE }
    private lateinit var guideTouchControls: GuideTouchControls
    private var currentTouchMode=TouchMode.OFF
    private val hudStore by lazy { com.xcloud.tclnative.touch.GameHudStore(this) }
    private val portraitHudStore by lazy { hudStore.portraitVersion() }
    private val activeHudStore get() = if (portraitLayout != null) portraitHudStore else hudStore
    private var portraitLayout: PortraitPlaybackLayout? = null
    private var gamePresentationActive = false
    private var portraitPip = false
    private var gameRecording: GameRecording? = null
    private var recordingAudioClient: XCloudWebRtcClient? = null
    private var recordingClosed: CompletableDeferred<Unit>? = null
    private var screenshotJob: Job? = null
    private lateinit var recordingIndicator: android.widget.Chronometer
    private val captureDocuments = ArrayDeque<File>()
    private var captureDocumentInFlight: File? = null
    private var chosenController: String? = null
    private var screenOnly = false
    private var remoteTouchMode = TouchMode.OFF
    private var gameControllerPrefix: String? = null
    private var preferredControllerId: Int?=null
    private val devicePlatform by lazy { DevicePlatform.read(this) }
    private val televisionInput get() = devicePlatform.television
    private val deviceListener=object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) { refreshControllerGyro(rebind = true) }
        override fun onInputDeviceChanged(deviceId: Int) {
            joystickLayout = null
            val device = InputDevice.getDevice(deviceId)
            if (device == null || device.isVirtual || !AndroidGamepadPolicy.supportsGamepad(device.sources)) {
                onInputDeviceRemoved(deviceId)
            } else refreshControllerGyro(rebind = true)
        }
        override fun onInputDeviceRemoved(deviceId: Int) {
            joystickLayout = null
            if(preferredControllerId==deviceId) preferredControllerId=null
            AppControllerWindows.triggers(this@MainActivity).forget(deviceId)
            removeController(deviceId)
            refreshControllerGyro(rebind = true)
        }
    }
    private var qrPollingJob: Job? = null
    private lateinit var queuePanel: GameLoadingView
    private var pendingLoadingGame: GameTitle? = null
    private var queueTicker: Job? = null
    private val controllerShortcuts = Array(4) { ControllerShortcut() }
    private val shortcutFlushJobs = arrayOfNulls<Job>(controllerShortcuts.size)
    private val recoveryMenuShortcut = ControllerShortcut()
    private var recoveryMenuDeviceId: Int? = null
    private var videoRecoveryDialog: Dialog? = null
    private var sessionCompatibility: (() -> Unit)? = null
    private var nativeTouchDialog: Dialog? = null
    private var dashboard: GameDashboardView? = null
    private var galleryLaunchJob: Job? = null
    private var recentHistoryJob: Job? = null
    private var ownershipJob: Job? = null
    private var playtimeJob: Job? = null
    private var friendsPanel: com.xcloud.tclnative.ui.dashboard.FriendsPanel?=null
    private var playtimeCheckedAt: Long?=null
    private var gameLibrary: GameLibrary? = null
    private var loginView: ConsoleLoginView? = null
    private var accountJob: Job? = null
    private var accountConnectionGeneration = 0
    private var currentSignaling: XCloudSignalingClient? = null
    private val playbackSignaling get() = playback.allocation
    private var remotePlayPanel: RemotePlayPanel? = null
    private var remotePlayReturn: (() -> Unit)? = null
    private var currentSession: XCloudSession? = null
    private lateinit var transitionPanel: SessionTransitionView
    private var startupArtJob: Job? = null
    private var catalogReturnJob: Job? = null
    private var pendingAutomaticReport: SessionReport? = null
    private var loadingArtJob: Job? = null
    private val catalogCache by lazy { CatalogCache(File(cacheDir,"catalog-art-v2.json")) }
    private var currentGames = emptyList<GameTitle>()
    private val catalogWork = com.xcloud.tclnative.catalog.CatalogWorkGate(foreground = false)
    private val dashboardCatalog = com.xcloud.tclnative.catalog.DashboardCatalogWork(mainScope, gate = catalogWork)
    private val streamHistory = com.xcloud.tclnative.webrtc.StreamDiagnosticHistory()
    private var reportTracker: SessionReportTracker?=null
    private val reportStore by lazy { SessionReportStore(applicationContext) }
    private val startupReportStore by lazy { StartupDiagnosticsStore(applicationContext) }
    private var lastSessionReport: SessionReport?=null
    private var reportReadJob: Job? = null
    private var pendingDiagnosticExport: PendingDiagnostic? = null
    private var diagnosticExportJob: Job? = null
    private var backupPanel: com.xcloud.tclnative.ui.dashboard.BackupPanel? = null
    private var hudLibraryPanel: GameHudLibraryPanel? = null
    private var pendingHudExport: String? = null
    private var pendingHudImport: ((String) -> Unit)? = null
    private var startupFailureDialog: Dialog? = null
    private var nextCompatibilityTitle: Pair<Boolean, String>? = null
    private var postSessionDialog: Dialog?=null
    @Volatile private var activityVisible=false
        set(value) {
            field = value
            catalogWork.setForeground(value)
            updatePlaybackScreenAwake()
        }
    private var videoVisibilityEpoch = 0
    private var activeGame: GameTitle? = null
        set(value) {
            field = value
            updatePlaybackScreenAwake()
        }
    private var pendingLaunch = PendingGameLaunch()
    private val homeShortcuts by lazy { HomeShortcuts(this) }
    private val recentHome by lazy { HomeShortcuts(this, HomeChannel.RECENT) }
    private val shortcutPosters by lazy { PosterLoader(this,mainScope) }
    private val homeJobs by lazy { HomePublicationJobs(mainScope) }
    private val recentHomeJobs by lazy { HomePublicationJobs(mainScope) }
    private var shortcutInstallJob: Job? = null
    private var pendingShortcutApk: File? = null
    private data class HomeChannelRequest(val id: Long, val channel: HomeChannel)
    private var pendingHomeChannel: HomeChannelRequest? = null
    private var lastShortcutRequest: String? = null
    private companion object {
        const val REQUEST_HOME_CHANNEL=4101
        const val REQUEST_SHORTCUT_INSTALL_PERMISSION=4102
        const val REQUEST_DIAGNOSTIC_EXPORT=4103
        const val REQUEST_HUD_EXPORT=4104
        const val REQUEST_HUD_IMPORT=4105
        const val REQUEST_CAPTURE_EXPORT=4106
    }
    private lateinit var remoteImageSettings: RemoteImageSettings
    private var sessionImages: ScopedImageSettings? = null
    private fun sessionImage(base: PlaybackSettings) = sessionImages?.applyTo(base) ?: base
    private var previewComparison: ImageComparison? = null
    private var liveResolutionDialog: ConsoleDialog? = null
    private var gameMenuDialog: Dialog? = null
    private var displayCutout=android.graphics.Rect()
    private var shortcutSwitchDialog: Dialog? = null

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val pressure = level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (pressure && ::surfaceRenderer.isInitialized) {
            surfaceRenderer.onVideoMemoryPressure()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.xcloud.tclnative.i18n.UiText.install(this)
        com.xcloud.tclnative.ui.dashboard.DashboardTheme.install(this)
        super.onCreate(savedInstanceState)
        pendingDiagnosticExport = PendingDiagnostic.restore(savedInstanceState?.getString("diagnostic_export_id"))
        pendingHudExport = savedInstanceState?.getString("hud_export")
        fun restoredCapture(name: String?): File? = name?.takeIf { it.matches(Regex("xCLOUD-[0-9]+\\.(mp4|png)")) }
            ?.let { File(cacheDir, "game-capture/" + it).takeIf(File::isFile) }
        captureDocumentInFlight = restoredCapture(savedInstanceState?.getString("capture_document"))
        savedInstanceState?.getStringArrayList("capture_queue").orEmpty().mapNotNull(::restoredCapture).forEach(captureDocuments::addLast)
        AndroidControllerMonitor.clear()
        volumeControlStream=android.media.AudioManager.STREAM_MUSIC
        pendingLaunch = PendingGameLaunch(savedInstanceState?.getString("pending_game"))
        lastShortcutRequest=savedInstanceState?.getString("last_shortcut_request")
        val shortcutRequest=intent.getStringExtra("shortcut_request")
        if (savedInstanceState == null || (shortcutRequest!=null && shortcutRequest!=lastShortcutRequest)) pendingLaunch.receive(intent)
        lastShortcutRequest=shortcutRequest ?: lastShortcutRequest
        pendingHomeChannel = savedInstanceState?.getLong("pending_home_channel", -1)?.takeIf { it >= 0 }?.let { id ->
            val kind = HomeChannel.entries.firstOrNull { it.name == savedInstanceState.getString("pending_home_channel_kind") }
            HomeChannelRequest(id, kind ?: HomeChannel.FAVORITES)
        }
        savedInstanceState?.getString("pending_shortcut_apk")?.takeIf { GameShortcutInstaller.isShortcutApkName(it) }
            ?.let { pendingShortcutApk=File(cacheDir,"game-shortcuts/$it").takeIf(File::isFile) }

        ImmersiveWindow.apply(window,edgeToEdge=true)
        authenticator = createAuthenticator()
        settingsStore = PlaybackSettingsStore(this)
        remoteImageSettings = RemoteImageSettings(this, settingsStore)
        playbackSettings = settingsStore.read()
        configureVideoOutput(playbackSettings)

        rootLayout = PlaybackRoot(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        surfaceRenderer = AiPqSurfaceRenderer(this, devicePlatform).apply {
            onOutputModesChanged = ::validateVideoOutput
            onImageApplied = { reportTracker?.confirmImage(it) }
        }
        surfaceRenderer.minimalPostProcessingRequested = playbackSettings.videoMode.lowLatency && Build.VERSION.SDK_INT >= 30
        surfaceRenderer.nativeUpscaling = playbackSettings.nativeUpscaling
        surfaceRenderer.aspect = playbackSettings.aspect
        rootLayout.addView(
            surfaceRenderer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val androidVer = Build.VERSION.RELEASE
        val socModel = Build.HARDWARE
        hudTextView = com.xcloud.tclnative.i18n.LocalizedTextView(this).apply {
            text = UiText.text("xCLOUD [Android {0} | SoC: {1}] | Aguardando sessão",UiText.nested(androidVer),UiText.nested(socModel))
            setTextColor(Color.GREEN)
            textSize = 12f
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            setPadding(20, 8, 20, 8)
        }

        val hudParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = 12
        }
        rootLayout.addView(hudTextView, hudParams)

        controlPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(235, 16, 16, 20))
            setPadding(36, 24, 36, 24)
        }

        val panelParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ).apply {
            topMargin = 56
            bottomMargin = 16
            marginStart = 48
            marginEnd = 48
        }
        rootLayout.addView(controlPanel, panelParams)

        queuePanel = GameLoadingView(this) { cancelPlayback() }
        rootLayout.addView(queuePanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statsView = StatisticsOverlay(this)
        statsView.place(statisticsSettings, displayCutout)
        rootLayout.addView(statsView)
        networkWarningsEnabled = shortcutSettings.networkWarnings
        networkIndicator = NetworkIndicator(this) {
            if (gameplayInputEnabled()) { resetController(); showNetworkDetails {} }
        }
        ImmersiveWindow.observeCutout(rootLayout) { cutout ->
            if(displayCutout!=cutout) {
                displayCutout=cutout
                if (::touchView.isInitialized) updatePortraitLayout()
                (gameMenuDialog as? GameShortcutBar)?.setCutout(cutout)
                if (::guideTouchControls.isInitialized) guideTouchControls.setCutout(cutout)
                networkIndicator.setCutout(cutout, if (::guideTouchControls.isInitialized && guideTouchControls.active)
                    guideTouchControls.cornerControlSize else 0)
                networkPanel?.dialog?.setNetworkCutout(cutout)
                if (::sessionTimeView.isInitialized) {
                    val params = sessionTimeView.layoutParams as FrameLayout.LayoutParams
                    params.topMargin = (48 * resources.displayMetrics.density).toInt() + cutout.top
                    sessionTimeView.layoutParams = params
                }
                if (::sessionStartNotice.isInitialized) {
                    val params = sessionStartNotice.layoutParams as FrameLayout.LayoutParams
                    val inset = (16 * resources.displayMetrics.density).toInt()
                    params.leftMargin = inset + cutout.left
                    params.rightMargin = inset + cutout.right
                    params.bottomMargin = (18 * resources.displayMetrics.density).toInt() + cutout.bottom
                    sessionStartNotice.layoutParams = params
                }
                renderStatistics()
            }
        }
        refreshStatisticsSettings()
        touchView=GameTouchView(this,
            onGamepad={ state ->
                controllers.virtual(state)
                val officialWithNative = currentTouchMode==TouchMode.NATIVE && touchView.usingOfficialControls
                if ((currentTouchMode==TouchMode.VIRTUAL || officialWithNative) &&
                    transmissionRecovery?.phase==TransmissionRecoveryState.Phase.ACTIVE)
                    publishGamepad(0, temporary = officialWithNative, preserveButtonEdges = officialWithNative)
            },
            onPointers={ events -> if(!screenOnly && transmissionRecovery?.phase==TransmissionRecoveryState.Phase.ACTIVE) webrtcClient?.sendPointers(events) },
            coordinates={ x, y -> surfaceRenderer.touchCoordinates(x - surfaceRenderer.left, y - surfaceRenderer.top) },
            onMenu={ showTouchGameMenu() })
        surfaceRenderer.onDisplayDimensionsChanged = {
            // Browsing changes only the local viewport, never the remote game's touch layout.
            if (!sessionSaved) webrtcClient?.updateDisplayDimensions(it)
        }
        surfaceRenderer.onVideoAspectChanged = {
            touchView.releaseVideoContacts()
            if (portraitLayout != null) rootLayout.post(::updatePortraitLayout)
        }
        touchView.onHudSaved={ settings, complete ->
            val game=activeGame
            val store = activeHudStore
            if (game == null) complete(false)
            else persistHud({ store.save(game.titleId, settings, preferLocalHud = true) }) { complete(it != null) }
        }
        touchView.onReadOfficialHud = { layout ->
            activeGame?.let { activeHudStore.readOfficial(it.titleId, layout) }.orEmpty()
        }
        touchView.onOfficialHudSaved = { layout, positions, complete ->
            val game = activeGame
            val store = activeHudStore
            if (game == null) complete(false)
            else persistHud({ store.saveOfficial(game.titleId, layout, positions) }) { complete(it != null) }
        }
        touchView.onBindingRequested={ id,action ->
            com.xcloud.tclnative.ui.dashboard.HudActionDialogs.action(this,action) { chosen ->
                if(chosen!=null) touchView.setEditedAction(id,chosen)
            }
        }
        touchView.onGesturesRequested={ id,gestures ->
            com.xcloud.tclnative.ui.dashboard.HudActionDialogs.gestures(this,gestures) { touchView.setEditedGestures(id,it) }
        }
        rootLayout.addView(touchView,FrameLayout.LayoutParams(-1,-1))
        recordingIndicator = android.widget.Chronometer(this).apply {
            format = UiText.text("Gravando %s")
            textSize = 13f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(134, 31, 39))
            val padding = (resources.displayMetrics.density * 9).toInt()
            setPadding(padding, padding / 2, padding, padding / 2)
            visibility = View.GONE
        }
        rootLayout.addView(recordingIndicator, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        ImmersiveWindow.observeCutout(recordingIndicator) { cutout ->
            val params = recordingIndicator.layoutParams as FrameLayout.LayoutParams
            val margin = (4 * resources.displayMetrics.density).toInt()
            params.topMargin = cutout.top + margin
            val endInset = if (rootLayout.layoutDirection == View.LAYOUT_DIRECTION_RTL) cutout.left else cutout.right
            params.marginEnd = endInset + margin
            recordingIndicator.layoutParams = params
        }
        guideTouchControls = GuideTouchControls(this,
            onButtonsChanged = { if (gameplayInputEnabled()) publishGamepad(0, temporary = true) },
            onClose = { hideGuideTouchControls(); resumeAuxiliaryInput() })
        rootLayout.addView(guideTouchControls,FrameLayout.LayoutParams(-1,-1))
        guideTouchControls.setCutout(displayCutout)
        val density = resources.displayMetrics.density
        sessionTimeView = com.xcloud.tclnative.i18n.LocalizedTextView(this).apply {
            setPadding((10 * density).toInt(),(4 * density).toInt(),(10 * density).toInt(),(4 * density).toInt())
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(204, 12, 18, 20))
            textSize = 12f
            visibility = View.GONE
        }
        rootLayout.addView(sessionTimeView, FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = (48 * density).toInt() + displayCutout.top
        })
        sessionStartNotice = SessionStartNotice(this)
        rootLayout.addView(sessionStartNotice, FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = (18 * density).toInt() + displayCutout.bottom
            leftMargin = (16 * density).toInt() + displayCutout.left
            rightMargin = (16 * density).toInt() + displayCutout.right
        })
        rootLayout.addView(networkIndicator)
        transitionPanel=SessionTransitionView(this)
        rootLayout.addView(transitionPanel,FrameLayout.LayoutParams(-1,-1))
        rootLayout.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) updatePortraitLayout()
        }
        holdToTalk = getSharedPreferences("sound", MODE_PRIVATE).getBoolean("ptt", false)
        talkButton = android.widget.Button(this).apply {
            setText(com.xcloud.tclnative.R.string.hold_to_talk)
            alpha = .78f
            isFocusable = false
            visibility = View.GONE
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> pressTalk(true)
                    MotionEvent.ACTION_UP -> { pressTalk(false); view.performClick() }
                    MotionEvent.ACTION_CANCEL -> pressTalk(false)
                }
                true
            }
        }
        rootLayout.addView(talkButton, FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        setContentView(rootLayout)
        dataSettings = sessionDataStore.read()
        observingDataNetwork = runCatching {
            connectivity?.registerDefaultNetworkCallback(dataNetworkCallback) != null
        }.getOrDefault(false)
        (getSystemService(Context.INPUT_SERVICE) as InputManager).registerInputDeviceListener(deviceListener,null)

        val savedTicket = authenticator.getSavedRpsTicket()
        if (!savedTicket.isNullOrEmpty() && authenticator.supportsConsoleTransfer()) {
            if (!recentHome.enabled) syncRecentHome(reconcileDisabled = true)
            renderSessionRestore()
            connectToXboxCloud()
        } else {
            renderLoginMenu()
            if(!savedTicket.isNullOrEmpty()) loginView?.showError(UiText.text("Atualize seu login para conectar os jogos."))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val request = intent.getStringExtra("shortcut_request")
        if (request != null && request == lastShortcutRequest) return
        if (pendingLaunch.receive(intent)) {
            setIntent(intent)
            lastShortcutRequest=request
            if (playback.job?.isActive != true && transitionPanel.visibility==View.VISIBLE && !transitionPanel.exiting) {
                transitionPanel.showStartup(pendingLaunch.titleId?.let { GameTitle(it,UiText.text("Seu jogo")) },UiText.text("Preparando seu jogo…"))
                loadStartupArtwork()
            }
            launchPendingShortcut()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pending_game",pendingLaunch.titleId)
        outState.putString("last_shortcut_request",lastShortcutRequest)
        outState.putString("pending_shortcut_apk",pendingShortcutApk?.name)
        pendingHomeChannel?.let {
            outState.putLong("pending_home_channel", it.id)
            outState.putString("pending_home_channel_kind", it.channel.name)
        }
        outState.putString("diagnostic_export_id", pendingDiagnosticExport?.id)
        outState.putString("hud_export", pendingHudExport)
        outState.putString("capture_document", captureDocumentInFlight?.name)
        outState.putStringArrayList("capture_queue", ArrayList(captureDocuments.map { it.name }))
        super.onSaveInstanceState(outState)
    }

    private fun launchPendingShortcut(): Boolean {
        if (accountSwitchJob?.isActive == true) return false
        val signaling = currentSignaling ?: return false // Login/catalog loading retain the pending game.
        if (pendingLaunch.titleId == null) return false
        val game = pendingLaunch.consume(currentGames)
        if (game == null) {
            ConsoleDialogs.message(this,UiText.text("Atalho indisponível"),UiText.text("Este jogo não está disponível no catálogo desta conta. Atualize o catálogo nas configurações."))
        } else if (playback.job?.isActive != true) {
            launchCloudGame(signaling, game, fromShortcut = true)
            return true
        } else if (sessionSaved && remotePlayReturn == null && activeGame?.titleId == game.titleId) {
            resumeSavedSession()
            return true
        } else if (activeGame?.titleId != game.titleId && shortcutSwitchDialog == null) {
            val generation = playbackGeneration
            val dialog = ConsoleDialogs.message(this, UiText.text("Trocar de jogo"),
                UiText.text("Encerrar a sessão atual e abrir {0}?", UiText.nested(game.name)),
                listOf(ConsoleAction(UiText.text("Cancelar")) {}, ConsoleAction(UiText.text("Jogar na nuvem")) {
                    if (generation == playbackGeneration && currentSignaling === signaling && activityVisible) {
                        launchCloudGame(signaling, game, fromShortcut = true)
                    }
                }))
            shortcutSwitchDialog = dialog
            dialog.setOnDismissListener { if (shortcutSwitchDialog === dialog) shortcutSwitchDialog = null }
        }
        return false
    }

    private fun restoreVideoOutput() {
        playbackDisplay.restore()
        if (::surfaceRenderer.isInitialized) surfaceRenderer.setFrameRateMatching(false)
        AppControllerWindows.refreshPlaybackDisplay(this)
    }

    private fun validateVideoOutput() {
        if (!playbackDisplay.validate(window.decorView.display)) surfaceRenderer.setFrameRateMatching(false)
        AppControllerWindows.refreshPlaybackDisplay(this)
    }

    private fun configureVideoOutput(settings: PlaybackSettings, playing: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 30) window.setPreferMinimalPostProcessing(settings.videoMode.lowLatency)
        if (!playing || !activityVisible || isInMultiWindowMode || isInPictureInPictureMode || portraitLayout != null || !settings.matchDisplayMode) {
            restoreVideoOutput()
            return
        }
        val display = window.decorView.display
        val tv4k = devicePlatform.television && display?.displayId == android.view.Display.DEFAULT_DISPLAY &&
            (settings.nativeUpscaling || (!settings.tryDirectOutput && settings.fsr != FsrMode.OFF &&
                settings.videoMode != VideoMode.COMPATIBILITY))
        val matched = playbackDisplay.apply(display, settings.displayCadence, tv4k, settings.highRefreshGeneration, settings.imageLab.fpsLimit)
        surfaceRenderer.setFrameRateMatching(matched, playbackDisplay.requestedHz)
        AppControllerWindows.refreshPlaybackDisplay(this)
    }

    private var displaySuspendedForWindow = false

    private fun refreshPlayingDisplay() {
        if (!sessionSaved && activeGame != null) {
            sessionSettings?.let { configureVideoOutput(it.copy(matchDisplayMode = playbackSettings.matchDisplayMode,
                nativeUpscaling = surfaceRenderer.nativeUpscaling, fsr = sessionImage(playbackSettings).fsr), playing = true) }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::rootLayout.isInitialized) {
            rootLayout.requestApplyInsets()
            updatePortraitLayout()
        }
        updateWindowedDisplay(isInMultiWindowMode || isInPictureInPictureMode)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean) {
        super.onMultiWindowModeChanged(isInMultiWindowMode)
        updateWindowedDisplay(isInMultiWindowMode || isInPictureInPictureMode)
    }

    private fun supportsPortraitPlayback() = !devicePlatform.television &&
        InputDeviceProfile.read(this, devicePlatform).touchDevice

    private var externalPlayback: ExternalPlayback? = null
    private fun updateExternalScreen() {
        val eligible = gamePresentationActive && activityResumed && !isInPictureInPictureMode &&
            !devicePlatform.television && sessionSettings?.tryDirectOutput == false &&
            getSharedPreferences("handheld", MODE_PRIVATE).getBoolean("external", false)
        if (eligible && externalPlayback == null) {
            externalPlayback = ExternalPlayback(this, rootLayout, surfaceRenderer) {
                touchView.releaseInputs()
                updatePortraitLayout()
                surfaceRenderer.requestLayout()
            }
        }
        externalPlayback?.enable(eligible)
    }

    private fun setGamePresentation(active: Boolean) {
        gamePresentationActive = active
        syncStreamWifi()
        if (!active) pressTalk(false)
        updateTalkButton()
        updateExternalScreen()
        if (!portraitPip && !isInPictureInPictureMode && !isInMultiWindowMode) {
            val desired = if (active && playbackSettings.portraitPlayback && supportsPortraitPlayback())
                ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
            if (requestedOrientation != desired) requestedOrientation = desired
        }
        updatePortraitLayout()
        renderStatisticsOverlay()
    }

    private fun updatePortraitLayout() {
        if (!::touchView.isInitialized) return
        val next = if (externalPlayback?.external != true && gamePresentationActive && playbackSettings.portraitPlayback && supportsPortraitPlayback() &&
            !portraitPip && !isInPictureInPictureMode) PortraitPlaybackLayout.resolve(
                rootLayout.width, rootLayout.height, displayCutout, surfaceRenderer.sourceAspect
            ) else null
        if (next == portraitLayout) return
        val switched = (next == null) != (portraitLayout == null)
        if (switched) {
            hudLibraryPanel?.close()
            hudLibraryPanel = null
        }
        touchView.releaseInputs()
        portraitLayout = next
        surfaceRenderer.portraitOutput = next != null
        val video = next?.video
        // Viewport coordinates are physical pixels, including in right-to-left layouts.
        val left = if (rootLayout.layoutDirection == View.LAYOUT_DIRECTION_RTL) Gravity.END else Gravity.START
        surfaceRenderer.layoutParams = FrameLayout.LayoutParams(video?.width() ?: -1, video?.height() ?: -1,
            Gravity.TOP or left).apply {
            leftMargin = video?.left ?: 0
            topMargin = video?.top ?: 0
        }
        touchView.setHudRegion(next?.controls, if (switched) activeGame?.let { activeHudStore.read(it.titleId) } else null)
        if (switched) refreshPlayingDisplay()
    }

    private fun showScreenOptions(back: () -> Unit) {
        val prefs = getSharedPreferences("handheld", MODE_PRIVATE)
        val external = prefs.getBoolean("external", false)
        val spaced = prefs.getBoolean("spaced", false)
        val info = if (playbackSettings.tryDirectOutput) "A Saída direta tem prioridade. Escolha o Renderizador Nativo para separar as telas."
            else "Com o Renderizador Nativo, o vídeo vai para uma tela de apresentação Android disponível. Use HUD virtual ou controle físico."
        ConsoleDialog(this, "Tablet e tela externa").apply {
            body.addView(text(info, 19))
            addMenuItem((if (external) "✓  " else "○  ") + "Vídeo externo e controles neste aparelho") {
                prefs.edit().putBoolean("external", !external).apply()
                updateExternalScreen()
                showScreenOptions(back)
            }
            addMenuItem((if (spaced) "✓  " else "○  ") + "HUD espaçado para tablet") {
                prefs.edit().putBoolean("spaced", !spaced).apply()
                touchView.applyHud(touchView.configuration)
                showScreenOptions(back)
            }
            addAction("Voltar", back)
            setOnCancelListener { back() }
            show()
        }
    }

    private fun showPlaybackOrientation(back: () -> Unit) {
        val value = settingsStore.read()
        GameMediaPanel.orientation(this, value.portraitPlayback, { portrait ->
            playbackSettings = settingsStore.update(value, value.copy(portraitPlayback = portrait))
            setGamePresentation(gamePresentationActive)
        }, back)
    }

    private fun updateWindowedDisplay(windowed: Boolean) {
        val wasWindowed = displaySuspendedForWindow
        displaySuspendedForWindow = windowed
        if (windowed) {
            if (::surfaceRenderer.isInitialized) surfaceRenderer.suspendHighRateGeneration()
            restoreVideoOutput()
        }
        else if (wasWindowed) {
            setGamePresentation(gamePresentationActive)
            refreshPlayingDisplay()
        }
        else if (::surfaceRenderer.isInitialized) validateVideoOutput()
    }

    internal fun hasPlaybackBehindPanels() = sessionSettings != null && activeGame != null && !sessionSaved

    private fun renderLoginMenu(backFromQr: (() -> Unit)? = null) {
        accountConnectionGeneration++
        nanoCloudConnectTest = null
        if (sessionSaved) {
            playback.cancel()
            clearPlaybackBindings()
            activeGame = null
            clearSavedSession()
        }
        remotePlayPanel?.dialog?.dismiss()
        remotePlayPanel = null
        remotePlayReturn = null
        friendsPanel?.close();friendsPanel=null
        playtimeJob?.cancel();playtimeJob=null;playtimeCheckedAt=null
        ownershipJob?.cancel();ownershipJob=null
        galleryLaunchJob?.cancel(); galleryLaunchJob=null
        recentHistoryJob?.cancel(); recentHistoryJob=null
        accountJob?.cancel()
        qrPollingJob?.cancel()
        dashboardCatalog.cancel()
        dashboard?.close(); dashboard = null
        loginView?.close()
        endPhonePairing()
        gameLibrary = null
        backupPanel = null
        currentSignaling = null
        currentSession = null
        startupArtJob?.cancel(); startupArtJob=null
        transitionPanel.dismiss(); pendingAutomaticReport=null
        currentGames = emptyList()
        syncRecentHome(reconcileDisabled = true)
        controlPanel.removeAllViews()
        controlPanel.setPadding(0,0,0,0)
        controlPanel.setBackgroundColor(Color.TRANSPARENT)
        controlPanel.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT)
        val view = ConsoleLoginView(this,
            signIn = { startDeviceCodeLoginFlow(openInBrowser = false) },
            back = { if (loginView?.isQr == true) backFromQr?.invoke() ?: renderLoginMenu() else showExitDialog() },
            openApproval = ::openAccountPage,
            browserSignIn = { startDeviceCodeLoginFlow(openInBrowser = true) },
            savedAccounts = if (authenticator.savedAccounts().isNotEmpty()) ({ showAccountSwitcher {} }) else null)
        loginView = view
        controlPanel.addView(view, LinearLayout.LayoutParams(-1,-1))
        controlPanel.visibility = View.VISIBLE
        hudTextView.visibility = View.GONE
    }

    private fun renderSessionRestore() {
        loginView?.close(); loginView=null
        controlPanel.removeAllViews(); controlPanel.visibility=View.GONE
        val id=pendingLaunch.titleId
        transitionPanel.showStartup(id?.let { GameTitle(it,UiText.text("Seu jogo")) },
            if(id!=null) UiText.text("Preparando seu jogo…") else UiText.text("Restaurando sua sessão…"))
        hudTextView.visibility=View.GONE
        loadStartupArtwork()
    }
    private fun loadStartupArtwork() {
        startupArtJob?.cancel()
        val id=pendingLaunch.titleId ?: return
        startupArtJob=mainScope.launch {
            val game=withContext(Dispatchers.IO) { catalogCache.artwork(id) }
            if(game!=null && pendingLaunch.titleId==id && transitionPanel.visibility==View.VISIBLE && !transitionPanel.exiting)
                transitionPanel.setGame(game)
        }
    }
    private fun accountProgress(message: String) {
        loginView?.showConnecting(message)
        if(transitionPanel.visibility==View.VISIBLE && !transitionPanel.exiting) transitionPanel.updateStatus(message)
    }
    private fun accountFailure(error: Throwable, step: CloudConnectionStep, expectedGeneration: Long? = null, retry: () -> Unit) {
        val requiresLogin = error is com.xcloud.tclnative.auth.AuthenticationRequiredException && step != CloudConnectionStep.CONSOLE_TOKEN
        val message = when {
            requiresLogin -> UiText.text("Sua sessão precisa ser renovada. Entre novamente na sua conta.")
            else -> UiText.text("Não foi possível restaurar a conexão agora. Seu login salvo foi preservado.")
        }
        if (requiresLogin) {
            if (!authenticator.clearSession(expectedGeneration)) return
            renderLoginMenu()
        }
        loginView?.showError(message)
        if (requiresLogin) return

        val title = UiText.text("Conexão não concluída")
        val actions = listOfNotNull(
            ConsoleAction(UiText.text("Tentar novamente"), retry).takeUnless { requiresLogin },
            ConsoleAction(UiText.text("Testar conexão")) {
                showCloudConnectionTest { accountFailure(error, step, expectedGeneration, retry) }
            }.takeIf { !requiresLogin && authenticator.getSavedRpsTicket() != null },
            ConsoleAction(UiText.text("Reprodução remota")) { showRemotePlay(onBack = retry) }
                .takeIf { authenticator.getSavedRpsTicket() != null },
            ConsoleAction(UiText.text("Entrar novamente")) { renderLoginMenu() })
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        val diagnostic = cloudConnectionDiagnostic(error, step, version)
        fun close() { if (transitionPanel.visibility == View.VISIBLE) renderLoginMenu() }
        ConsoleDialog(this, title, ConsolePanelPurpose.SETTINGS_LIST).apply {
            body.addView(text(message, 22))
            body.addView(text(diagnostic, 18, color = DashboardTheme.muted), LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = px(10)
                bottomMargin = px(16)
            })
            actions.forEach { addMenuItem(it.label, it.action) }
            addPersistentAction(UiText.text("Copiar diagnóstico")) { copyDiagnostic(diagnostic) }
            addAction(UiText.text("Fechar"), ::close)
            closeCancels = true
            setOnCancelListener { close() }
            show()
        }
    }

    private fun showCloudConnectionTest(back: () -> Unit) {
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        ConsoleDialog(this, UiText.text("Testar conexão"), ConsolePanelPurpose.SETTINGS_LIST).apply {
            val status = text(UiText.text("Consultando…"), 20).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            body.addView(status)
            var report: String? = null
            val copy = addPersistentAction(UiText.text("Copiar diagnóstico")) { report?.let(::copyDiagnostic) }
            copy.isEnabled = false
            addAction(UiText.text("Voltar"), back)
            setOnCancelListener { back() }
            closeCancels = true
            show()
            val job = mainScope.launch {
                val country = async { ConnectionCountry.lookup() }
                val outcome = authenticator.probeCloudAuthorization()
                val diagnostic = cloudOfferingDiagnostic(version, country.await(), outcome)
                if (isShowing) {
                    report = diagnostic
                    status.text = diagnostic
                    copy.isEnabled = true
                }
            }
            addCleanup { job.cancel() }
        }
    }

    private fun startDeviceCodeLoginFlow(openInBrowser: Boolean) {
        qrPollingJob?.cancel()
        val view = loginView ?: return
        view.beginQr(openInBrowser)
        qrPollingJob = mainScope.launch {
            val qrRes = authenticator.requestDeviceCodeQr()
            qrRes.onSuccess { info ->
                if (loginView !== view) return@onSuccess
                view.showQr(info)
                authenticator.pollForDeviceCodeLogin(info) { interrupted ->
                    withContext(Dispatchers.Main) {
                        if (loginView === view) view.showApprovalConnection(interrupted)
                    }
                }.onSuccess {
                    if (loginView === view) connectToXboxCloud()
                }.onFailure { error ->
                    if (loginView === view) view.showError(UiText.text("Não foi possível concluir o login. {0}",UiText.nested(error.message.orEmpty())))
                }
            }.onFailure { error ->
                if (loginView === view) view.showError(UiText.text("Não foi possível gerar o QR Code. {0}",UiText.nested(error.message.orEmpty())))
            }
        }
    }

    private fun showAccountSwitcher(back: () -> Unit) {
        if (activeGame != null) return
        val accounts = authenticator.savedAccounts()
        val current = accounts.firstOrNull { it.active }
        val actions = accounts.mapIndexed { index, account ->
            val name = account.name ?: UiText.text("Conta {0}", UiText.nested(index + 1))
            ConsoleAction(if (account.active) "✓ $name" else name) {
                if (account.active && currentSession != null && dashboard != null) back()
                else switchToSavedAccount(account.id)
            }
        } + listOfNotNull(
            ConsoleAction(UiText.text("Adicionar conta")) {
                val backFromQr = current?.let { account -> { switchToSavedAccount(account.id) } }
                renderLoginMenu(backFromQr)
                startDeviceCodeLoginFlow(openInBrowser = InputDeviceProfile.read(this, devicePlatform).touchDevice)
            },
            current?.let {
                ConsoleAction(UiText.text("Sair desta conta")) {
                    ConsoleDialogs.message(this, UiText.text("Sair desta conta"),
                        UiText.text("Remover o login desta conta do aparelho?"), listOf(
                            ConsoleAction(UiText.text("Cancelar")) { showAccountSwitcher(back) },
                            ConsoleAction(UiText.text("Sair")) {
                                authenticator.clearSession()
                                renderLoginMenu()
                                syncHomeShortcuts()
                            }), onCancel = { showAccountSwitcher(back) })
                }
            }
        )
        ConsoleDialogs.menu(this, UiText.text("Trocar conta"), actions, back)
    }

    private fun switchToSavedAccount(id: String) {
        if (activeGame != null || accountSwitchJob?.isActive == true) return
        qrPollingJob?.cancel()
        accountJob?.cancel()
        accountConnectionGeneration++
        dashboardCatalog.cancel()
        renderSessionRestore()
        accountSwitchJob = mainScope.launch {
            val activated = try { withContext(Dispatchers.IO) { authenticator.activateAccount(id) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: com.xcloud.tclnative.auth.AuthenticationRequiredException) { false }
            if (!activated) {
                renderLoginMenu()
                return@launch
            }
            // The old dashboard owns all catalog, profile, history and library jobs for its account.
            renderLoginMenu()
            syncHomeShortcuts()
            renderSessionRestore()
            connectToXboxCloud()
        }
    }

    private fun connectToXboxCloud() {
        accountJob?.cancel()
        val view = loginView
        if (view == null && transitionPanel.visibility != View.VISIBLE) renderSessionRestore()
        val request = ++accountConnectionGeneration
        val credentialGeneration = authenticator.credentialGeneration()
        fun current() = request == accountConnectionGeneration && loginView === view
        accountProgress(UiText.text("Conectando sua conta ao Xbox…"))
        accountJob = mainScope.launch {
            authenticator.authenticateToXCloud().onSuccess { session ->
                if (!current()) return@launch
                val signaling = dashboardSignaling(session)
                val artwork = async(Dispatchers.IO) { catalogCache.warm() }
                val titles = try {
                    CatalogHome.start(
                        authorizeConsole = { authenticator.getConsoleTransferToken(session.credentialGeneration) },
                        fetch = signaling::fetchCatalogGames
                    )
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    if (current()) accountFailure(error, CloudConnectionStep.CONSOLE_TOKEN) { if (current()) connectToXboxCloud() }
                    return@launch
                }
                if (!current()) return@launch
                currentSession=session
                accountProgress(if(pendingLaunch.titleId!=null) UiText.text("Preparando o jogo do atalho…") else UiText.text("Conta conectada. Carregando seu catálogo…"))
                artwork.await()
                if (!current()) return@launch
                titles.fold(
                    onSuccess = { renderGameDashboard(session, prepared = signaling, initial = it) },
                    onFailure = { error ->
                        accountFailure(error, CloudConnectionStep.CATALOG, session.credentialGeneration) {
                            renderGameDashboard(session)
                        }
                    }
                )
            }.onFailure { error ->
                if (current()) accountFailure(error, CloudConnectionStep.AUTHORIZATION, expectedGeneration = credentialGeneration) {
                    if (current()) connectToXboxCloud()
                }
            }
        }
    }

    private fun showExitDialog() {
        ConsoleDialogs.message(this,UiText.text("Sair do aplicativo?"),
            UiText.text("Seu login e seus favoritos continuarão salvos neste aparelho."), listOf(
                ConsoleAction(UiText.text("Continuar")) {}, ConsoleAction(UiText.text("Sair")) { finish() }))
    }

    private fun dashboardSignaling(session: XCloudSession) = XCloudSignalingClient(session, transferTokenProvider = {
            authenticator.getConsoleTransferToken(session.credentialGeneration, playbackNetwork)
        }, renewCloudAuthorization = { authenticator.renewCloudAuthorization(it, playbackNetwork) },
            dnsNetworkKey = ::adaptiveDnsNetworkKey, playbackNetwork = playbackNetwork)

    private fun renderGameDashboard(session: XCloudSession, validatedGames: List<GameTitle>? = null,
                                    prepared: XCloudSignalingClient? = null, initial: List<GameTitle>? = null) {
        if (currentSession !== session) return
        playtimeJob?.cancel();playtimeJob=null;playtimeCheckedAt=null
        ownershipJob?.cancel();ownershipJob=null
        galleryLaunchJob?.cancel(); galleryLaunchJob=null
        recentHistoryJob?.cancel(); recentHistoryJob=null
        val signaling = prepared ?: dashboardSignaling(session)
        dashboardCatalog.start dashboard@ { owner ->
            fun current() = owner.isCurrent() && currentSession === session
            val source = try {
                validatedGames ?: initial ?: signaling.fetchCatalogGames()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (current()) accountFailure(error, CloudConnectionStep.CATALOG, expectedGeneration = session.credentialGeneration) {
                    renderGameDashboard(session, validatedGames)
                }
                return@dashboard
            }
            if (!current()) return@dashboard
            // Account preferences and the public artwork cache are independent disk reads.
            val artwork = if (validatedGames == null) async(Dispatchers.IO) { catalogCache.restore(source) } else null
            val library = validatedGames?.let { gameLibrary } ?: withContext(Dispatchers.IO) {
                GameLibrary(this@MainActivity, session.libraryAccountId, session.userHash)
            }
            val allGames = artwork?.await() ?: source
            if (!current()) return@dashboard
            dashboard?.close()
            loginView?.close(); loginView = null
            gameLibrary = library
            currentGames=allGames; currentSignaling=signaling
            syncRecentHome()
            if(!sessionSaved && launchPendingShortcut()) {
                loginView?.close(); loginView=null
                return@dashboard // No catalog/grid or background galleries while the shortcut enters its game.
            }
            val catalog = createCatalogService(catalogCache,catalogWork::await)
            val progress = com.xcloud.tclnative.catalog.XboxGameProgressService()
            val view = GameDashboardView(this@MainActivity, library,
                onPlay = { game -> chooseLaunchMode(signaling, game) },
                onEstimate = { game ->
                    val region = sessionOptionsStore(session).read(game.titleId).region
                    if (currentSession === session) signaling.catalogWaitTime(game.titleId, region) else null
                },
                onSearch = { showCatalogSearch() },
                onOptions = { showSettings(session) },
                onExit = { if (sessionSaved) resumeSavedSession() else showExitDialog() },
                onFavoritesChanged = { syncHomeShortcuts() },
                onPlayProduct = { product -> playGalleryProduct(signaling,product) },
                onOwnershipNeeded = { requestOwnership() },onGameShortcut={ showGameShortcut(it) },
                onFriends={ showFriends { dashboard?.restoreFocus() } },
                onThemeSettings={ page -> showSettings(session,page) { dashboard?.restoreFocus() } },
                onRemotePlay={ showRemotePlay() }, onLoadGameDetails=catalog::gameDetails,
                onLoadGameProgress={ title ->
                    check(currentSession === session)
                    val xuid=session.xuid ?: authenticator.loadXboxProfile().getOrThrow().xuid
                    if (xuid == null) null else {
                        val authorization=authenticator.loadXboxSocialAuthorization().getOrThrow()
                        check(currentSession === session)
                        progress.load(authorization, xuid, title, UiText.locale.toLanguageTag())
                    }
                },
                onGameOptions={ game ->
                    SessionOptionsPanel(this@MainActivity,sessionOptionsStore(session),
                        session.regions,game.titleId,game.name,
                        testNetwork={ region, back -> showNetworkAnalysis(session, region, back) },
                        compareRegions={ title, back -> showRegionComparison(session, title, back) }) {}.show()
                },
                onStoreProduct={ id -> openAccountPage("https://www.xbox.com/${UiText.language.tag}/games/store/game/$id") },
                onLoadFriends={ loadXboxFriends(session) },
                onSwitchAccount={ showAccountSwitcher { dashboard?.restoreFocus(refreshCatalog=false) } },
                localControllerPresent=::localControllerPresent,
                onTouchSettings={ back -> if (currentSession === session) settingsPanel(session).chooseTouch(back) },
                onControlSettings={ back -> if (currentSession === session) showSettings(session, SettingsPage.CONTROLS, back) })
            if (!activityVisible) view.pauseArtwork()
            dashboard = view
            controlPanel.removeAllViews()
            controlPanel.setPadding(0, 0, 0, 0)
            controlPanel.setBackgroundColor(Color.TRANSPARENT)
            controlPanel.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT)
            controlPanel.addView(view, LinearLayout.LayoutParams(-1, -1))
            controlPanel.visibility = View.VISIBLE
            hudTextView.visibility = View.GONE
            view.setGames(allGames)
            showSavedSessionButton(view)
            revealDashboard(view)
            refreshCloudPlaytime(view)
            refreshCloudHistory(view,signaling,library)
            syncHomeShortcuts()
            if (!sessionSaved) launchPendingShortcut()
            suspend fun enrich(titles: List<GameTitle>) {
                val baseIds = titles.mapTo(hashSetOf()) { it.titleId }
                owner.enrich(catalog, titles, knownGames = { currentGames },
                    onMetadata = metadata@ { hydrated ->
                        val updated = CatalogHome.applyMetadata(hydrated, currentGames, baseIds)
                        if (updated === currentGames) return@metadata
                        currentGames = updated
                        if (controlPanel.visibility == View.VISIBLE) view.updateMetadata(currentGames)
                        refreshLoadingArt()
                        syncHomeShortcuts()
                        syncRecentHome()
                    },
                    onProgress = view::setMetadataProgress,
                    onGallery = view::setOfficialGallery,
                    onGalleryUpdate = view::updateOfficialGallery,
                    onAdded = view::setAddedGallery,
                    offering = session.offering)
            }
            launch {
                enrich(allGames)
                CatalogHome.refresh(source, catalogWork::await,
                    ready = { current() && dashboard === view && activityVisible && activeGame == null &&
                        galleryLaunchJob?.isActive != true && controlPanel.visibility == View.VISIBLE },
                    fetch = signaling::fetchCatalogGames,
                    publish = { old, fresh ->
                        val updated = CatalogHome.merge(old, fresh, currentGames)
                        if (updated != currentGames) {
                            currentGames = updated
                            view.replaceCatalog(updated)
                            syncHomeShortcuts()
                            syncRecentHome()
                        }
                        enrich(updated)
                    })
            }
            launch {
                authenticator.loadXboxProfile().onSuccess { profile ->
                    if (current() && dashboard === view) {
                        if (profile.xuid != null && (session.xuid == null || session.xuid == profile.xuid)) {
                            withContext(Dispatchers.IO) {
                                library.bindXboxAccount(profile.xuid)
                                SessionOptionsStore(this@MainActivity, "xuid:${profile.xuid}", session.userHash)
                            }
                            catalogWork.await()
                            if (!current() || dashboard !== view) return@onSuccess
                            view.refresh(); syncHomeShortcuts(); syncRecentHome()
                        }
                        authenticator.rememberAccountName(session, profile)
                        view.setProfile(profile)
                    }
                }
            }
        }
    }

    private fun showRemotePlay(selectedId: String? = null, onBack: (() -> Unit)? = null) {
        if (!activityVisible || activeGame != null || isFinishing || isDestroyed) return
        remotePlayPanel?.dialog?.dismiss()
        // A connection retry can open this dialog before either login or the catalog is visible.
        if (controlPanel.visibility == View.VISIBLE) transitionPanel.dismiss()
        val panel = RemotePlayPanel(this, ::openAccountPage)
        remotePlayPanel = panel
        var discover: Job? = null
        var connecting = false
        fun refresh() {
            discover?.cancel()
            panel.loading()
            discover = mainScope.launch {
                try {
                    val session = authenticator.authenticateToRemotePlay().getOrThrow()
                    val client = XCloudSignalingClient(session, transferTokenProvider = {
                        authenticator.getConsoleTransferToken(session.credentialGeneration, playbackNetwork)
                    }, renewRemotePlayAuthorization = { authenticator.renewRemotePlayAuthorization(it, playbackNetwork) },
                        playbackNetwork = playbackNetwork)
                    val consoles = client.fetchRemoteConsoles()
                    if (remotePlayPanel !== panel) return@launch
                    val profiles = RemotePlayProfileStore(this@MainActivity, session.accountId)
                    panel.profiles = profiles
                    panel.actions = session.commandAuthorization?.let { com.xcloud.tclnative.signaling.ConsoleActions(it) }
                    panel.showConsoles(consoles, selectedId, ::refresh) { console ->
                        if (remotePlayPanel !== panel || !activityVisible || activeGame != null) return@showConsoles
                        connecting = true
                        panel.dialog.dismiss()
                        remotePlayReturn = { showRemotePlay(console.serverId, onBack) }
                        // This display-only label never enters the catalog or per-title settings.
                        val display = GameTitle("remote-play", console.name)
                        launchPlayback(client, display, PlaybackOrigin.REMOTE_PLAY, remoteConsole = console, remoteProfiles = profiles)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (remotePlayPanel !== panel) return@launch
                    val message = if (error is com.xcloud.tclnative.auth.AuthenticationRequiredException)
                        UiText.text("Sua sessão precisa ser renovada. Entre novamente na sua conta.")
                    else UiText.text("Não foi possível consultar seus consoles Xbox. Tente novamente.")
                    panel.failure(message, ::refresh)
                }
            }
        }
        panel.dialog.setOnDismissListener {
            discover?.cancel()
            if (remotePlayPanel === panel) {
                remotePlayPanel = null
                if (!connecting && !isFinishing && !isDestroyed) {
                    if (onBack != null) onBack() else dashboard?.focusServiceSelector()
                }
            }
        }
        panel.dialog.show()
        refresh()
    }

    private fun playGalleryProduct(signaling: XCloudSignalingClient, product: GalleryProduct) {
        val view=dashboard ?: return
        val generation=playbackGeneration
        galleryLaunchJob?.cancel()
        Toast.makeText(this,UiText.text("Verificando disponibilidade do jogo no Xbox Cloud…"),Toast.LENGTH_SHORT).show()
        galleryLaunchJob=mainScope.launch {
            try {
                val known=currentGames
                val resolved=withContext(Dispatchers.Default) { OfficialGalleryCards.resolve(product,known) }
                    ?: signaling.resolveGalleryProduct(product.productId)
                if(dashboard!==view || currentSignaling!==signaling || generation!=playbackGeneration || controlPanel.visibility!=View.VISIBLE) return@launch
                if(resolved==null) {
                    ConsoleDialogs.message(this@MainActivity,UiText.text("Vínculo do jogo não confirmado"),
                        UiText.text("Não foi possível associar esta edição a um título jogável do catálogo autenticado. Isso não confirma falta de acesso na sua conta/região. Atualize o catálogo e tente novamente. Produto: {0}.",UiText.nested(product.productId)))
                    return@launch
                }
                val native=currentGames.firstOrNull { it.titleId.equals(resolved.titleId,true) } ?: resolved
                val card=CatalogCard(native,product,view.isGamePassProduct(product.productId))
                currentGames=currentGames.filterNot { it.titleId.equals(native.titleId,true) }+native
                view.setGames(currentGames)
                view.bindGalleryProduct(product.productId,native)
                chooseLaunchMode(signaling,card.playableGame()!!)
            } catch(cancelled: CancellationException) { throw cancelled }
            catch(_: Exception) {
                if(dashboard===view && currentSignaling===signaling)
                    ConsoleDialogs.message(this@MainActivity,UiText.text("Disponibilidade não confirmada"),
                        UiText.text("Não foi possível verificar o jogo. Tente novamente ou atualize o catálogo. Jogos comprados exigem a licença digital e as condições do serviço Xbox."))
            }
        }
    }

    private fun refreshCloudHistory(view: GameDashboardView,signaling: XCloudSignalingClient,library: GameLibrary) {
        recentHistoryJob?.cancel()
        view.beginRecentRefresh()
        recentHistoryJob=mainScope.launch {
            try {
                catalogWork.await()
                val ids=signaling.fetchRecentGames(currentGames)
                catalogWork.await()
                if(dashboard===view) {
                    withContext(Dispatchers.IO) { library.saveCloudRecent(ids) }
                    catalogWork.await()
                    if(dashboard===view) view.setRecentHistory(ids)
                }
            } catch(cancelled: CancellationException) { throw cancelled }
            catch(_: Exception) {
                catalogWork.await()
                if(dashboard===view) view.setRecentHistory(null)
            }
        }
    }

    private fun showCatalogSearch() {
        val view = dashboard ?: return
        ConsoleDialogs.search(this, view.searchQuery, ConsoleAction(UiText.text("Jogos: {0}", UiText.nested(view.ownershipFilter.label))) {
            showOwnershipFilter()
        }, onClearApplied = { if (view.searchQuery.isNotBlank()) view.setSearch("") }) { query -> view.setSearch(query) }
    }
    private fun refreshCloudPlaytime(view: GameDashboardView,force: Boolean=false,duringPlayback: Boolean=false) {
        if(dashboard!==view || activeGame!=null && !duringPlayback || duringPlayback && !transmissionReady || !activityVisible || playtimeJob?.isActive==true) return
        val offering = currentSession?.offering ?: return
        val now=android.os.SystemClock.elapsedRealtime()
        if(!force && view.cloudPlaytimeSnapshot().status!=CloudPlaytimeStatus.CHECKING && playtimeCheckedAt?.let { now-it<300_000 }==true) return
        playtimeCheckedAt=now;view.setCloudPlaytime(CloudPlaytime(CloudPlaytimeStatus.CHECKING))
        playtimeJob=mainScope.launch {
            try {
                val version=packageManager.getPackageInfo(packageName,0).versionName ?: "1.0"
                val gate: suspend () -> Unit=if(duringPlayback) ({}) else catalogWork::await
                val value=CloudPlaytimeService({ authenticator.loadStoreAuthorization().getOrThrow() },gate,
                    appVersion=version, offering=offering).fetch()
                if(dashboard===view) { view.setCloudPlaytime(value);if(duringPlayback) renderStatistics() }
            } finally { if(playtimeJob===currentCoroutineContext()[Job]) playtimeJob=null }
        }
    }

    private fun showOwnershipFilter() {
        val view=dashboard ?: return
        com.xcloud.tclnative.ui.dashboard.LibraryFilterPanel.show(this,view.ownershipFilter,view.ownershipInformation,
            choose={ filter -> if(dashboard===view) { view.setOwnershipFilter(filter);showCatalogSearch() } },
            refresh={ requestOwnership(retry=true);showCatalogSearch() },onBack={ showCatalogSearch() })
    }

    private fun requestOwnership(retry: Boolean=false) {
        val view=dashboard ?: return
        val offering = currentSession?.offering ?: return
        if(ownershipJob?.isActive==true) return
        val ids=view.beginOwnershipRequest(retry)
        if(ids.isEmpty()) return
        ownershipJob=mainScope.launch {
            try {
                val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
                val rights = CloudPlaytimeService({ authenticator.loadStoreAuthorization().getOrThrow() },
                    catalogWork::await, appVersion = version, offering = offering).fetchOwnership(ids)
                if (dashboard === view) view.updateOwnership(rights)
            } finally {
                if(dashboard===view) { ownershipJob=null;view.finishOwnershipRequest() }
            }
        }
    }

    private fun showSettings(session: XCloudSession,startPage: SettingsPage=SettingsPage.ROOT,onBack: () -> Unit={}) {
        settingsPanel(session,onBack).open(startPage)
    }
    private fun settingsPanel(session: XCloudSession,onBack: () -> Unit={}): PlaybackSettingsPanel {
        var returnPage=SettingsPage.ROOT
        val game=if (remotePlayReturn != null) null else activeGame ?: dashboard?.selectedGame
        fun back() { showSettings(session,returnPage,onBack) }
        return PlaybackSettingsPanel(this,settingsStore,
            changed = { applyPlaybackSettings(settingsStore.read()) },
            remoteImageStore = remoteImageSettings,
            subscription = { openAccountPage("https://account.microsoft.com/services") },
            refresh = { renderGameDashboard(session) },
            soundOptions = ::showSound,
            screenOptions = if (devicePlatform.television) null else ({ showScreenOptions(::back) }),
            phonePad = when {
                devicePlatform.television -> ({ showPhonePairing(::back) })
                activeGame == null -> ({ startActivity(Intent(this, PhonePadActivity::class.java)) })
                else -> null
            },
            backup = if (activeGame != null) null else ({
                gameLibrary?.let { library ->
                    val store = com.xcloud.tclnative.settings.PortablePreferences(this, session.libraryAccountId,
                        library, currentGames.map { it.titleId })
                    backupPanel = com.xcloud.tclnative.ui.dashboard.BackupPanel(this, mainScope, store,
                        devicePlatform.television, { currentSession === session && activeGame == null && !isDestroyed },
                        {
                            controllerProfiles.invalidate()
                            applyPlaybackSettings(settingsStore.read())
                            renderGameDashboard(session, currentGames)
                        }, ::back).also { it.show() }
                }
                Unit
            }),
            switchAccount = { showAccountSwitcher(::back) },
            testRumble = { showRumbleDiagnostics(::back) },
            homeShortcuts = { showHomeShortcuts(::back) },lastReport={ showLatestReport(::back) },
            sessionOptions={ showSessionOptionsMenu(session,::back) },controllerProfiles={ showControllerProfiles(::back) },
            onPageEntered={ returnPage=it },catalogInformation={ dashboard?.catalogInformation },
            backgrounds={ dashboard?.wallpaperChoices() ?: com.xcloud.tclnative.ui.dashboard.SeriesWallpaperGallery.fromGames(currentGames,listOfNotNull(activeGame)) },
            refreshPlaytime={ dashboard?.let { refreshCloudPlaytime(it,force=true) } },
            playtimeInformation={ dashboard?.cloudPlaytimeDiagnostics() ?: CloudPlaytime().diagnostics() },
            friends={ showFriends(::back) },gameShortcut=game?.let { selected -> ({ showGameShortcut(selected,::back) }) },
            sessionPanel=SessionOptionsPanel(this,sessionOptionsStore(session),session.regions,game?.titleId,game?.name,
                testNetwork={ region, done -> showNetworkAnalysis(session, region, done) },
                compareRegions={ title, done -> showRegionComparison(session, title, done) }, back=::back),
            back=onBack,allowAccountChanges=activeGame==null,
            gameControls=if(activeGame==null || sessionSaved) null else ({ showGameHudSettings { showSettings(session,SettingsPage.CONTROLS,onBack) } }),
            recovery=if(activeGame==null || sessionSaved) null else ({ showTransmissionRecovery { showSettings(session,SettingsPage.DIAGNOSTICS,onBack) } }),
            currentDiagnostics=if(activeGame==null) null else ({ showLiveDiagnostics { showSettings(session,SettingsPage.DIAGNOSTICS,onBack) } }),
            microphone=if(!holdToTalk && !sessionSaved && transmissionRecovery?.phase==TransmissionRecoveryState.Phase.ACTIVE) ::toggleMicrophone else null,
            statisticsChanged=::refreshStatisticsSettings,
            microphoneLabel={ webrtcClient?.microphoneLabel() ?: UiText.text("Ativar microfone") },
            videoMemoryInformation={ surfaceRenderer.memoryDiagnostics().takeIf { activeGame != null } },
            buyHours = if (activeGame == null) ({ showHoursPurchase(::back) }) else null,
            nanoCloudConnect = if (activeGame == null) ::showNanoCloudConnect else null,
            sessionHistory = { showSessionHistory(::back) }, sessionData = ::showDataUsage,
            startupTiming = { showStartupTiming(::back) },
            recentHomeChannel = if (recentHome.supportsChannel) ({ showRecentHomeChannel(::back) }) else null,
            cloudConnectionTest = if (activeGame == null) ::showCloudConnectionTest else null)
    }
    private var phonePad: com.xcloud.tclnative.net.LocalPad? = null
    private var phoneState = GamepadState()
    private var phoneArmed = false
    private var phoneStatus = ""
    private var pairingPanel: ConsoleDialog? = null

    private fun endPhonePairing() {
        phonePad?.close()
        phonePad = null
        pairedPhone = false
        pairingPanel?.dismiss()
        pairingPanel = null
        phoneState = GamepadState()
        phoneArmed = false
        if (activeGame != null) publishGamepad(0)
    }

    private fun showPhonePairing(back: () -> Unit) {
        val network = com.xcloud.tclnative.net.activeRemotePrefixes(this).firstOrNull {
            it.first is java.net.Inet4Address && it.first.isSiteLocalAddress
        }
        if (network == null) {
            endPhonePairing()
            ConsoleDialogs.message(this, "Celular como controle", "Conecte a TV à mesma rede local IPv4 do celular.")
            return
        }
        val page = ConsoleDialog(this, "Celular como controle")
        pairingPanel = page
        val message = page.text("", 23, true)
        page.body.addView(page.text("No celular, abra Controlar TV na entrada do app ou Celular como controle nas configurações. Digite ${network.first.hostAddress}.", 20))
        page.body.addView(message)
        fun update(value: String) {
            phoneStatus = value
            message.text = value
        }
        update(if (phonePad != null) phoneStatus else "Abrindo conexão…")
        var approval: CompletableDeferred<Boolean>? = null
        val confirm = page.addPersistentAction("Confirmar código") { approval?.complete(true) }.apply { visibility = View.GONE }
        page.addAction("Desconectar") { endPhonePairing(); back() }
        page.addAction("Voltar", back)
        page.setOnCancelListener { back() }
        page.addCleanup {
            approval?.complete(false)
            if (pairingPanel === page) pairingPanel = null
            if (!pairedPhone && phonePad != null) endPhonePairing()
        }
        page.show()
        if (phonePad != null) {
            // A paired host survives the menu. Refresh its status here when reopened.
            message.post(object : Runnable {
                override fun run() {
                    if (page.isShowing) {
                        message.text = phoneStatus
                        message.postDelayed(this, 500)
                    }
                }
            })
            return
        }
        val link = com.xcloud.tclnative.net.LocalPad()
        phonePad = link
        link.host(network.first, network.second, approve = { code ->
            val decision = CompletableDeferred<Boolean>()
            approval = decision
            update("O celular mostra o código $code?")
            confirm.visibility = View.VISIBLE
            confirm.requestFocus()
            val accepted = withTimeoutOrNull(60000) { decision.await() } == true
            confirm.visibility = View.GONE
            approval = null
            pairedPhone = accepted
            accepted
        }, status = { if (phonePad === link) update(it) }, input = { state ->
            if (phonePad === link) {
                if (screenOnly || !gameplayInputEnabled()) phoneArmed = false
                else if (state == GamepadState()) phoneArmed = true
                val next = if (phoneArmed) state else GamepadState()
                if (phoneState != next) {
                    phoneState = next
                    if (activeGame != null) publishGamepad(0, preserveButtonEdges = true)
                }
            }
        })
    }
    private var pairedPhone = false

    private fun showNanoCloudConnect(back: () -> Unit) {
        val test = nanoCloudConnectTest
        if (test?.running(playbackGeneration) == true && localControllerPresent()) test.noteLocalController()
        NanoCloudConnectPanel(this,
            openGuide = { openAccountPage("https://support.xbox.com/en-US/help/hardware-network/controller/cloud-connect") },
            arm = {
                if (activeGame == null && currentSession != null) {
                    nanoCloudConnectTest = NanoCloudConnectTest()
                    showNanoCloudConnect(back)
                }
            },
            reset = {
                if (nanoCloudConnectTest === test) {
                    nanoCloudConnectTest = null
                    showNanoCloudConnect(back)
                }
            },
            catalog = { dashboard?.restoreFocus(refreshCatalog = false) },
            back = back
        ).show(test)
    }

    private fun localControllerPresent(): Boolean = usbDirect.source != null ||
        InputDevice.getDeviceIds().asSequence().mapNotNull(InputDevice::getDevice)
            .any { !it.isVirtual && AndroidGamepadPolicy.supportsGamepad(it.sources) }
    private fun showControllerProfiles(back: () -> Unit) {
        val game = if (remotePlayReturn == null) activeGame ?: dashboard?.selectedGame else null
        com.xcloud.tclnative.ui.dashboard.ControllerProfilePanel(this,controllerProfiles,
            usbSources={ listOfNotNull(usbDirect.source) },hiddenAndroid=usbDirect::ownsAndroid) { if(webrtcClient!=null) (0..3).filter { controllers.sourceFor(it)!=null }.forEach(::publishGamepad) }.apply {
            gameName = game?.name
            gamePrefix = currentSession?.let { session -> game?.let { controllerProfiles.gamePrefix(session.libraryAccountId, it.titleId) } }
            fun descriptor(source: ControllerSource) = when (source) {
                is ControllerSource.Android -> InputDevice.getDevice(source.deviceId)?.descriptor
                is ControllerSource.Usb -> source.profileKey
            }
            player = { source -> if (activeGame != null) controllers.existingSlot(source)
                else if (descriptor(source) == chosenController && chosenController != null) 0 else null }
            if (!controllers.reservesPlayerOne || activeGame == null) primary = { source ->
                chosenController = descriptor(source)
                preferredControllerId = (source as? ControllerSource.Android)?.deviceId
                if (activeGame != null) {
                    resetController()
                    controllers.makePrimary(source)
                    if (source is ControllerSource.Android) controllers.slot(source.deviceId, chosenController)
                    refreshControllerGyro(rebind = true)
                }
            }
        }.show(back)
    }
    private fun showSessionOptionsMenu(session: XCloudSession,onBack: () -> Unit={ if(webrtcClient!=null) showGameMenu() else showSettings(session,SettingsPage.NETWORK) }) {
        val game=if (remotePlayReturn != null) null else activeGame ?: dashboard?.selectedGame
        SessionOptionsPanel(this,sessionOptionsStore(session),
            session.regions,game?.titleId,game?.name,
            testNetwork={ region, done -> showNetworkAnalysis(session, region, done) },
            compareRegions={ title, done -> showRegionComparison(session, title, done) }, back=onBack).show()
    }
    private fun sessionOptionsStore(session: XCloudSession) = SessionOptionsStore(this,session.libraryAccountId,session.userHash)
    private fun showLatestReport(onBack: (() -> Unit)?=null) {
        startupReportStore.read()?.let { startup ->
            val timeline = startup.timeline
            showCopyableErrorDialog(startup.game,startup.text,onBack,export = timeline?.let {
                { exportStartupTiming(it) }
            })
            return
        }
        withLatestReport { report ->
            if (report == null) ConsoleDialogs.message(this, UiText.text("Último diagnóstico"),
                UiText.text("Ainda não há uma partida com vídeo para mostrar."),
                listOf(ConsoleAction(UiText.text("Voltar")) { onBack?.invoke() }), onCancel = onBack)
            else showSessionReport(report, onBack)
        }
    }

    private fun showStartupTiming(back: () -> Unit) {
        val current = reportTracker?.timeline
        if (current != null && activeGame != null) {
            val snapshot = current.snapshot()
            StartupTimingPanel.show(this, activeGame?.name, snapshot, export = { exportStartupTiming(snapshot) }, back = back)
            return
        }
        val startup = startupReportStore.read()
        if (startup != null) {
            val snapshot = startup.timeline
            StartupTimingPanel.show(this, startup.game, snapshot,
                export = snapshot?.let { { exportStartupTiming(it) } }, back = back)
            return
        }
        withLatestReport { report ->
            StartupTimingPanel.show(this, report?.game, report?.timeline,
                export = report?.takeIf { it.timeline != null }?.let { { exportSessionHealth(it) } }, back = back)
        }
    }

    private fun withLatestReport(show: (SessionReport?) -> Unit) {
        lastSessionReport?.let { show(it); return }
        readReportData({ reportStore.read() }) { show(lastSessionReport ?: it) }
    }

    // Preferences can contain several hundred KiB of compressed history. Never inflate on Main.
    private fun <T> readReportData(load: () -> T, show: (T) -> Unit) {
        reportReadJob?.cancel()
        val generation = playbackGeneration
        reportReadJob = mainScope.launch {
            val value = withContext(Dispatchers.IO) { load() }
            if (generation == playbackGeneration && activityVisible && !isFinishing && !isDestroyed) show(value)
        }
    }
    private suspend fun finishSessionReport(tracker: SessionReportTracker, showAutomatically: Boolean = true) {
        val report=tracker.takeReport()
        if(report==null) { if(reportTracker===tracker) reportTracker=null; return }
        lastSessionReport=report
        try { withContext(Dispatchers.IO) { reportStore.save(report) } }
        catch(error: java.io.IOException) { if(!isFinishing && !isDestroyed) Toast.makeText(this,error.message,Toast.LENGTH_LONG).show() }
        val current=reportTracker===tracker
        if(current) reportTracker=null
        if(showAutomatically && current && activityVisible && !isFinishing && !isDestroyed && activeGame==null && settingsStore.read().sessionReport &&
            (report.durationMs>=5000 || report.end==SessionEnd.FAILURE)) {
            pendingAutomaticReport=report; showPendingReport()
        }
    }
    private fun showPendingReport() {
        if(!activityVisible || isFinishing || isDestroyed || activeGame!=null || dashboard==null ||
            controlPanel.visibility!=View.VISIBLE || transitionPanel.visibility==View.VISIBLE) return
        val report=pendingAutomaticReport ?: return
        pendingAutomaticReport=null
        if(!settingsStore.read().sessionReport) return
        postSessionDialog?.dismiss()
        showSessionReport(report) {
            val current=settingsStore.read()
            playbackSettings=settingsStore.update(current,current.copy(sessionReport=false))
        }
    }
    private fun showSessionHistory(back: () -> Unit) {
        readReportData({ reportStore.history() }) { reports ->
            SessionHealthPanel(this, back, ::exportSessionHealth).history(reports)
        }
    }

    private fun exportSessionHealth(report: SessionReport) {
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        readReportData({ report.shareableJson(version).toString(2) }, ::exportDiagnostic)
    }

    private fun startupTimingJson(snapshot: PlaybackTimeline.Snapshot): String {
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        return snapshot.shareableJson().put("version", version).toString(2)
    }

    private fun exportStartupTiming(snapshot: PlaybackTimeline.Snapshot) = exportDiagnostic(startupTimingJson(snapshot))

    private fun copyDiagnostic(diagnostic: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        val message = try {
            clipboard.setPrimaryClip(ClipData.newPlainText(UiText.text("Diagnóstico xCLOUD"), diagnostic))
            UiText.text("Diagnóstico copiado.")
        } catch (_: Exception) {
            UiText.text("Não foi possível copiar o diagnóstico.")
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun showStartupProblem(game: String, failure: SessionFailure, snapshot: PlaybackTimeline.Snapshot,
                                   compatibilityKey: Pair<Boolean, String>?, back: (() -> Unit)? = null) {
        if (isFinishing || isDestroyed) return
        val diagnostic = startupTimingJson(snapshot)
        startupFailureDialog?.dismiss()
        startupFailureDialog = StartupFailurePanel.show(this, game, failure, snapshot,
            copy = { copyDiagnostic(diagnostic) }, export = { exportDiagnostic(diagnostic) },
            compatibility = compatibilityAction(compatibilityKey, failure, back), back = { back?.invoke() })
    }

    private fun compatibilityAction(key: Pair<Boolean, String>?, failure: SessionFailure,
                                    back: (() -> Unit)? = null): (() -> Unit)? {
        if (key == null || failure.kind !in setOf(FailureKind.CODEC, FailureKind.RENDERER, FailureKind.DIRECT_OUTPUT_UNAVAILABLE, FailureKind.NO_VIDEO)) return null
        return {
            nextCompatibilityTitle = key
            Toast.makeText(this, UiText.text("Compatibilidade ativada para a próxima abertura deste jogo."), Toast.LENGTH_LONG).show()
            back?.invoke()
        }
    }

    private fun showSessionReport(report: SessionReport, back: (() -> Unit)? = null,
                                  disableAutomatic: (() -> Unit)? = null) {
        val timeline = if (report.health.points.isNotEmpty() || report.health.events.isNotEmpty() ||
            report.health.profileChanges.isNotEmpty()) {
            { SessionHealthPanel(this, {}, ::exportSessionHealth).details(report) { showSessionReport(report, back, disableAutomatic) }; Unit }
        } else null
        postSessionDialog = SessionReportPanel.show(this, report, onBack = back,
            export = { exportSessionHealth(report) }, timeline = timeline, disableAutomatic = disableAutomatic,
            startupTiming = report.timeline?.let { startup ->
                { StartupTimingPanel.show(this, report.game, startup, export = { exportSessionHealth(report) }) {
                    showSessionReport(report, back, disableAutomatic)
                }; Unit }
            })
    }

    private fun syncHomeShortcuts(requestVisibility: Boolean = false) {
        if (!homeShortcuts.supportsChannel || !homeShortcuts.enabled) return
        homeJobs.schedule(requestVisibility) {
            try {
                val favorites=currentGames.filter { gameLibrary?.isFavorite(it.titleId)==true }
                val channel=withContext(Dispatchers.IO) { homeShortcuts.sync(favorites) }
                if(requestVisibility && channel!=null) requestHomeChannel(channel, HomeChannel.FAVORITES)
            } catch(cancelled: CancellationException) { throw cancelled }
            catch(error: Exception) {
                if(requestVisibility) ConsoleDialogs.message(this@MainActivity,UiText.text("Canal da tela inicial"),
                    UiText.text("A TV não autorizou o canal de favoritos. Use Instalar atalho na TV para criar entradas individuais dos jogos."))
            }
        }
    }
    private fun syncRecentHome(requestVisibility: Boolean = false, reconcileDisabled: Boolean = false) {
        if (!recentHome.supportsChannel || (!recentHome.enabled && !reconcileDisabled)) return
        recentHomeJobs.schedule(requestVisibility || reconcileDisabled) {
            val library = gameLibrary
            val catalog = currentGames
            try {
                val channel = withContext(Dispatchers.IO) {
                    val games = if (recentHome.enabled && library != null) HomeShortcuts.recentGames(catalog, library.records())
                        else emptyList()
                    recentHome.sync(games)
                }
                if (requestVisibility && channel != null && recentHome.enabled) {
                    val empty = Build.VERSION.SDK_INT >= 26 && withContext(Dispatchers.IO) {
                        runCatching { recentHome.programCount(channel) }.getOrNull() == 0
                    }
                    if (empty) ConsoleDialogs.message(this@MainActivity, HomeChannel.RECENT.title,
                        UiText.text("Jogue nesta TV e solicite o canal novamente quando houver jogos recentes."))
                    else requestHomeChannel(channel, HomeChannel.RECENT)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (requestVisibility && recentHome.enabled && !isFinishing && !isDestroyed)
                    showHiddenRecentChannel(UiText.text("A TV não aceitou o pedido para exibir os jogos recentes."))
            }
        }
    }
    private suspend fun requestHomeChannel(id: Long, channel: HomeChannel) {
        val publisher = if (channel == HomeChannel.RECENT) recentHome else homeShortcuts
        val request = publisher.browsableRequest(id) ?: return
        val pending = HomeChannelRequest(id, channel)
        val hasConfirmation = request.resolveActivity(packageManager) != null
        val canTryDefault = channel == HomeChannel.RECENT && hasConfirmation &&
            withContext(Dispatchers.IO) { publisher.isOnlyPublishedChannel(id) }
        if (!activityResumed || !publisher.enabled || isFinishing || isDestroyed) return
        if (canTryDefault) {
            // An activity can be registered even when the launcher does not show its confirmation.
            val submitted = runCatching { publisher.requestVisible(id) }.isSuccess
            if (submitted) {
                delay(750)
                val visible = withContext(Dispatchers.IO) { publisher.isBrowsable(id) }
                if (!activityResumed || !publisher.enabled || isFinishing || isDestroyed) return
                if (visible) {
                    verifyHomeChannel(pending)
                    return
                }
            }
        }
        pendingHomeChannel = pending
        try {
            if (hasConfirmation) {
                startActivityForResult(request, REQUEST_HOME_CHANNEL)
                return
            }
            publisher.requestVisible(id)
            verifyHomeChannel(pending)
        } catch (error: Exception) {
            pendingHomeChannel = null
            throw error
        }
    }
    private fun verifyHomeChannel(request: HomeChannelRequest) {
        pendingHomeChannel = null
        mainScope.launch {
            val publisher = if (request.channel == HomeChannel.RECENT) recentHome else homeShortcuts
            // Some launchers finish the confirmation before their TV provider updates the row.
            val visible = withContext(Dispatchers.IO) {
                for (wait in listOf(0L, 250L, 500L, 1000L)) {
                    delay(wait)
                    if (runCatching { publisher.isBrowsable(request.id) }.getOrDefault(false)) return@withContext true
                }
                false
            }
            if (isFinishing || isDestroyed || !publisher.enabled) return@launch
            if (request.channel == HomeChannel.RECENT) {
                if (visible) ConsoleDialogs.message(this@MainActivity, HomeChannel.RECENT.title,
                    UiText.text("A TV autorizou o canal. Os jogos aparecem nas telas iniciais compatíveis após você jogar."))
                else showHiddenRecentChannel()
            } else ConsoleDialogs.message(this@MainActivity,UiText.text("Canal de favoritos"),if(visible)
                UiText.text("O sistema autorizou o canal Favoritos xCLOUD. Sua exibição depende da tela inicial da TV. Para criar um aplicativo de acesso direto, use Instalar atalho na TV.")
                else UiText.text("O canal não ficou visível na tela inicial. Use Instalar atalho na TV: o jogo aparecerá em Aplicativos, inclusive no Google TV."))
        }
    }
    private fun showHiddenRecentChannel(
        message: String = UiText.text("A tela inicial da TV ainda não autorizou a exibição dos jogos recentes.")
    ) {
        val library = gameLibrary
        val games = if (library == null) emptyList() else HomeShortcuts.recentGames(currentGames, library.records())
        val actions = mutableListOf(ConsoleAction(UiText.text("Fechar")) {})
        if (games.isNotEmpty()) actions += ConsoleAction(UiText.text("Instalar atalho do jogo")) {
            ConsoleDialogs.menu(this, HomeChannel.RECENT.title, games.map { game ->
                ConsoleAction(UiText.text("Instalar atalho na TV: {0}", UiText.nested(game.name))) {
                    createInstalledShortcut(game)
                }
            })
        }
        ConsoleDialogs.message(this, HomeChannel.RECENT.title, message, actions)
    }

    private fun showRecentHomeChannel(back: () -> Unit) {
        ConsoleDialog(this, HomeChannel.RECENT.title).apply {
            val status = text("…", 19, true)
            body.addView(status)
            val query = mainScope.launch {
                status.text = withContext(Dispatchers.IO) {
                    runCatching { recentHome.status() }.getOrElse { UiText.text("Indisponível") }
                }
            }
            addCleanup { query.cancel() }
            body.addView(text(UiText.text("Mostra os jogos na nuvem que esta conta jogou nesta TV. Escolha uma capa para abrir o jogo. A exibição depende da tela inicial da TV."), 22),
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })
            addMenuItem(ConsoleGlyph.RECENT, UiText.text("Solicitar canal na tela inicial")) {
                recentHome.enable(true)
                syncRecentHome(requestVisibility = true)
            }
            if (recentHome.enabled) addMenuItem(UiText.text("Desativar canal de jogos recentes")) {
                recentHome.enable(false)
                syncRecentHome(reconcileDisabled = true)
                back()
            }
            addAction(UiText.text("Voltar"), back)
            setOnCancelListener { back() }
            show()
        }
    }
    private fun showHomeShortcuts(onBack: (() -> Unit)?=null) {
        val favorites=currentGames.filter { gameLibrary?.isFavorite(it.titleId)==true }
        val actions=mutableListOf<ConsoleAction>()
        favorites.forEach { game ->
            actions+=ConsoleAction(UiText.text("Instalar atalho na TV: {0}",UiText.nested(game.name))) { createInstalledShortcut(game) }
        }
        if(homeShortcuts.supportsChannel) {
            actions+=ConsoleAction(UiText.text("Solicitar canal de favoritos na tela inicial")) {
                if(favorites.isEmpty()) ConsoleDialogs.message(this,UiText.text("Seus favoritos"),UiText.text("Adicione jogos com Y antes de criar os atalhos."))
                else { homeShortcuts.enable(true); syncHomeShortcuts(requestVisibility=true) }
            }
            if(homeShortcuts.enabled) actions+=ConsoleAction(UiText.text("Remover canal de favoritos")) {
                homeShortcuts.enable(false); homeJobs.cancel()
                homeJobs.schedule(true) { withContext(Dispatchers.IO) { runCatching { homeShortcuts.sync(emptyList()) } } }
            }
        }
        if(homeShortcuts.supportsPin) favorites.forEach { game ->
            actions+=ConsoleAction(UiText.text("Pedir atalho ao launcher: {0}",UiText.nested(game.name))) {
                val snapshot=currentGames
                mainScope.launch(Dispatchers.IO) { catalogCache.save(snapshot) }
                val image=ImageView(this)
                shortcutPosters.load(image,game.tileUrl ?: game.posterUrl,192,192,notifyPlaceholder=false) {
                    val accepted=homeShortcuts.pin(game,(image.drawable as? BitmapDrawable)?.bitmap)
                    Toast.makeText(this,if(accepted) UiText.text("Pedido enviado ao launcher. Confirme na tela inicial.") else UiText.text("O launcher não aceitou o pedido."),Toast.LENGTH_LONG).show()
                }
            }
        }
        if(actions.isEmpty()) ConsoleDialogs.message(this,UiText.text("Atalhos dos favoritos"),UiText.text("Adicione jogos aos favoritos com Y para criar seus atalhos."),listOf(ConsoleAction(UiText.text("Voltar")) { onBack?.invoke() }),onCancel=onBack)
        else ConsoleDialogs.menu(this,UiText.text("Atalhos dos favoritos"),actions,onBack=onBack ?: {})
    }
    private fun showGameShortcut(game: GameTitle,onBack: () -> Unit={}) {
        val actions=mutableListOf<ConsoleAction>()
        if(homeShortcuts.supportsPin) actions+=ConsoleAction(UiText.text("Fixar na tela inicial")) { pinGameShortcut(game) }
        actions+=ConsoleAction(UiText.text("Instalar atalho do jogo")) { createInstalledShortcut(game) }
        ConsoleDialogs.menu(this,UiText.text("Atalho • {0}",UiText.nested(game.name)),actions,onBack=onBack)
    }
    private fun pinGameShortcut(game: GameTitle) {
        val snapshot=currentGames
        mainScope.launch(Dispatchers.IO) { catalogCache.save(snapshot) }
        val image=ImageView(this)
        shortcutPosters.load(image,game.tileUrl ?: game.posterUrl,192,192,notifyPlaceholder=false) {
            val accepted=homeShortcuts.pin(game,(image.drawable as? BitmapDrawable)?.bitmap)
            Toast.makeText(this,if(accepted) UiText.text("Pedido enviado ao launcher. Confirme na tela inicial.") else UiText.text("O launcher não aceitou o pedido."),Toast.LENGTH_LONG).show()
        }
    }
    private fun createInstalledShortcut(game: GameTitle) {
        if(shortcutInstallJob?.isActive==true) return
        shortcutInstallJob=mainScope.launch {
            val snapshot=currentGames
            withContext(Dispatchers.IO) { catalogCache.save(snapshot) }
            val image=ImageView(this@MainActivity)
            val waiting=ConsoleDialogs.message(this@MainActivity,UiText.text("Criando atalho"),game.name,
                listOf(ConsoleAction(UiText.text("Cancelar")) { shortcutInstallJob?.cancel() }),onCancel={ shortcutInstallJob?.cancel() })
            var unclaimedApk: File? = null
            try {
                val artwork=CompletableDeferred<android.graphics.Bitmap?>()
                shortcutPosters.load(image,game.tileUrl ?: game.posterUrl,256,256,notifyPlaceholder=false) {
                    artwork.complete((image.drawable as? BitmapDrawable)?.bitmap)
                }
                val bitmap=artwork.await()
                val previous = pendingShortcutApk
                val apk = withContext(Dispatchers.IO) {
                    GameShortcutInstaller(this@MainActivity).create(game, bitmap, previous).also { unclaimedApk = it }
                }
                waiting.dismiss()
                pendingShortcutApk=apk
                unclaimedApk=null
                ConsoleDialogs.message(this@MainActivity,UiText.text("Instalar atalho: {0}",UiText.nested(game.name)),
                    UiText.text("Será instalado um pequeno aplicativo que abre este jogo no xCLOUD. Depois, procure o jogo em Aplicativos. No Google TV, adicione-o à fileira de apps favoritos pela própria tela inicial."),
                    listOf(ConsoleAction(UiText.text("Instalar atalho")) { if (pendingShortcutApk == apk) installPendingShortcut() },
                        ConsoleAction(UiText.text("Cancelar")) { discardPendingShortcut(apk) }),
                    onCancel={ discardPendingShortcut(apk) })
            } catch(cancelled: CancellationException) { throw cancelled }
            catch(error: Exception) { showCopyableErrorDialog(UiText.text("Atalho do jogo"),error.message ?: UiText.text("Não foi possível criar o atalho neste aparelho.")) }
            finally {
                shortcutPosters.cancel(image)
                waiting.dismiss()
                unclaimedApk?.let { apk -> withContext(NonCancellable + Dispatchers.IO) { apk.delete() } }
            }
        }
    }
    private fun discardPendingShortcut(apk: File) {
        if (pendingShortcutApk != apk) return
        pendingShortcutApk = null
        mainScope.launch(Dispatchers.IO) { apk.delete() }
    }
    private fun installPendingShortcut() {
        val apk=pendingShortcutApk?.takeIf(File::isFile) ?: return
        if(Build.VERSION.SDK_INT>=26 && !packageManager.canRequestPackageInstalls()) {
            try { startActivityForResult(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")),REQUEST_SHORTCUT_INSTALL_PERMISSION) }
            catch(_: android.content.ActivityNotFoundException) { ConsoleDialogs.message(this,UiText.text("Permitir instalação"),UiText.text("Nas configurações da TV, permita que o xCLOUD instale os atalhos dos jogos.")) }
            return
        }
        mainScope.launch {
            val renewed = withContext(Dispatchers.IO) { apk.setLastModified(System.currentTimeMillis()) }
            if (pendingShortcutApk != apk) return@launch
            val uri=androidx.core.content.FileProvider.getUriForFile(this@MainActivity,"$packageName.shortcuts",apk)
            try {
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                if (renewed) pendingShortcutApk = null
            } catch(_: android.content.ActivityNotFoundException) {
                ConsoleDialogs.message(this@MainActivity,UiText.text("Instalador indisponível"),UiText.text("A TV não disponibilizou um instalador de aplicativos para o atalho."))
            }
        }
    }
    private fun exportDiagnostic(payload: String) {
        if (pendingDiagnosticExport != null || diagnosticExportJob?.isActive == true) return
        if (Build.VERSION.SDK_INT >= 29 && devicePlatform.television) {
            saveDiagnosticToDownloads(payload)
            return
        }
        val app = applicationContext
        diagnosticExportJob = mainScope.launch {
            var staged: PendingDiagnostic? = null
            try {
                withContext(Dispatchers.IO) { staged = PendingDiagnostic.prepare(app, payload) }
                if (!activityVisible || isFinishing || isDestroyed) return@launch
                val request = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, "xcloud-diagnostics.json")
                pendingDiagnosticExport = staged
                startActivityForResult(request, REQUEST_DIAGNOSTIC_EXPORT)
                staged = null // The picker result now owns the file, even after activity recreation.
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: android.content.ActivityNotFoundException) {
                pendingDiagnosticExport = null
                if (Build.VERSION.SDK_INT >= 29) saveDiagnosticToDownloads(payload)
                else showDiagnosticCopyFallback(payload)
            } catch (_: Exception) {
                pendingDiagnosticExport = null
                showDiagnosticCopyFallback(payload)
            } finally {
                staged?.let { withContext(NonCancellable + Dispatchers.IO) { it.discard(app) } }
            }
        }
    }

    private fun completeDiagnosticDocument(accepted: Boolean, uri: Uri?) {
        val pending = pendingDiagnosticExport
        pendingDiagnosticExport = null
        val app = applicationContext
        // Finish an accepted write even if the user rotates or leaves the activity again.
        diagnosticExportJob = mainScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var retry: String? = null
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    try {
                        if (accepted) checkNotNull(pending).writeTo(app, checkNotNull(uri))
                    } catch (failure: Exception) {
                        retry = pending?.retryPayload(app)
                        throw failure
                    } finally {
                        pending?.discard(app)
                    }
                }
                if (accepted && !isFinishing && !isDestroyed)
                    Toast.makeText(this@MainActivity, UiText.text("Diagnóstico salvo."), Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showDiagnosticCopyFallback(retry)
            }
        }
    }

    @androidx.annotation.RequiresApi(29)
    private fun saveDiagnosticToDownloads(payload: String) {
        diagnosticExportJob = mainScope.launch {
            try {
                val name = withContext(Dispatchers.IO) { publishDiagnostic(contentResolver, payload) }
                if (!isFinishing && !isDestroyed) ConsoleDialogs.message(this@MainActivity,
                    UiText.text("Exportar diagnóstico"),
                    UiText.text("Diagnóstico salvo em Downloads/xCLOUD.\n{0}", UiText.nested(name)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showDiagnosticCopyFallback(payload)
            }
        }
    }

    private fun showDiagnosticCopyFallback(payload: String?) {
        if (isFinishing || isDestroyed) return
        val actions = listOfNotNull(
            payload?.let { ConsoleAction(UiText.text("Tentar novamente")) { exportDiagnostic(it) } },
            // The clipboard also goes through Binder. Reserve space for other activity transactions.
            payload?.takeIf { it.length <= 128 * 1024 && getSystemService(ClipboardManager::class.java) != null }
                ?.let { ConsoleAction(UiText.text("Copiar")) { copyDiagnostic(it) } },
            ConsoleAction(UiText.text("Fechar")) {}
        )
        ConsoleDialogs.message(this, UiText.text("Exportar diagnóstico"),
            UiText.text("Não foi possível salvar o diagnóstico neste aparelho."), actions)
    }

    internal val wallpaperDocuments by lazy { com.xcloud.tclnative.ui.dashboard.WallpaperDocuments(this,mainScope) }

    override fun onActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (wallpaperDocuments.result(requestCode,resultCode,data)) return
        if (requestCode in com.xcloud.tclnative.ui.dashboard.BackupPanel.OPEN..com.xcloud.tclnative.ui.dashboard.BackupPanel.SAVE) {
            backupPanel?.result(requestCode, data?.data?.takeIf { resultCode == RESULT_OK })
            return
        }
        if (requestCode == REQUEST_CAPTURE_EXPORT) {
            completeCaptureDocument(if (resultCode == RESULT_OK) data?.data else null)
            return
        }
        if (requestCode == REQUEST_HUD_EXPORT || requestCode == REQUEST_HUD_IMPORT) {
            completeHudDocument(requestCode, if (resultCode == RESULT_OK) data?.data else null)
            return
        }
        if (requestCode == REQUEST_DIAGNOSTIC_EXPORT) {
            completeDiagnosticDocument(resultCode == RESULT_OK, data?.data)
            return
        }
        if(requestCode==REQUEST_HOME_CHANNEL) pendingHomeChannel?.let { verifyHomeChannel(it) }
        if(requestCode==REQUEST_SHORTCUT_INSTALL_PERMISSION) {
            if(Build.VERSION.SDK_INT<26 || packageManager.canRequestPackageInstalls()) installPendingShortcut()
            else ConsoleDialogs.message(this,UiText.text("Instalação não autorizada"),UiText.text("O atalho foi criado, mas a permissão de instalação não foi concedida pela TV."))
        }
    }
    private fun applyPlaybackSettings(settings: PlaybackSettings) {
        val displayChanged = playbackSettings.matchDisplayMode != settings.matchDisplayMode
        val gainChanged = playbackSettings.audioGain != settings.audioGain
        playbackSettings=settings
        val image = sessionImage(settings)
        applyLiveVideo(sessionOptionsSnapshot?.localImage(image) ?: image)
        if (displayChanged) refreshPlayingDisplay()
        if (gainChanged && webrtcClient?.setOutputGain(settings.audioGain) == false) {
            Toast.makeText(this, UiText.text("Ganho acima de 100% será aplicado na próxima partida."), Toast.LENGTH_LONG).show()
        }
        val previous = sessionSettings ?: return
        val updated = previous.withGyroSettings(settings)
        if (previous != updated) {
            sessionSettings = updated
            gyro.stop()
            if (gameplayInputEnabled()) {
                resumeAuxiliaryInput()
                publishGamepad(0)
            }
        }
    }

    private fun PlaybackSettings.withGyroSettings(configured: PlaybackSettings) = copy(
        gyroMode = configured.gyroMode, gyroMethod = configured.gyroMethod, gyroSensitivity = configured.gyroSensitivity,
        gyroNativeTouch = configured.gyroNativeTouch, gyroSource = configured.gyroSource,
        gyroInvertY = configured.gyroInvertY, gyroInvertX = configured.gyroInvertX,
        gyroSensitivityY = configured.gyroSensitivityY
    )

    private fun applyLiveVideo(settings: PlaybackSettings) {
        if(surfaceRenderer.aspect!=settings.aspect) {
            // End contacts in the old coordinate space before changing the displayed video.
            touchView.releaseInputs()
            surfaceRenderer.aspect=settings.aspect
        }
        applyImageProcessing(settings)
    }
    private fun applyImageProcessing(saved: PlaybackSettings) {
        val settings = previewComparison?.let(saved::withImageComparison) ?: saved
        val direct = sessionSettings?.tryDirectOutput ?: settings.tryDirectOutput
        surfaceRenderer.applyImageSettings(settings, direct)
        surfaceRenderer.requestedImage?.let { reportTracker?.noteImageRequest(android.os.SystemClock.elapsedRealtime(), it) }
    }
    protected open fun prepareSessionRenderer(settings: PlaybackSettings): org.webrtc.EglBase? {
        com.xcloud.tclnative.ui.dashboard.ArtworkBackend.get(this).trimForInactiveCatalog()
        surfaceRenderer.compatibility=settings.videoMode==VideoMode.COMPATIBILITY
        surfaceRenderer.presentationFps = settings.presentationRate.fps
        applyImageProcessing(settings)
        surfaceRenderer.setPresentationPacing(settings.presentationPacing)
        surfaceRenderer.tryMotionFence = settings.tryMotionFence
        surfaceRenderer.nativeUpscaling=settings.nativeUpscaling
        surfaceRenderer.aspect=settings.aspect
        surfaceRenderer.minimalPostProcessingRequested=settings.videoMode.lowLatency && Build.VERSION.SDK_INT>=30
        surfaceRenderer.prepareForSession(settings.resolution.width, settings.resolution.height,
            directOutput = settings.tryDirectOutput)
        return if (settings.tryDirectOutput) null else surfaceRenderer.eglBase
    }
    private fun showRumbleDiagnostics(back: () -> Unit) {
        val active=usbDirect.snapshot().status in setOf(UsbControllerStatus.READY,UsbControllerStatus.WAITING_INPUT)
        val actions=mutableListOf(ConsoleAction(FeatureStatus.REVIEW.label(UiText.text("USB direto e teste de comandos"))) {
            com.xcloud.tclnative.ui.dashboard.UsbControllerPanel(this,usbDirect,activate={ candidate,exclusive ->
                usbRumble.disable { if(!isFinishing && !isDestroyed) usbDirect.enable(candidate,exclusive) }
            },profiles=::showControllerProfiles).show { showRumbleDiagnostics(back) }
        })
        if(active) {
            actions+=ConsoleAction(UiText.text("Testar vibração")) { usbDirect.test();showRumbleDiagnostics(back) }
            actions+=ConsoleAction(UiText.text("Desativar")) { usbDirect.disable { if(!isFinishing && !isDestroyed) showRumbleDiagnostics(back) } }
        } else {
            actions+=ConsoleAction(UiText.text("Testar via Android")) { rumble.test();showRumbleDiagnostics(back) }
            if (!devicePlatform.television && rumble.systemMotor()?.hasVibrator() == true) {
                actions += ConsoleAction(UiText.text("Testar vibração do aparelho")) {
                    rumble.testDevice(playbackSettings.rumbleStrength)
                    showRumbleDiagnostics(back)
                }
            }
            actions += ConsoleAction(UiText.text("Testar intensidade")) {
                ConsoleDialogs.menu(this, UiText.text("Intensidade da vibração"), listOf(25,50,75,100).map { strength ->
                    ConsoleAction("$strength%") { rumble.test(strength); showRumbleDiagnostics(back) }
                }) { showRumbleDiagnostics(back) }
            }
            if (Build.VERSION.SDK_INT >= 31) {
                InputDevice.getDeviceIds().map(InputDevice::getDevice).filterNotNull()
                    .filter { UsbControllerRumble.isGamepad(it) && it.vibratorManager.vibratorIds.size >= 4 }
                    .forEach { pad ->
                        actions += ConsoleAction(UiText.text("Motores e gatilhos") + " · " + pad.name) {
                            motors.setup(this, pad) { showRumbleDiagnostics(back) }
                        }
                    }
            }
            usbRumble.candidates().forEach { candidate ->
                actions+=ConsoleAction(UiText.text("Somente vibração USB — {0}",UiText.nested(candidate.label))) {
                    usbDirect.disable { if(!isFinishing && !isDestroyed)
                        usbRumble.enableAndTest(candidate) { if(!isFinishing && !isDestroyed) showRumbleDiagnostics(back) }
                    }
                }
            }
            actions+=ConsoleAction(UiText.text("Desativar teste USB")) { usbRumble.disable();showRumbleDiagnostics(back) }
        }
        val description=if(active) usbDirect.snapshot().status.label+"\n"+
            com.xcloud.tclnative.ui.dashboard.UsbControllerPanel.describe(usbDirect.snapshot(),AndroidControllerMonitor.snapshot())
            else usbDirect.snapshot().status.label+"\n\n"+rumble.describe()+"\n\n"+usbRumble.describe()
        com.xcloud.tclnative.ui.dashboard.RumbleDiagnosticsPanel.show(this,description,actions,back)
    }
    private fun showGameMenu() = showGameMenu(null)

    private fun showTouchGameMenu() {
        controllerPath.menuTouched()
        showGameMenu()
    }

    private fun showGameMenu(position: GameShortcutBar.Position?) {
        if (isInPictureInPictureMode || sessionSaved || controlPanel.visibility != View.GONE || transitionPanel.visibility==View.VISIBLE ||
            gameMenuDialog?.isShowing == true ||
            shortcutEditor?.isShowing == true || networkPanel?.dialog?.isShowing == true ||
            (webrtcClient == null && reloadTransmission==null) || queuePanel.visibility == View.VISIBLE) return
        resetController()
        val generation=playbackGeneration
        val device = InputDeviceProfile.read(this, devicePlatform)
        val barPosition = if (!device.television && device.touchDevice) position ?: GameShortcutBar.Position() else null
        var toolbar: GameShortcutBar? = null
        val back: () -> Unit = { if(generation==playbackGeneration) showGameMenu(toolbar?.position) }
        val active=transmissionRecovery?.phase==TransmissionRecoveryState.Phase.ACTIVE
        val touch=active && device.touchDevice && !screenOnly
        val client=webrtcClient
        val reload=reloadTransmission
        val imageStore = sessionImages
        val gameStore = imageStore as? GameImageSettings
        val liveSettings=PlaybackSettingsPanel(this,imageStore ?: settingsStore,{
            if (generation == playbackGeneration) {
                previewComparison = null
                applyPlaybackSettings(settingsStore.read())
            }
        },{},{},{},
            gameImageScope = gameStore?.let { store -> { store.enabled } },
            switchImageScope = gameStore?.let { store -> {
                if (generation == playbackGeneration) {
                    previewComparison = null
                    store.useGame(!store.enabled)
                    applyPlaybackSettings(settingsStore.read())
                }
            } },
            imageStatus = { receivedResolution() + "\n" + surfaceRenderer.liveImageStatus() },
            comparisonPreview = { previewComparison },
            toggleOriginal = {
                if (generation == playbackGeneration) {
                    previewComparison = (imageStore ?: settingsStore).read().nextComparisonPreview(previewComparison)
                    applyPlaybackSettings(settingsStore.read())
                }
            },
            liveVideoMode=sessionSettings?.videoMode ?: playbackSettings.videoMode,
            liveDirectOutput=sessionSettings?.tryDirectOutput,
            soundOptions = ::showSound,
            liveGyro=true, gyroControllerId=::gyroControllerId,
            microphone=if(!holdToTalk && active && webrtcClient?.canUseMicrophone()==true) ::toggleMicrophone else null,
            microphoneLabel={ UiText.text(webrtcClient?.microphoneLabel() ?: "Ativar microfone") })
        val shortcuts = GameMenuPanel.shortcuts(
            image=if(sessionSettings!=null) ({ liveSettings.showUpscaling(back) }) else null,
            audio=if(sessionSettings!=null) ({ liveSettings.showAudio(back) }) else null,
            gyro=if(sessionSettings!=null) ({ liveSettings.showGyro(back) }) else null,
            xbox=if(active && !screenOnly) ::pressXboxButton else null,
            statistics=::toggleStatistics,
            statisticsOptions={ com.xcloud.tclnative.ui.dashboard.StatisticsSettingsPanel(this,statisticsStore,::refreshStatisticsSettings,back).show() },
            recovery=if(reloadTransmission!=null) ({ showTransmissionRecovery(back) }) else null,
            hudToggle=if(touch) ({
                if (touchView.controlsVisible) {
                    if (currentTouchMode==TouchMode.NATIVE) disableOfficialTouch() else hideGameHud()
                } else enableGameHud()
            }) else null,
            hudVisible=touchView.controlsVisible,
            nativeTouch=if(active && supportsSessionNativeTouch()) ({ showSessionInput(back) }) else null,
            diagnostics={ showLiveDiagnostics(back) },
            network={
                networkWarningsEnabled = !networkWarningsEnabled
                shortcutSettings.networkWarnings = networkWarningsEnabled
                renderNetworkStatus()
                back()
            },
            networkWarningsEnabled=networkWarningsEnabled,
            networkDetails={ showNetworkDetails(back) },
            hud=if(touch) ({ showGameHudSettings(back) }) else null,
            resolution=if(active && client!=null) ({ showLiveResolution(generation, client, back) }) else null,
            bitrate=if(active && client!=null && reload!=null) ({
                SessionOptionsPanel.liveBitrate(this,client.maxBitrateKbps,back) { kbps ->
                    if(generation==playbackGeneration && webrtcClient===client && reloadTransmission===reload &&
                        transmissionRecovery?.phase==TransmissionRecoveryState.Phase.ACTIVE) reload(kbps)
                }
            }) else null,
            saveSession=if(active && transmissionReady && currentSession!=null && reload!=null) ({ confirmSaveSession(back) }) else null,
            controllerProfiles=if(active) ({ showControllerProfiles(back) }) else null,
            miniPlayer=if (active && transmissionReady && (supportsMiniPlayer() || currentSession != null && reload != null))
                ({ chooseMiniPlayer(generation, back) }) else null,
            orientation = if (active && supportsPortraitPlayback()) ({ showPlaybackOrientation(back) }) else null,
            capture = if (canCaptureGame()) ({ showImageCapture(back) }) else null,
            recording = if (canCaptureGame() || gameRecording != null) ConsoleAction(
                if (gameRecording == null) UiText.text("Gravação da partida") else UiText.text("Parar gravação")
            ) { showRecordingOptions(back) } else null,
            mouse=if(!active || sessionDesktopMode==DesktopInputMode.OFF) null else ({
                auxiliaryHandler.post { setDesktopCapture(!desktopCaptured) }
            })).let { items ->
                if (active && remotePlayReturn != null) {
                    val label = if (screenOnly) "Usar controle deste aparelho" else "Só tela · usar controle do Xbox"
                    listOf(GameMenuShortcut(GameShortcutId.REMOTE_INPUT, ConsoleGlyph.CONTROLLER, ConsoleAction(label) {
                        resetController()
                        screenOnly = !screenOnly
                        currentTouchMode = if (screenOnly) TouchMode.OFF else remoteTouchMode
                        touchView.configure(currentTouchMode, activeGame)
                        rumble.enabled = !screenOnly && playbackSettings.rumble
                        resumeAuxiliaryInput()
                    }, label)) + items
                } else if (active && nanoCloudConnectTest?.running(generation) == true) {
                    val id = GameShortcutId.NANO_TEST
                    listOf(GameMenuShortcut(id,ConsoleGlyph.NETWORK,ConsoleAction(id.label) { showNanoCloudConnect(back) })) + items
                } else items
            }
        touchView.setMenuCovered(barPosition != null)
        val remote = remotePlayReturn != null
        val remaining = activeSessionTime?.takeUnless { remote }?.let { time ->
            { time.remainingSeconds(android.os.SystemClock.elapsedRealtime()) }
        }
        val available = shortcuts.associateBy { it.id }
        val menuItems = shortcuts.map { it.id }.filterNot { it == GameShortcutId.NANO_TEST }
        val orderedShortcuts = listOfNotNull(available[GameShortcutId.NANO_TEST]) +
            shortcutSettings.menuOrder(menuItems).map(available::getValue)
        val slots = shortcutSettings.slots()
        fun editor() = GameShortcutEditor(this, shortcutSettings, back, menuItems).also { shortcutEditor = it }
        val directTv = device.television && sessionSettings?.tryDirectOutput == true
        val dialog = if (barPosition == null) {
            GameMenuPanel.show(this, orderedShortcuts, ::cancelPlayback, remote, remaining,
                slots, editShortcuts = { editor().show() }, directTv = directTv,
                coverVideo = directTv) { editor().showMenuOrder() }
                .also { menu ->
                    if (directTv) menu.addCleanup(surfaceRenderer.coverDirectVideo())
                    if (directTv) menu.guardDirectMenu(reportTracker?.directPerformance, export = {
                        exportDiagnostic(liveVideoDiagnostic(videoDiagnostics()).toString(2))
                    }) {
                        generation == playbackGeneration && activityVisible && gameMenuDialog === menu
                    }
                }
        } else {
            GameShortcutBar(this, orderedShortcuts, barPosition, displayCutout, ::cancelPlayback, back,
                slots, remote, remaining) { editor().show() }.also {
                toolbar = it
                it.show()
            }
        }
        gameMenuDialog=dialog
        controllerPath.menuOpened()
        dialog.setOnDismissListener {
            if(gameMenuDialog===dialog) {
                gameMenuDialog=null
                touchView.setMenuCovered(false)
                // TV focus and dismissal can arrive in either order.
                if (directTv && generation == playbackGeneration) reconcileDirectController()
                resumeAuxiliaryInput()
                if (directTv && activityVisible && generation == playbackGeneration) {
                    updateJoystickDispatch()
                    resynchronizeUsbInput()
                }
            }
        }
    }

    private fun showNetworkDetails(back: () -> Unit) {
        val panel = GameNetworkPanel(this, back, dataUsage = { showDataUsage { showNetworkDetails(back) } }) { showNetworkAnalysis(null, "", { showNetworkDetails(back) }) }
        panel.dialog.setNetworkCutout(displayCutout)
        networkPanel = panel
        panel.dialog.addCleanup { if (networkPanel === panel) networkPanel = null }
        renderNetworkStatus()
        panel.dialog.show()
    }

    private fun showNetworkAnalysis(session: XCloudSession?, requestedRegion: String, back: () -> Unit) {
        val live = session == null || activeGame != null
        val region = session?.regions?.firstOrNull { it.name == requestedRegion && requestedRegion.isNotBlank() }
            ?: session?.regions?.firstOrNull { it.baseUri.trimEnd('/') == session.baseUri.trimEnd('/') }
        val endpoint = region?.baseUri ?: session?.baseUri.orEmpty()
        val target = if (live) "WebRTC" else region?.name ?: "Xbox Cloud Gaming"
        val generation = playbackGeneration
        networkAnalysisDialog?.dismiss()
        NetworkAnalysisPanel(this, mainScope, NetworkSnapshot.read(this), target, live, runTest = { stage ->
            if (!live) networkAnalysis.measure(endpoint, stage)
            else {
                stage(NetworkAnalysisStage.SESSION)
                val epoch = transmissionRecovery?.epoch
                var previous = latestMetrics
                val samples = mutableListOf<StreamMetrics>()
                val started = android.os.SystemClock.elapsedRealtime()
                while (generation == playbackGeneration && epoch == transmissionRecovery?.epoch && transmissionReady &&
                    android.os.SystemClock.elapsedRealtime() - started < 10_000) {
                    val next = latestMetrics
                    if (next != null && next !== previous) { samples.add(next); previous = next }
                    delay(100)
                }
                summarizeLiveNetwork(samples, (android.os.SystemClock.elapsedRealtime() - started) / 1000.0)
            }
        }, opened = { dialog ->
            networkAnalysisDialog = dialog
            dialog.addCleanup { if (networkAnalysisDialog === dialog) networkAnalysisDialog = null }
        }, back = back).show()
    }

    private fun showRegionComparison(session: XCloudSession, title: String?, back: () -> Unit) {
        if (currentSession !== session || activeGame != null) {
            ConsoleDialogs.message(this, UiText.text("Comparar regiões"),
                UiText.text("Compare regiões no catálogo, com a transmissão encerrada."),
                listOf(ConsoleAction(UiText.text("Voltar"), back)), onCancel = back)
            return
        }
        networkAnalysisDialog?.dismiss()
        RegionComparisonPanel(this, mainScope, networkAnalysis, session.regions, history = {
            withContext(Dispatchers.IO) { reportStore.history() }
        }, apply = { region, preset ->
            if (currentSession === session) sessionOptionsStore(session).applyRegionSuggestion(title, region.name, preset)
            back()
        }, opened = { dialog ->
            networkAnalysisDialog = dialog
            dialog.addCleanup { if (networkAnalysisDialog === dialog) networkAnalysisDialog = null }
        }, back = back).show()
    }

    private fun showDataUsage(back: () -> Unit) {
        SessionDataPanel(this, sessionDataStore, { reportTracker?.transportBytes() }, {
            val previous = dataSettings.warningBytes
            dataSettings = sessionDataStore.read()
            if (previous != dataSettings.warningBytes) dataNoticeShown = false
            updateDataNetwork()
            reportTracker?.let(::checkDataWarning)
        }, back).show()
    }

    private fun currentFixedNetwork(): Network? = runCatching {
        val manager = connectivity ?: return null
        val network = manager.activeNetwork ?: return null
        network.takeIf { manager.getNetworkCapabilities(it).isFixedNetwork() && manager.activeNetwork == it }
    }.getOrNull()

    private fun allowedDataNetwork() = playbackNetwork.allowed()

    private fun syncStreamWifi(wifiHint: Boolean? = null) {
        val playing = activityResumed && gamePresentationActive && transmissionReady && !sessionSaved
        val wifi = playing && (wifiHint ?: runCatching {
            val manager = connectivity ?: return@runCatching false
            val network = manager.activeNetwork ?: return@runCatching false
            manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }.getOrDefault(false))
        streamWifi.update(playing, wifi)
    }

    private fun updateDataNetwork(wifiHint: Boolean? = null) {
        syncStreamWifi(wifiHint)
        val allowed = allowedDataNetwork()
        if (!allowed || (dataSettings.wifiOnly && webrtcClient?.fixedNetworkOnly == false && !holdingForFixedNetwork)) {
            fixedNetworkReturnShown = false
            restrictCurrentTransport?.invoke()
        } else if (holdingForFixedNetwork && !fixedNetworkReturnShown && allowed &&
            activityVisible && !sessionSaved && !isInPictureInPictureMode) {
            fixedNetworkReturnShown = true
            showTransmissionInterrupted()
        }
    }

    private fun checkDataWarning(tracker: SessionReportTracker) {
        val limit = dataSettings.warningBytes
        if (limit == 0L || dataNoticeShown || !activityVisible || sessionSaved) return
        if ((tracker.transportBytes() ?: return) >= limit) {
            dataNoticeShown = true
            Toast.makeText(this, UiText.text("O consumo desta sessão chegou a {0}.",
                UiText.nested(SessionReport.bytes(limit))), Toast.LENGTH_LONG).show()
        }
    }

    private fun canCaptureGame() = transmissionReady && !sessionSaved && activityVisible &&
        !portraitPip && !isInPictureInPictureMode && transmissionRecovery?.phase == TransmissionRecoveryState.Phase.ACTIVE

    private fun showImageCapture(back: () -> Unit) {
        if (!canCaptureGame()) return
        GameMediaPanel.image(this, ::takeGameImage, back)
    }

    private fun takeGameImage(original: Boolean) {
        if (!canCaptureGame() || screenshotJob?.isActive == true) return
        screenshotJob = mainScope.launch {
            var file: File? = null
            try {
                val bitmap = if (original) surfaceRenderer.captureOriginal() else surfaceRenderer.capturePresented()
                try {
                    withContext(Dispatchers.IO) {
                        val output = captureFile(this@MainActivity, video = false)
                        file = output
                        output.outputStream().use {
                            if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                                throw java.io.IOException("CAPTURE_PNG")
                        }
                    }
                } finally {
                    bitmap.recycle()
                }
                saveGameCapture(checkNotNull(file))
                file = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                captureFailed(UiText.text("Não foi possível capturar a imagem."))
            } finally {
                file?.delete()
            }
        }
    }

    private fun showRecordingOptions(back: () -> Unit) {
        if (gameRecording != null) {
            stopGameRecording()
            return
        }
        if (!canCaptureGame()) return
        if (sessionSettings?.tryDirectOutput == true) {
            captureFailed(UiText.text("Gravação disponível com o Renderizador Nativo."))
            back()
            return
        }
        GameMediaPanel.recording(this, webrtcClient?.canRecordPlayout == true, ::startGameRecording, back)
    }

    private fun startGameRecording() {
        if (!canCaptureGame() || gameRecording != null || sessionSettings?.tryDirectOutput == true) return
        beginGameRecording()
    }

    private fun beginGameRecording() {
        val audioClient = webrtcClient ?: return
        val sharedContext = surfaceRenderer.eglBase.eglBaseContext
        val stopped = CompletableDeferred<Unit>()
        val file = try {
            captureFile(this, video = true)
        } catch (_: Exception) {
            captureFailed(UiText.text("Não foi possível gravar a partida."))
            return
        }
        recordingClosed = stopped
        val audioEnabled = audioClient.canRecordPlayout
        val recording = GameRecording(file, sharedContext, surfaceRenderer.decodedCaptureSize, audioEnabled) { result ->
            stopped.complete(Unit)
            runOnUiThread {
                clearRecordingSources()
                gameRecording = null
                result.onSuccess {
                    val savedMessage = if (!it.audio && audioEnabled)
                        UiText.text("A gravação foi salva sem áudio.") else UiText.text("Gravação salva.")
                    saveGameCapture(it.file, savedMessage)
                }.onFailure {
                    captureFailed(UiText.text("Não foi possível gravar a partida."))
                }
            }
        }
        gameRecording = recording
        recordingAudioClient = audioClient
        audioClient.onRecordPlayout = recording::audio
        surfaceRenderer.recordingSink = recording
        recordingIndicator.base = android.os.SystemClock.elapsedRealtime()
        recordingIndicator.visibility = View.VISIBLE
        recordingIndicator.start()
    }

    private fun clearRecordingSources() {
        if (::surfaceRenderer.isInitialized) surfaceRenderer.recordingSink = null
        recordingAudioClient?.onRecordPlayout = null
        recordingAudioClient = null
        if (::recordingIndicator.isInitialized) {
            recordingIndicator.stop()
            recordingIndicator.visibility = View.GONE
        }
    }

    private fun stopGameRecording() {
        val recording = gameRecording ?: return
        clearRecordingSources()
        recording.stop()
    }

    private fun saveGameCapture(file: File, message: String = UiText.text("Imagem salva.")) {
        if (Build.VERSION.SDK_INT >= 29) {
            val app = applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                val saved = runCatching { publishCapture(app, file) }.isSuccess
                file.delete()
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, if (saved) message else UiText.text("Não foi possível salvar a captura."), Toast.LENGTH_SHORT).show()
                }
            }
        } else if (isDestroyed || isFinishing) {
            file.delete()
        } else {
            captureDocuments.addLast(file)
            offerCaptureDocument()
        }
    }

    private fun offerCaptureDocument() {
        if (!activityVisible || portraitPip || isInPictureInPictureMode || isFinishing || captureDocumentInFlight != null) return
        val file = captureDocuments.removeFirstOrNull() ?: return
        val request = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(captureMime(file)).putExtra(Intent.EXTRA_TITLE, file.name)
        captureDocumentInFlight = file
        try {
            startActivityForResult(request, REQUEST_CAPTURE_EXPORT)
        } catch (_: android.content.ActivityNotFoundException) {
            captureDocumentInFlight = null
            file.delete()
            captureFailed(UiText.text("Não foi possível salvar a captura."))
        }
    }

    private fun completeCaptureDocument(uri: Uri?) {
        val file = captureDocumentInFlight ?: return
        captureDocumentInFlight = null
        val app = applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (uri != null) copyCapture(app, file, uri)
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { captureFailed(UiText.text("Não foi possível salvar a captura.")) }
            } finally {
                file.delete()
            }
        }
        offerCaptureDocument()
    }

    private fun captureFailed(message: String) {
        if (activityVisible && !isDestroyed && !isFinishing) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun supportsMiniPlayer(): Boolean = Build.VERSION.SDK_INT >= 26 && !devicePlatform.television &&
        sessionSettings?.tryDirectOutput != true &&
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun chooseMiniPlayer(generation: Int, back: () -> Unit) {
        if (generation != playbackGeneration || sessionSaved || !transmissionReady) return
        if (currentSession == null || reloadTransmission == null) return openMiniPlayer()
        fun browse() {
            if (generation == playbackGeneration && !isInPictureInPictureMode) saveSession(live = true)
        }
        if (!supportsMiniPlayer()) return browse()
        ConsoleDialogs.menu(this, UiText.text("Miniplayer"), listOf(
            ConsoleAction(UiText.text("Catálogo")) { browse() },
            ConsoleAction("Android") { if (generation == playbackGeneration) openMiniPlayer() }
        ), back)
    }

    private fun openMiniPlayer() {
        if (Build.VERSION.SDK_INT < 26 || !supportsMiniPlayer() || !transmissionReady || sessionSaved ||
            isInPictureInPictureMode) return
        closeGameTools()
        val width = latestMetrics?.width ?: 0
        val height = latestMetrics?.height ?: 0
        val ratio = if (width > 0 && height > 0 && width.toDouble() / height in 0.5..2.39)
            Rational(width, height) else Rational(16, 9)
        val opened = runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(ratio).build()) }
            .getOrDefault(false)
        if (!opened) Toast.makeText(this, UiText.text("Miniplayer indisponível neste aparelho."), Toast.LENGTH_SHORT).show()
    }

    @android.annotation.TargetApi(26)
    override fun onPictureInPictureModeChanged(inMiniPlayer: Boolean, configuration: Configuration) {
        super.onPictureInPictureModeChanged(inMiniPlayer, configuration)
        portraitPip = inMiniPlayer
        if (inMiniPlayer) updatePortraitLayout() else setGamePresentation(gamePresentationActive)
        syncGameplayNotificationCondition(inMiniPlayer)
        if (!::touchView.isInitialized) return
        if (inMiniPlayer) {
            surfaceRenderer.suspendHighRateGeneration()
            stopGameRecording()
            miniPlayerSession = true
            closeGameTools()
            val recoveryDialog = videoRecoveryDialog as? com.xcloud.tclnative.ui.dashboard.ConsoleDialog
            if (recoveryDialog?.closeCancels == true) recoveryDialog.cancel() else videoRecoveryDialog?.dismiss()
            nativeTouchDialog?.dismiss()
            resetController()
            gyro.stop(); setDesktopCapture(false)
            microphoneJob?.cancel()
            webrtcClient?.setAudioForeground(false)
            rumble.enabled = false; rumble.stop()
            touchView.visibility = View.INVISIBLE
            networkIndicator.visibility = View.GONE
            hudTextView.visibility = View.GONE
            hideSessionTimeNotice()
            restoreVideoOutput()
        } else if (activeGame != null && !sessionSaved) {
            surfaceRenderer.requestLayout()
            touchView.visibility = View.VISIBLE
            webrtcClient?.setAudioForeground(activityVisible)
            rumble.enabled = !screenOnly && activityVisible && playbackSettings.rumble
            refreshPlayingDisplay()
            if (transmissionReady) resumeAuxiliaryInput()
        }
        updateJoystickDispatch()
        renderStatistics()
    }

    private fun closeGameTools() {
        liveResolutionDialog?.dismiss()
        hudLibraryPanel?.close()
        hudLibraryPanel = null
        pendingHudImport = null
        hideGuideTouchControls()
        shortcutEditor?.close(); shortcutEditor = null
        networkPanel?.dialog?.dismiss(); networkPanel = null
        networkAnalysisDialog?.dismiss()
        gameMenuDialog?.dismiss(); gameMenuDialog = null
        if (::touchView.isInitialized) touchView.setMenuCovered(false)
    }
    private fun videoDiagnostics()=ImmersiveWindow.diagnostics(window,rootLayout)+"\n"+surfaceRenderer.diagnostics()+"\n"+streamWifi.diagnostics()
    private fun liveVideoDiagnostic(video: String): JSONObject {
        val direct = reportTracker?.takeIf { it.directOutput }?.directPerformance?.snapshot()
        val received = latestMetrics
        val requested = sessionSettings?.resolution
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        return JSONObject().put("schema", 1).put("version", version).put("kind", "live-video")
            .put("requestedResolution", requested?.name)
            .put("receivedWidth", received?.width).put("receivedHeight", received?.height)
            .put("transportResolution", webrtcClient?.streamResolution?.name)
            .put("resolutionResult", liveResolutionAttempt?.result(android.os.SystemClock.elapsedRealtime(), received)?.name)
            .put("microphone", webrtcClient?.microphoneSnapshot()?.json())
            .put("renderer", video).put("samples", streamHistory.videoSamples())
            .put("timeline", reportTracker?.timeline?.snapshot()?.json())
            .put("nativeLatency", reportTracker?.imagePerformance?.latency?.snapshot()?.json())
            .put("directMinutes", direct?.let { org.json.JSONArray(it.map { row -> row.json() }) })
    }

    private fun showLiveDiagnostics(onBack: () -> Unit) {
        val session = listOfNotNull(controllerPath.buttonDiagnostics(), gyro.diagnostics(),
            playbackSignaling?.keepAliveDiagnostics(), webrtcClient?.inputDiagnostics(), webrtcClient?.iceDiagnostics(),
            transmissionRecovery?.diagnostics(), officialTouch?.diagnostics()).joinToString("\n")
        val video = videoDiagnostics()
        val diagnostic = liveVideoDiagnostic(video)
        showCopyableErrorDialog(UiText.text("Áudio e vídeo"),UiText.text("{0} {1} | Android {2} | {3}\n{4}\n{5}\n{6}\n{7}",UiText.nested(Build.MANUFACTURER),UiText.nested(Build.MODEL),UiText.nested(Build.VERSION.RELEASE),UiText.nested(Build.HARDWARE),UiText.nested(video),UiText.nested(playbackSignaling?.profileDiagnostics() ?: ""),UiText.nested(webrtcClient?.audioDiagnostics() ?: ""),UiText.nested(streamHistory.report()))+"\n"+session,onBack=onBack,
            export = { exportDiagnostic(diagnostic.toString(2)) })
    }
    private fun pressXboxButton() {
        controllerPath.xboxMenuRequested()
        if (xboxButtonJob?.isActive == true) return
        val client=webrtcClient ?: return
        val generation=playbackGeneration
        xboxButtonJob = mainScope.launch {
            val focused = withTimeoutOrNull(1500) {
                while (activityVisible && client === webrtcClient && generation == playbackGeneration) {
                    if (gameplayInputEnabled()) return@withTimeoutOrNull true
                    delay(20)
                }
                false
            } == true
            if (!focused) return@launch
            if (InputDeviceProfile.read(this@MainActivity).touchDevice && sessionDesktopMode!=DesktopInputMode.NATIVE) {
                gyro.stop()
                touchView.suspendGameplayTouch(true)
                guideTouchControls.show()
                networkIndicator.setCutout(displayCutout, guideTouchControls.cornerControlSize)
            }
            controllerPath.xboxMenuPulse()
            controllers.xboxButton(true)
            publishGamepad(0)
            try { delay(120) } finally {
                if (client === webrtcClient && generation == playbackGeneration) {
                    controllers.xboxButton(false)
                    client.updateGamepad(combinedInput(0),
                        auxiliary = currentTouchMode == TouchMode.NATIVE && controllers.sourceFor(0) == null)
                }
            }
        }
    }
    private fun hideGuideTouchControls() {
        if (!::guideTouchControls.isInitialized || !guideTouchControls.active) return
        guideTouchControls.hide()
        touchView.suspendGameplayTouch(false)
        networkIndicator.setCutout(displayCutout)
    }
    private fun enableGameHud(keepOfficial: Boolean = false): Boolean {
        if(transmissionRecovery?.phase!=TransmissionRecoveryState.Phase.ACTIVE) return false
        val game=activeGame ?: return false
        if (currentTouchMode == TouchMode.NATIVE) {
            touchView.releaseInputs()
            if (webrtcClient?.setNativeTouchEnabled(false) != true) {
                Toast.makeText(this,UiText.text("Aguarde a conexão dos controles para ativar o HUD."),Toast.LENGTH_LONG).show()
                return false
            }
        }
        if(currentTouchMode!=TouchMode.VIRTUAL) {
            resetController(); currentTouchMode=TouchMode.VIRTUAL
            touchView.configure(TouchMode.VIRTUAL,game,activeHudStore.read(game.titleId))
            rumble.enabled=playbackSettings.rumble
            resumeAuxiliaryInput()
        }
        if (!keepOfficial) disableOfficialTouch()
        touchView.revealControls()
        return true
    }
    private fun applyOfficialTouch(session: OfficialTouchSession): Boolean {
        if (officialTouch!==session || !transmissionReady || sessionSaved ||
            controlPanel.visibility!=View.GONE || transitionPanel.exiting ||
            transmissionRecovery?.phase!=TransmissionRecoveryState.Phase.ACTIVE) return false
        val layout = session.layout()
        if (layout==null) {
            touchView.installOfficialControls(null)
            return false
        }
        if (currentTouchMode == TouchMode.OFF && !enableGameHud(keepOfficial = true)) return false
        touchView.installOfficialControls(layout)
        return true
    }
    private fun useOfficialTouch() {
        val session = officialTouch ?: return
        val load = loadOfficialTouch ?: return
        session.selectManually()
        if (!session.loaded) {
            load()
            Toast.makeText(this,UiText.text("Carregando os controles oficiais do Xbox…"),Toast.LENGTH_SHORT).show()
        } else finishManualOfficialTouch(session)
    }
    private fun finishManualOfficialTouch(session: OfficialTouchSession) {
        if (!activityVisible || sessionSaved || transitionPanel.exiting ||
            transmissionRecovery?.phase!=TransmissionRecoveryState.Phase.ACTIVE) return
        if (applyOfficialTouch(session)) touchView.revealControls()
        else Toast.makeText(this,UiText.text("O layout oficial do Xbox está indisponível nesta partida."),Toast.LENGTH_SHORT).show()
    }
    private fun disableOfficialTouch() {
        officialTouch?.disable()
        touchView.installOfficialControls(null)
    }
    private fun hideGameHud() {
        val game=activeGame ?: return
        disableOfficialTouch()
        resetController();currentTouchMode=TouchMode.OFF
        touchView.configure(TouchMode.OFF,game);rumble.enabled=playbackSettings.rumble
        resumeAuxiliaryInput()
    }
    private fun enableNativeTouch(): Boolean {
        val game=activeGame ?: return false
        val client=webrtcClient ?: return false
        if(!client.canUseNativeTouch() || transmissionRecovery?.phase!=TransmissionRecoveryState.Phase.ACTIVE) return false
        if(!client.setNativeTouchEnabled(true)) {
            Toast.makeText(this,UiText.text("Aguarde a conexão dos controles para mudar o modo de toque."),Toast.LENGTH_LONG).show()
            return false
        }
        resetController()
        disableOfficialTouch()
        // Release only the app's virtual pad; a real controller keeps its source and slot.
        if(controllers.sourceFor(0)==null) client.removeGamepad(0)
        currentTouchMode=TouchMode.NATIVE
        touchView.configure(TouchMode.NATIVE,game,activeHudStore.read(game.titleId))
        rumble.enabled=playbackSettings.rumble
        resumeAuxiliaryInput();return true
    }
    private fun supportsSessionNativeTouch(): Boolean = activeGame?.let { game ->
        remotePlayReturn==null && sessionDesktopMode==DesktopInputMode.OFF &&
            InputDeviceProfile.read(this, devicePlatform).touchDevice && DeviceInputPolicy.supportsNativeTouch(game)
    } == true

    private fun showSessionInput(back: () -> Unit) {
        val game = activeGame ?: return
        if (!supportsSessionNativeTouch()) return
        val preference = activeHudStore.preferredTouchMode(game.titleId)
        val preferred = preference == TouchMode.NATIVE
        val virtualPreferred = preference == TouchMode.VIRTUAL
        val nativeActive = currentTouchMode==TouchMode.NATIVE
        val canSwitch = webrtcClient?.canUseNativeTouch()==true && !controllers.reservesPlayerOne
        val state = if (preferred) UiText.text("Ativado") else UiText.text("Desativado")
        com.xcloud.tclnative.ui.dashboard.ConsoleDialog(this,UiText.text("Toque nativo e controle")).apply {
            body.addView(text(if (canSwitch) UiText.text("A combinação depende do jogo.")
                else UiText.text("Vale na próxima partida."),20))
            if (canSwitch) {
                if (nativeActive) addMenuItem(UiText.text("Usar apenas controle nesta partida")) { disableSessionNativeTouch() }
                else addMenuItem(UiText.text("Usar toque nativo e controle nesta partida")) { enableNativeTouch() }
            }
            if(currentTouchMode!=TouchMode.VIRTUAL) {
                addMenuItem(UiText.text("Usar controle virtual nesta partida")) { enableGameHud() }
            }
            addMenuItem(UiText.text("Iniciar este jogo com toque e controle: {0}", UiText.nested(state))) {
                hudStore.setTouchPreference(game.titleId,if(preferred) TouchMode.AUTO else TouchMode.NATIVE)
                showSessionInput(back)
            }
            addMenuItem((if(virtualPreferred) "✓  " else "")+UiText.text("Iniciar este jogo com controle virtual")) {
                hudStore.setTouchPreference(game.titleId,if(virtualPreferred) TouchMode.AUTO else TouchMode.VIRTUAL)
                showSessionInput(back)
            }
            addAction(UiText.text("Voltar"),back)
            setOnCancelListener { back() }
            show()
        }
    }
    private fun disableSessionNativeTouch() {
        if (transmissionRecovery?.phase!=TransmissionRecoveryState.Phase.ACTIVE || currentTouchMode!=TouchMode.NATIVE) return
        touchView.releaseInputs()
        if (webrtcClient?.setNativeTouchEnabled(false)==true) hideGameHud()
        else Toast.makeText(this,UiText.text("Aguarde a conexão dos controles para mudar o modo de toque."),Toast.LENGTH_LONG).show()
    }
    private fun showGameHudSettings(onBack: () -> Unit=::showGameMenu) {
        val game=activeGame ?: return
        val playbackAttempt = playbackGeneration
        com.xcloud.tclnative.ui.dashboard.GameHudPanel(this,game,activeHudStore,
            changed={ touchView.applyHud(it) },edit={ if(enableGameHud()) touchView.beginEditing() },
            hide=::hideGameHud,
            page={ if(enableGameHud()) touchView.showPage(it) },
            activate=if(currentTouchMode==TouchMode.VIRTUAL && !touchView.usingOfficialControls) null
                else ({ if(enableGameHud()) showGameHudSettings(onBack) }),
            nativeTouch=if(currentTouchMode==TouchMode.NATIVE || webrtcClient?.canUseNativeTouch()!=true) null else ({ enableNativeTouch() }),
            officialTouch=officialTouch?.let { ::useOfficialTouch },back=onBack,
            editOfficial = if (touchView.canEditOfficialHud) touchView::beginOfficialEditing else null,
            library = { back -> showHudLibrary(game, back) },
            writeHud = { operation, complete ->
                persistHud(operation) { settings ->
                    if (activityVisible && activeGame === game && hasPlaybackBehindPanels() &&
                        playbackAttempt == playbackGeneration) complete(settings)
                }
            }).show()
    }

    private fun showHudLibrary(game: GameTitle, back: () -> Unit) {
        val generation = playbackGeneration
        hudLibraryPanel?.close()
        lateinit var panel: GameHudLibraryPanel
        fun current() = hudLibraryPanel === panel && activeGame === game && playbackGeneration == generation
        panel = GameHudLibraryPanel(this, game, activeHudStore, touchView.hudAspect,
            write = { operation, completed ->
                if (current()) persistHud({ operation(); true }) { saved ->
                    if (current() && activityVisible) completed(saved == true)
                }
            },
            applied = { settings ->
                if (current() && enableGameHud()) touchView.applyHud(settings)
            },
            importFile = ::importHudDocument,
            exportFile = ::exportHudDocument,
            back = {
                if (current()) {
                    hudLibraryPanel = null
                    panel.close()
                    back()
                }
            })
        hudLibraryPanel = panel
        panel.show()
    }

    private fun exportHudDocument(payload: String) {
        if (pendingHudExport != null || pendingHudImport != null) return
        val request = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json").putExtra(Intent.EXTRA_TITLE, "xcloud-hud.json")
        pendingHudExport = payload
        try {
            startActivityForResult(request, REQUEST_HUD_EXPORT)
        } catch (_: android.content.ActivityNotFoundException) {
            pendingHudExport = null
            val clipboard = getSystemService(ClipboardManager::class.java) ?: return
            clipboard.setPrimaryClip(ClipData.newPlainText(UiText.text("Exportar HUD"), payload))
            Toast.makeText(this, UiText.text("HUD copiado para a área de transferência."), Toast.LENGTH_SHORT).show()
        }
    }

    private fun importHudDocument(ready: (String) -> Unit) {
        if (pendingHudExport != null || pendingHudImport != null) return
        val request = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        pendingHudImport = ready
        try {
            startActivityForResult(request, REQUEST_HUD_IMPORT)
        } catch (_: android.content.ActivityNotFoundException) {
            pendingHudImport = null
            val clipboard = getSystemService(ClipboardManager::class.java)
            ready(clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty())
        }
    }

    private fun completeHudDocument(request: Int, uri: Uri?) {
        val export = if (request == REQUEST_HUD_EXPORT) pendingHudExport.also { pendingHudExport = null } else null
        val import = if (request == REQUEST_HUD_IMPORT) pendingHudImport.also { pendingHudImport = null } else null
        if (uri == null || export == null && import == null) return
        mainScope.launch {
            try {
                val content = withContext(Dispatchers.IO) {
                    if (export != null) {
                        val stream = contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException()
                        stream.bufferedWriter(Charsets.UTF_8).use { it.write(export) }
                        ""
                    } else {
                        val stream = contentResolver.openInputStream(uri) ?: throw java.io.IOException()
                        stream.use {
                            val buffer = ByteArray(MAX_DOCUMENT_BYTES + 1)
                            var size = 0
                            while (size < buffer.size) {
                                val read = it.read(buffer, size, buffer.size - size)
                                if (read <= 0) break
                                size += read
                            }
                            if (size > MAX_DOCUMENT_BYTES) "" else String(buffer, 0, size, Charsets.UTF_8)
                        }
                    }
                }
                import?.invoke(content)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(this@MainActivity, UiText.text("Não foi possível acessar o arquivo de HUD."), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun <T : Any> persistHud(write: () -> T, complete: (T?) -> Unit) {
        mainScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val saved = try {
                hudStore.persist(write)
            } catch (error: java.io.IOException) {
                if (activityVisible) Toast.makeText(this@MainActivity, error.message, Toast.LENGTH_LONG).show()
                null
            }
            complete(saved)
        }
    }
    private fun chooseLaunchMode(signaling: XCloudSignalingClient,game: GameTitle) {
        if (currentSignaling !== signaling) return
        val saved = activeGame
        if (!sessionSaved || saved == null) {
            launchCloudGame(signaling, game)
        } else if (remotePlayReturn == null && saved.titleId == game.titleId) {
            resumeSavedSession()
        } else {
            val generation = playbackGeneration
            ConsoleDialogs.message(this, UiText.text("Trocar de jogo"),
                UiText.text("Encerrar a sessão atual e abrir {0}?", UiText.nested(game.name)),
                listOf(ConsoleAction(UiText.text("Cancelar")) {}, ConsoleAction(UiText.text("Jogar na nuvem")) {
                    if (generation == playbackGeneration && sessionSaved && currentSignaling === signaling && activityVisible)
                        launchCloudGame(signaling, game)
                }))
        }
    }

    private fun confirmSaveSession(onBack: () -> Unit) {
        val generation = playbackGeneration
        ConsoleDialogs.message(this, UiText.text("Salvar sessão"),
            UiText.text("O jogo pode continuar no Xbox enquanto você navega. Retome antes que o serviço encerre a sessão."),
            listOf(ConsoleAction(UiText.text("Cancelar"), onBack), ConsoleAction(UiText.text("Salvar sessão")) {
                if (generation == playbackGeneration) saveSession()
            }), onCancel = onBack)
    }

    private fun showSavedSessionButton(view: GameDashboardView) {
        view.setSavedSession(if (sessionSaved) ::resumeSavedSession else null)
    }

    private fun saveSession(live: Boolean = false) {
        val account = currentSession ?: return
        val client = webrtcClient ?: return
        if (!activityVisible || sessionSaved || !transmissionReady || reloadTransmission == null ||
            transmissionRecovery?.phase != TransmissionRecoveryState.Phase.ACTIVE) return
        sessionSaved = true
        stopGameRecording()
        setGamePresentation(false)
        hideSessionTimeNotice()
        closeGameTools()
        videoRecoveryDialog?.dismiss()
        nativeTouchDialog?.dismiss()
        joystickDispatch.request(false)
        resetController()
        microphoneJob?.cancel()
        pendingMicrophoneGeneration = null
        client.setAudioForeground(false)
        client.suppressGameAudio(true)
        reportTracker?.setVisible(false)
        touchView.visibility = View.INVISIBLE
        if (live && surfaceRenderer.parent === rootLayout) {
            CatalogMiniPlayer(rootLayout, surfaceRenderer, UiText.text("Retomar partida"), ::resumeSavedSession)
        } else surfaceRenderer.visibility = View.INVISIBLE
        hudTextView.visibility = View.GONE
        renderStatistics()
        restoreVideoOutput()
        catalogWork.resume()
        val view = dashboard
        if (view == null) renderGameDashboard(account, currentGames)
        else {
            view.setGames(currentGames)
            view.resumeArtwork()
            showSavedSessionButton(view)
            controlPanel.visibility = View.VISIBLE
            revealDashboard(view)
        }
    }

    private fun clearSavedSession() {
        if (!sessionSaved) return
        rootLayout.miniPlayer?.close()
        sessionSaved = false
        dashboard?.setSavedSession(null)
        surfaceRenderer.visibility = View.VISIBLE
    }

    private fun receivedResolution(): String {
        val sample = latestMetrics
        val size = if (sample?.width != null && sample.height != null) "${sample.width}×${sample.height}" else "—"
        return UiText.text("Resolução recebida") + " · " + size
    }

    private fun showLiveResolution(generation: Int, client: XCloudWebRtcClient, back: () -> Unit) {
        val current = sessionSettings ?: return
        fun active() = generation == playbackGeneration && client === webrtcClient && !sessionSaved &&
            transmissionRecovery?.phase == TransmissionRecoveryState.Phase.ACTIVE
        if (!active()) return
        fun resolutionResult() = liveResolutionAttempt?.result(android.os.SystemClock.elapsedRealtime(), latestMetrics)
        fun status() = listOfNotNull(receivedResolution(), when (resolutionResult()) {
            LiveResolutionAttempt.Result.WAITING -> UiText.text("Pedido enviado. Aguardando novos quadros do Xbox…")
            LiveResolutionAttempt.Result.RECEIVED -> UiText.text("O vídeo chegou na resolução pedida.")
            LiveResolutionAttempt.Result.SIZE_ALREADY_MATCHED ->
                UiText.text("O vídeo já estava nessa resolução. A qualidade HQ não é confirmada pelas dimensões.")
            LiveResolutionAttempt.Result.DIFFERENT_SIZE -> UiText.text("O Xbox continua enviando outra resolução.")
            LiveResolutionAttempt.Result.NO_VIDEO_SAMPLE -> UiText.text("Sem amostra de vídeo para confirmar o pedido.")
            null -> null
        }).joinToString("\n")
        fun canRenegotiate() = resolutionResult() == LiveResolutionAttempt.Result.DIFFERENT_SIZE &&
            reloadTransmission != null && liveResolutionAttempt?.renegotiated != true
        val dialog = LiveResolutionPanel.show(this, current, remotePlayReturn != null, ::active, ::status, back,
            renegotiate = { reloadTransmission?.invoke(null) }, canRenegotiate = ::canRenegotiate) { option ->
            if (client.requestResolution(option)) {
                recordResolutionRequest(option)
                sessionSettings = sessionSettings?.copy(resolution = option)
                sessionOptionsSnapshot = sessionOptionsSnapshot?.copy(resolution = option)
                pendingResumeResolution = null
            } else Toast.makeText(this, UiText.text("Não foi possível solicitar a nova resolução."), Toast.LENGTH_SHORT).show()
            showLiveResolution(generation, client, back)
        }
        liveResolutionDialog = dialog
        dialog.addCleanup { if (liveResolutionDialog === dialog) liveResolutionDialog = null }
    }

    private fun recordResolutionRequest(option: StreamResolution, renegotiated: Boolean = false) {
        val prior = latestMetrics?.let { sample ->
            if (sample.width != null && sample.height != null) sample.width to sample.height else null
        }
        liveResolutionAttempt = LiveResolutionAttempt(option, android.os.SystemClock.elapsedRealtime(), prior, renegotiated)
    }

    private fun applySavedResolution() {
        val requested = pendingResumeResolution ?: return
        if (webrtcClient?.requestResolution(requested) == true) {
            recordResolutionRequest(requested)
            sessionSettings = sessionSettings?.copy(resolution = requested)
            pendingResumeResolution = null
        } else {
            Toast.makeText(this, UiText.text("Não foi possível solicitar a nova resolução."), Toast.LENGTH_SHORT).show()
        }
    }

    private fun resumeSavedSession() {
        if (!sessionSaved || !activityVisible) return
        val game = activeGame ?: return
        val settings = sessionSettings ?: return
        val phase = transmissionRecovery?.phase ?: return
        if (phase != TransmissionRecoveryState.Phase.ACTIVE && phase != TransmissionRecoveryState.Phase.WAITING_RETRY) return
        val configured = settingsStore.read()
        val video = PlaybackLaunchPlan.resumedVideo(sessionImage(configured), settings, sessionOptionsSnapshot, remotePlayReturn != null)
        pendingResumeResolution = video.resolution.takeUnless { it == settings.resolution }
        controlPanel.visibility = View.GONE
        dashboard?.closeServiceMenu()
        dashboard?.pauseArtwork()
        catalogWork.pause()
        clearSavedSession()
        videoVisibilityEpoch++
        playbackSettings = configured
        sessionSettings = settings.withGyroSettings(configured)
        setGamePresentation(true)
        applyLiveVideo(video)
        surfaceRenderer.nativeUpscaling = video.nativeUpscaling
        configureVideoOutput(settings.copy(nativeUpscaling = video.nativeUpscaling, fsr = video.fsr,
            matchDisplayMode = video.matchDisplayMode), playing = true)
        reportTracker?.setVisible(true)
        if (phase == TransmissionRecoveryState.Phase.WAITING_RETRY) {
            reloadTransmission?.invoke(null)
            return
        }
        applySavedResolution()
        touchView.visibility = View.VISIBLE
        touchView.configure(currentTouchMode, game, activeHudStore.read(game.titleId))
        officialTouch?.let(::applyOfficialTouch)
        webrtcClient?.let { client ->
            client.setAudioForeground(true)
            client.suppressGameAudio(false)
            client.resumeAudio()
            client.requestVideoKeyframe()
        }
        rumble.enabled = !screenOnly && settings.rumble
        updateJoystickDispatch()
        resumeAuxiliaryInput()
        resynchronizeUsbInput()
        renderStatistics()
    }

    private suspend fun loadXboxFriends(account: XCloudSession): List<com.xcloud.tclnative.catalog.XboxFriend> {
        check(currentSession === account)
        val authorization = authenticator.loadXboxSocialAuthorization().getOrThrow()
        check(currentSession === account)
        val snapshot = com.xcloud.tclnative.catalog.XboxFriendsService().load(authorization, UiText.locale.toLanguageTag())
        check(currentSession === account)
        return snapshot
    }

    private fun showFriends(onBack: () -> Unit) {
        val account=currentSession ?: return
        friendsPanel?.close()
        val valid={ currentSession===account && activityVisible && !isFinishing && !isDestroyed }
        friendsPanel=com.xcloud.tclnative.ui.dashboard.FriendsPanel(this,mainScope,
            load={ loadXboxFriends(account) },games={ currentGames },valid=valid,play={ game ->
                fun launch() { if(valid()) currentSignaling?.let { chooseLaunchMode(it,game) } }
                if(activeGame!=null && !sessionSaved) ConsoleDialogs.message(this,UiText.text("Abrir jogo na nuvem"),
                    UiText.text("A partida atual será encerrada para abrir {0} na sua própria sessão.",UiText.nested(game.name)),listOf(
                        ConsoleAction(UiText.text("Continuar")) { launch() },
                        ConsoleAction(UiText.text("Voltar")) { showFriends(onBack) }),onCancel={ showFriends(onBack) })
                else launch()
            },back=onBack).also { it.show() }
    }

    private fun openAccountPage(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: android.content.ActivityNotFoundException) {
            ConsoleDialogs.message(this,UiText.text("Acesse pelo celular"),url)
        }
    }

    private fun showHoursPurchase(back: () -> Unit) {
        val url = streamingHoursPurchaseUrl(UiText.locale, dashboard?.profileSnapshot()?.subscription)
        val title = UiText.text("Comprar horas de jogo")
        val dialog = com.xcloud.tclnative.ui.dashboard.ConsoleDialog(this, title)
        dialog.body.addView(dialog.text(UiText.text("Entre na página oficial com a mesma conta Xbox usada no app."), 20))
        if (InputDeviceProfile.read(this).television) {
            val qr = android.widget.ImageView(this).apply {
                setImageBitmap(authenticator.generateQrCodeBitmap(url))
                contentDescription = title
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.WHITE)
                val padding = dialog.px(12)
                setPadding(padding, padding, padding, padding)
            }
            dialog.body.addView(qr, LinearLayout.LayoutParams(dialog.px(220), dialog.px(220)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dialog.px(16)
            })
        }
        dialog.addAction(UiText.text("Abrir página de compra")) {
            playtimeCheckedAt = null
            openAccountPage(url)
        }
        dialog.addAction(UiText.text("Voltar"), back)
        dialog.setOnCancelListener { back() }
        dialog.show()
    }

    private fun restoreDashboard(reopenRemote: Boolean = true) {
        setGamePresentation(false)
        hideSessionTimeNotice()
        joystickDispatch.request(false)
        restoreVideoOutput()
        catalogWork.resume()
        val remoteReturn = remotePlayReturn
        remotePlayReturn = null
        if(dashboard==null) {
            if (remoteReturn != null) {
                transitionPanel.dismiss()
                controlPanel.visibility = View.VISIBLE
                if (reopenRemote) remoteReturn()
            } else currentSession?.let { renderGameDashboard(it,currentGames) }
            return
        }
        dashboard?.setGames(currentGames)
        dashboard?.resumeArtwork()
        controlPanel.visibility = View.VISIBLE
        dashboard?.let { view ->
            hudTextView.visibility=View.GONE; revealDashboard(view)
            refreshCloudPlaytime(view,force=true)
            val signaling=currentSignaling; val library=gameLibrary
            if(signaling!=null && library!=null) refreshCloudHistory(view,signaling,library)
        }
        if (reopenRemote) remoteReturn?.invoke()
    }
    private fun revealDashboard(view: GameDashboardView) {
        view.doOnPreDraw {
            if(dashboard===view && (activeGame==null || sessionSaved) && controlPanel.visibility==View.VISIBLE) {
                startupArtJob?.cancel(); startupArtJob=null
                transitionPanel.dismiss()
                if (!view.focusSavedSession()) view.restoreFocus(refreshCatalog=false)
                showPendingReport()
            }
        }
    }
    private fun showCatalogReturn(game: GameTitle?,wasPlaying: Boolean) {
        stopGameRecording()
        setGamePresentation(false)
        startupArtJob?.cancel(); startupArtJob=null
        closeGameTools()
        networkQuality.reset()
        networkIndicator.visibility = View.GONE
        val fresh=currentGames.firstOrNull { it.titleId==game?.titleId } ?: game
        if (remotePlayReturn != null) transitionPanel.showRemotePlayExit(fresh)
        else transitionPanel.showExit(fresh,wasPlaying)
        controlPanel.visibility=View.GONE; hudTextView.visibility=View.GONE
    }
    private suspend fun allowTransitionFrame() {
        if(!activityVisible || !transitionPanel.isAttachedToWindow || !transitionPanel.exiting) return
        // Let the branded screen paint before native decoder/surface cleanup can block the UI.
        withTimeoutOrNull(100) {
            suspendCancellableCoroutine<Unit> { waiting ->
                transitionPanel.postOnAnimation { transitionPanel.post { if(waiting.isActive) waiting.resume(Unit) } }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (usbDirect.ownsAndroid(event.deviceId)) return true
        return AppControllerWindows.triggers(this).dispatch(event, ::hasWindowFocus, ::dispatchDigitalTrigger, ::dispatchGameOrMenuKey)
    }

    private fun dispatchDigitalTrigger(event: KeyEvent, device: InputDevice, side: TriggerSide) {
        if (!gameplayInputEnabled()) return
        val down = event.action == KeyEvent.ACTION_DOWN && !event.isCanceled
        val eventNs = eventTimeNs(event.eventTime, true)
        val slot = controllerSlot(device.id, device.sources, confirmedGamepad = true, register = down) ?: return
        if (controllers.updateAndroidTrigger(slot, device.id, side, down)) {
            if (down) touchView.physicalInput(controllers.physical(slot))
            publishGamepad(slot, eventNs = eventNs, inputDevice = device)
        }
    }

    private fun dispatchGameOrMenuKey(event: KeyEvent): Boolean {
        if (holdToTalk && event.keyCode == KeyEvent.KEYCODE_F9 && (talking || gameplayInputEnabled())) {
            if (event.repeatCount == 0) pressTalk(event.action == KeyEvent.ACTION_DOWN && !event.isCanceled)
            return true
        }
        if (activeGame!=null && event.keyCode==KeyEvent.KEYCODE_BUTTON_MODE && event.repeatCount==0 &&
            event.action in setOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)) {
            controllerPath.xboxHardware(event.action==KeyEvent.ACTION_DOWN)
        }
        if(sessionDesktopMode!=DesktopInputMode.OFF && gameplayInputEnabled() &&
            event.device?.keyboardType==InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
            if(event.keyCode==KeyEvent.KEYCODE_F7) {
                if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) showGameMenu()
                return true
            }
            if(event.keyCode==KeyEvent.KEYCODE_F8) {
                if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) setDesktopCapture(!desktopCaptured)
                return true
            }
            if(desktopCaptured && event.action in setOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)) {
                val down=event.action==KeyEvent.ACTION_DOWN
                if(sessionDesktopMode==DesktopInputMode.NATIVE) {
                    val code=DesktopKeys.windowsKey(event.keyCode)
                    if(code!=null) { if(event.repeatCount==0) webrtcClient?.desktopKey(NativeKey(code,down));return true }
                } else if(desktopGamepad.key(event.keyCode,down)) { publishGamepad(0);return true }
            }
        }
        if (gameplayInputEnabled() && dispatchGameplayButton(event)) return true
        if (canOpenRecoveryMenu() && dispatchRecoveryMenuButton(event)) return true
        if(transitionPanel.visibility==View.VISIBLE && event.keyCode in setOf(KeyEvent.KEYCODE_BACK,KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if(!transitionPanel.exiting && event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0 &&
                event.keyCode in setOf(KeyEvent.KEYCODE_BACK,KeyEvent.KEYCODE_BUTTON_B)) showExitDialog()
            return true
        }
        if (queuePanel.visibility == View.VISIBLE) {
            val key = event.keyCode
            if (key in setOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK)) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    if (key == KeyEvent.KEYCODE_BUTTON_B || key == KeyEvent.KEYCODE_BACK) cancelPlayback()
                    else queuePanel.cancelFromController()
                }
                return true
            }
        }
        val login = loginView
        if (login != null && controlPanel.visibility == View.VISIBLE && login.handleKey(event)) return true
        val view = dashboard
        if (view != null && controlPanel.visibility == View.VISIBLE && queuePanel.visibility != View.VISIBLE) {
            if(event.deviceId>=0 && event.deviceId!=preferredControllerId && event.action==KeyEvent.ACTION_DOWN &&
                AndroidGamepadPolicy.supportsGamepad(event.source) &&
                (!televisionInput || AndroidGamepadPolicy.confirmsGamepad(event))) preferredControllerId=event.deviceId
            if (view.handleKey(event)) return true
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) view.back()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun launchCloudGame(signaling: XCloudSignalingClient, game: GameTitle,
                                touchChoice: TouchMode? = null, fromShortcut: Boolean = false) {
        if (accountSwitchJob?.isActive == true) return
        dashboard?.closeServiceMenu()
        remotePlayPanel?.let { panel -> remotePlayPanel = null; panel.dialog.dismiss() }
        remotePlayReturn = null
        launchPlayback(signaling, game, if (fromShortcut) PlaybackOrigin.SHORTCUT else PlaybackOrigin.CATALOG, touchChoice)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun launchPlayback(signaling: XCloudSignalingClient, game: GameTitle, origin: PlaybackOrigin,
                               touchChoice: TouchMode? = null, remoteConsole: RemoteConsole? = null,
                               remoteProfiles: RemotePlayProfileStore? = null) {
        if (!allowedDataNetwork()) {
            Toast.makeText(this, UiText.text("Conecte-se ao Wi-Fi ou Ethernet para jogar."), Toast.LENGTH_LONG).show()
            return
        }
        stopGameRecording()
        setGamePresentation(false)
        dataNoticeShown = false
        holdingForFixedNetwork = false
        fixedNetworkReturnShown = false
        hideSessionTimeNotice()
        clearSavedSession()
        pendingResumeResolution = null
        val remote = remoteConsole != null
        val nanoTest = nanoCloudConnectTest?.takeIf { it.armed && !remote }
        val returnToConsoleList = remotePlayReturn
        shortcutSwitchDialog?.dismiss()
        closeGameTools()
        networkQuality.reset()
        friendsPanel?.close();friendsPanel=null
        playtimeJob?.cancel();playtimeJob=null
        recentHistoryJob?.cancel(); recentHistoryJob=null
        catalogReturnJob?.cancel(); catalogReturnJob=null
        startupArtJob?.cancel(); startupArtJob=null
        transitionPanel.dismiss(); pendingAutomaticReport=null
        val titleId = game.titleId
        val gameName = if (remote) "Remote Play" else game.name
        activeGame = game
        microphoneJob?.cancel();pendingMicrophoneGeneration=null
        val storedOptions = currentSession?.let { sessionOptionsStore(it).read(if (remote) null else titleId) } ?: SessionOptions()
        val launchHudStore = if (playbackSettings.portraitPlayback && supportsPortraitPlayback()) portraitHudStore else hudStore
        val savedTouchPreference = if (remote || touchChoice != null) TouchMode.AUTO else launchHudStore.preferredTouchMode(titleId)
        val inputDevice = InputDeviceProfile.read(this, devicePlatform)
        val compatibilityKey = remote to (remoteConsole?.serverId ?: titleId)
        val playbackBase = if (nextCompatibilityTitle == compatibilityKey) {
            nextCompatibilityTitle = null
            playbackSettings.forCompatibilityLaunch()
        } else playbackSettings
        gameControllerPrefix = currentSession?.takeUnless { remote }?.let { controllerProfiles.gamePrefix(it.libraryAccountId, titleId) }
        val consoleProfile = remoteConsole?.let { remoteProfiles?.read(it.serverId) } ?: RemotePlayProfile()
        previewComparison = null
        sessionImages = if (remote) remoteImageSettings else currentSession?.let {
            GameImageSettings(this, it.libraryAccountId, titleId, settingsStore)
        }
        val plan = PlaybackLaunchPlan.resolve(sessionImage(playbackBase), storedOptions, game, inputDevice, remote,
            touchChoice, savedTouchPreference, consoleProfile, windowed = isInMultiWindowMode || isInPictureInPictureMode)
        if (plan.directWindowFallback) {
            Toast.makeText(this, UiText.text("Em janela, esta partida usa o Renderizador Nativo. A Saída direta requer tela cheia."),
                Toast.LENGTH_LONG).show()
        }
        screenOnly = remote && consoleProfile.screenOnly
        remoteTouchMode = if (inputDevice.touchDevice && playbackSettings.touchMode != TouchMode.OFF) TouchMode.VIRTUAL else TouchMode.OFF
        val sessionOptions = plan.options
        val settings = plan.settings
        sessionSettings = settings
        sessionOptionsSnapshot = sessionOptions
        sessionDesktopMode = plan.desktopMode
        if (plan.nativeDesktopUnavailable) {
            Toast.makeText(this,UiText.text("Este jogo não anunciou mouse e teclado nativos. Use emulação ou controle."),Toast.LENGTH_LONG).show()
        }
        joystickDispatch.request(false)
        immediateJoystickForSession=settings.videoMode.lowLatency
        val compatible=settings.videoMode==VideoMode.COMPATIBILITY
        val canOfferCompatibility = !compatible || settings.videoCodec != VideoCodecMode.H264_BASELINE
        reportTracker?.finish(android.os.SystemClock.elapsedRealtime(),SessionEnd.REPLACED,webrtcClient?.currentInputMetrics())
        joystickDispatch.beginSession()
        touchView.beginSession()
        touchView.immediateNativeDispatch=settings.videoMode.lowLatency
        postSessionDialog?.dismiss()
        startupFailureDialog?.dismiss()
        val tracker=SessionReportTracker(gameName,UiText.text("{0} {1} • Android {2}",UiText.nested(Build.MANUFACTURER),UiText.nested(Build.MODEL),UiText.nested(Build.VERSION.RELEASE)),
            UiText.text("{0} • {1} • {2}",UiText.nested(settings.resolution.label),UiText.nested(settings.videoMode.label),UiText.nested(settings.videoCodec.label)),settings.displayCadence)
        tracker.setVisible(activityVisible); reportTracker=tracker
        tracker.directOutput = settings.tryDirectOutput
        if (televisionInput) tracker.imagePerformance.latency = NativeLatencyTrace()
        streamHistory.clear()
        catalogWork.pause()
        dashboard?.pauseArtwork()
        val touchMode = plan.touchMode
        val official = if (plan.offersOfficialTouch) OfficialTouchSession(plan.startsWithOfficialTouch,
            preserveManualLayoutOnHide = touchMode == TouchMode.NATIVE && MinecraftDungeonsTouchLayout.appliesTo(game)) else null
        currentTouchMode=TouchMode.OFF
        touchView.configure(TouchMode.OFF)
        statistics.beginSession();transmissionReady=false;latestMetrics=null;latestInput=InputMetrics()
        liveResolutionAttempt = null
        recoverImage=null;reloadTransmission=null;sessionCompatibility=null
        refreshStatisticsSettings()
        playback.start(origin, signaling, prepare = {
            officialTouch = official
            loadOfficialTouch = null
            controlPanel.visibility = View.GONE
            hudTextView.visibility = View.GONE
            beginLoading(game, remote)
            hudTextView.text = "PLAY: Solicitando sessão para [$gameName]. Voltar cancela."
            hudTextView.setTextColor(Color.CYAN)
        }, onCleanupBlocked = { returnAfterSlowCleanup() }) { attempt ->
            val generation = attempt.generation
            nanoTest?.begin(generation, localControllerPresent())
            val initialTransport = attempt.initialTransport
            val firstFrame = initialTransport.firstFrame
            val timeline = attempt.timeline
            timeline.configureStartup(PlaybackTimeline.StartupConfiguration(
                androidApi = Build.VERSION.SDK_INT, television = inputDevice.television, directTouch = inputDevice.touchDevice,
                fixedNetworkOnly = playbackNetwork.restricted, resolution = settings.resolution, codec = settings.videoCodec,
                videoMode = settings.videoMode, presentationTargetFps = settings.displayCadence
            ))
            tracker.timeline = timeline
            tracker.submittedFrames = { surfaceRenderer.probeVideoHealth().submittedToken }
            var transport = initialTransport
            var maxBitrateKbps = sessionOptions.maxBitrateKbps
            var lastRemoteRoute: RemoteRouteObservation? = null
            var qhdStarted: Long? = null
            var qhdRequest: LiveResolutionAttempt? = null
            val recoveryState = attempt.recovery
            transmissionRecovery=recoveryState
            val playbackScope=this
            var pendingRecoveryTouch: TouchMode? = null
            var cancelAutomaticReconnect: (() -> Unit)? = null
            restrictCurrentTransport = restrict@ {
                if (generation != playbackGeneration || holdingForFixedNetwork) return@restrict
                val phase = recoveryState.phase
                if (phase == TransmissionRecoveryState.Phase.RELOADING && cancelAutomaticReconnect != null) {
                    cancelAutomaticReconnect?.invoke()
                    return@restrict
                }
                if (!firstFrame.isCompleted || phase == TransmissionRecoveryState.Phase.RELOADING) {
                    cancelPlayback()
                    if (activityVisible) Toast.makeText(this@MainActivity, UiText.text("Conecte-se ao Wi-Fi ou Ethernet para jogar."), Toast.LENGTH_LONG).show()
                    return@restrict
                }
                if (phase != TransmissionRecoveryState.Phase.ACTIVE && phase != TransmissionRecoveryState.Phase.WAITING_RETRY)
                    return@restrict
                holdingForFixedNetwork = true
                fixedNetworkReturnShown = false
                val error = java.io.IOException("MOBILE_DATA_BLOCKED")
                recoveryState.interrupted(recoveryState.epoch, error)
                tracker.recordInterruption(error, epoch = recoveryState.epoch)
                tracker.noteHealth(android.os.SystemClock.elapsedRealtime(), HealthEventKind.INTERRUPTED)
                resetController()
                pendingRecoveryTouch = pendingRecoveryTouch ?: currentTouchMode
                currentTouchMode = TouchMode.OFF
                touchView.configure(TouchMode.OFF, game.takeUnless { sessionSaved })
                transmissionReady = false
                stopGameRecording()
                renderStatistics()
                playbackScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try { attempt.releaseTransport() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { android.util.Log.w("xCloudMedia", "MOBILE_DATA_RELEASE/${failure.javaClass.simpleName}") }
                    if (generation == playbackGeneration && holdingForFixedNetwork) presentTransmissionInterruption()
                }
            }
            var failed=false
            var startupFailure: String?=null
            var remoteError: String?=null
            var startupProblemShown = false
            var remoteStartupProblem: Pair<SessionFailure, PlaybackTimeline.Snapshot>? = null
            fun reportStartupFailure(error: Exception): Boolean {
                if (firstFrame.isCompleted || sessionSaved || generation != playbackGeneration) return false
                if (startupProblemShown || remoteStartupProblem != null) return true
                tracker.recordFailure(error, recoveryState.epoch)
                val failure = SessionFailure.from(error)
                if (remote) remoteStartupProblem = failure to timeline.snapshot()
                else if (activityVisible && !isFinishing && !isDestroyed) {
                    startupProblemShown = true
                    showStartupProblem(gameName, failure, timeline.snapshot(), compatibilityKey.takeIf { canOfferCompatibility })
                }
                return true
            }
            val rendererFallback = if (plan.directWindowFallback)
                "RENDERER_FALLBACK/requested=DIRECT effective=NATIVE reason=WINDOW_MODE\n" else ""
            var startupInput = rendererFallback + "LAUNCH/${origin.name}; locale=${sessionOptions.locale}"
            controllerPath.clear()
            gyro.resetDiagnostics()
            signaling.resetStartupDiagnostics()
            tracker.inputDetails={ rendererFallback + "Upscaling=${settings.fsr}; output=${settings.fsrOutput}\n"+controllerPath.diagnostics()+"\n"+signaling.startupDiagnostics()+"\n"+signaling.dnsDiagnostics() }
            tracker.mediaDetails=::videoDiagnostics
            try {
                if (!allowedDataNetwork()) throw java.io.IOException(UiText.text("Conecte-se ao Wi-Fi ou Ethernet para jogar."))
                configureVideoOutput(settings, playing = true)
                resetController()
                // The HUD and a physical pad drive player one together, including in local co-op.
                controllers.beginSession(settings.localCoOp,sessionDesktopMode!=DesktopInputMode.OFF)
                chosenController?.let { descriptor ->
                    InputDevice.getDeviceIds().map { InputDevice.getDevice(it) }.filterNotNull()
                        .firstOrNull { it.descriptor == descriptor && !usbDirect.ownsAndroid(it.id) }
                        ?.let { controllers.slot(it.id, descriptor) }
                }
                usbDirect.source?.let { controllers.slot(it) }
                // A TV shortcut can start with stale or misleading Android device capabilities.
                // Leave Android slots unassigned until input unless the catalog selected a pad.
                val androidIds = if (!televisionInput) InputDevice.getDeviceIds()
                    // In single-player Direct TV, a catalog device can be an idle pad or
                    // a remote. Preserve explicit selection and USB above. Let the first
                    // confirmed gameplay event claim an otherwise unassigned player one.
                    else if (settings.tryDirectOutput && !controllers.coOp) intArrayOf()
                    else if (origin == PlaybackOrigin.CATALOG) listOfNotNull(preferredControllerId).toIntArray()
                    else intArrayOf()
                androidIds.asSequence().mapNotNull(InputDevice::getDevice)
                    .filter { !usbDirect.ownsAndroid(it.id) && AndroidGamepadPolicy.supportsGamepad(it.sources) }
                    .sortedWith(compareBy<InputDevice> { it.id != preferredControllerId }.thenBy { it.id })
                    .forEach { controllers.slot(it.id, it.descriptor) }
                val primary = controllers.sourceFor(0)
                val source = when (primary) {
                    is ControllerSource.Android -> "ANDROID"
                    is ControllerSource.Usb -> "USB"
                    null -> "NONE"
                }
                startupInput += "; primary=$source; catalog_preference=${primary is ControllerSource.Android && primary.deviceId == preferredControllerId}"
                rumble.enabled=!screenOnly && settings.rumble
                rumble.touchRumble=settings.touchRumble
                rumble.strength=settings.rumbleStrength
                rumble.output=settings.rumbleOutput
                val playbackEgl=try { prepareSessionRenderer(settings) } catch(error: Exception) {
                    if(error is CancellationException) throw error
                    throw RenderFailureException(error)
                }
                timeline.mark(0, PlaybackStage.RENDERER_READY)
                timeline.enableFilterTiming()
                surfaceRenderer.imagePerformance = tracker.imagePerformance.takeUnless { tracker.directOutput }
                surfaceRenderer.onShaderPreparation = org.webrtc.ImageShaderPreparation.Observer(timeline::recordFilterCompile)
                val sessionTime = SessionTimeLimit()
                if (!remote) activeSessionTime = sessionTime
                var sessionStartedAtMs = 0L
                fun transportIsCurrent(connection: PlaybackTransport) =
                    generation == playbackGeneration && recoveryState.current(connection.epoch)
                surfaceRenderer.onFirstFrameSubmitted = { submittedAtNs ->
                    if (transportIsCurrent(initialTransport) && !firstFrame.isCompleted) {
                        timeline.markFirstSubmission(0, submittedAtNs, direct = surfaceRenderer.directOutputState() == "DIRECT")
                        surfaceRenderer.onShaderPreparation = null
                        sessionStartedAtMs = android.os.SystemClock.elapsedRealtime()
                        tracker.begin(sessionStartedAtMs, NetworkSnapshot.read(this@MainActivity), signaling.activeCloudRegion())
                        surfaceRenderer.requestedImage?.let { tracker.noteImageRequest(sessionStartedAtMs, it) }
                        surfaceRenderer.imageFilterSample?.let(tracker::confirmImage)
                        runCatching { startupReportStore.clear() }
                        finishLoading(forPlayback = true)
                        updateJoystickDispatch()
                        currentTouchMode=touchMode
                        touchView.configure(touchMode,game,activeHudStore.read(titleId))
                        if(touchMode==TouchMode.NATIVE) webrtcClient?.setNativeTouchEnabled(true)
                        resumeAuxiliaryInput()
                        hudTextView.visibility = View.GONE
                        if (!remote) {
                            gameLibrary?.recordPlayed(titleId)
                            syncRecentHome()
                        }
                        hudTextView.text = UiText.text("Vídeo nativo ativo [{0}]",UiText.nested(gameName))
                        hudTextView.setTextColor(Color.GREEN)
                        transmissionReady=true
                        setGamePresentation(true)
                        renderNetworkStatus()
                        resynchronizeUsbInput()
                        if (nanoTest != null) {
                            nanoTest.noteVideo()
                            if (localControllerPresent()) nanoTest.noteLocalController()
                            Toast.makeText(this@MainActivity,UiText.text("Teste do Xbox Nano: use o controle e registre o resultado nos atalhos da partida."),Toast.LENGTH_LONG).show()
                        }
                        firstFrame.complete(Unit)
                    }
                }
                surfaceRenderer.onRenderError = { error ->
                    if (transportIsCurrent(initialTransport)) initialTransport.failure.complete(RenderFailureException(error))
                }
                val avcTrial = if (settings.tryAlternateDecoder && settings.videoMode == VideoMode.ADAPTIVE)
                    org.webrtc.AvcDecoderTrial() else null
                // Capability discovery and native factory initialization must not block the menu/UI.
                var offerNetwork: android.net.Network? = null
                suspend fun buildRtc(connection: PlaybackTransport, previous: AdaptiveVideoBitrate? = null): XCloudWebRtcClient {
                    val token = connection.epoch
                    val resolution=sessionSettings?.resolution ?: settings.resolution
                    val directTarget = if (settings.tryDirectOutput) {
                        if (isInMultiWindowMode || isInPictureInPictureMode) {
                            throw DirectVideoUnavailableException("WINDOW_MODE")
                        }
                        surfaceRenderer.prepareDirectOutput(settings.tryAsyncDirectDecoder, tracker.directPerformance) { reason ->
                            if (transportIsCurrent(connection)) {
                                connection.failure.complete(DirectVideoUnavailableException(reason))
                            }
                        } ?: throw DirectVideoUnavailableException("SURFACE_TIMEOUT")
                    } else null
                    val localVideo = LocalVideoPerformanceMeter()
                    fun current() = transportIsCurrent(connection)
                    return attempt.createPeer {
                        val fixedOnly = playbackNetwork.restricted
                        if (fixedOnly && currentFixedNetwork() == null) throw FixedNetworkUnavailableException()
                        // Use a fresh start after a network change, an explicit cap edit or a resolution switch.
                        val currentNetwork = runCatching { connectivity?.activeNetwork }.getOrNull()
                        val restart = if (currentNetwork != null && currentNetwork == offerNetwork)
                            previous?.restart(android.os.SystemClock.elapsedRealtime(), resolution, maxBitrateKbps) else null
                        offerNetwork = currentNetwork
                        XCloudWebRtcClient(this@MainActivity, playbackEgl,
                    restartVideoKbps = restart, adaptiveBitrate = sessionOptions.networkMode != StreamNetworkMode.NONE,
                    onVideoTrackReady = { track ->
                        playbackScope.launch {
                            connection.attachVideo(::current) {
                                surfaceRenderer.attachVideoTrack(track, current = {
                                    current() && allowedDataNetwork()
                                }) { deliveredAt ->
                                    if (current()) timeline.mark(token, PlaybackStage.FIRST_TRACK_FRAME, deliveredAt)
                                }
                            }
                        }
                    },
                    onConnectionStateChanged = { state -> runOnUiThread {
                        if (current()) {
                            if (state.contains("FAILED") || state.contains("CLOSED") || state.startsWith("CHANNELS:") || state.startsWith("VIDEO_CODEC:")) {
                                connection.failure.complete(java.io.IOException(state))
                            }
                            if (!firstFrame.isCompleted) hudTextView.text = state
                        }
                    } },
                    onStatistics = { rtcMetrics, input ->
                        if(current()) {
                            val now=android.os.SystemClock.elapsedRealtime()
                            if (tracker.imagePerformance.probeDue(now)) {
                                mainScope.launch(Dispatchers.IO) {
                                    val resources = com.xcloud.tclnative.diagnostics.ImageResources.read(applicationContext)
                                    tracker.imagePerformance.resources(now, resources)
                                }
                            }
                            val submissions = surfaceRenderer.probeVideoHealth().submittedToken
                            val state = surfaceRenderer.directOutputState()
                            val route = if (state == "DIRECT") directTarget?.activeRoute() ?: state else state
                            val metrics = localVideo.enrich(rtcMetrics, now, submissions,
                                android.os.Process.getElapsedCpuTime(), route)
                            timeline.observe(token, metrics.codec, metrics.width, metrics.height)
                            val motion = surfaceRenderer.generationSample()
                            streamHistory.add(now,metrics,input)
                            tracker.add(now,metrics,input,submissions, motion, surfaceRenderer.imageFilterSample,
                                motion?.thermalStatus ?: surfaceRenderer.diagnosticThermalStatus(now))
                            runOnUiThread {
                                if (current()) {
                                    if (!compatible) surfaceRenderer.observeFsrPerformance(now, metrics,
                                        firstFrame.isCompleted && activityVisible && gameplayInputEnabled())
                                    if (remoteConsole != null && remoteProfiles != null) {
                                        webrtcClient?.remoteRouteObservation()?.let { observed ->
                                            if (lastRemoteRoute?.route != observed.route) remoteProfiles.saveRoute(remoteConsole.serverId, observed)
                                            lastRemoteRoute = observed
                                        }
                                    }
                                    latestMetrics = metrics
                                    liveResolutionAttempt?.observe(metrics)
                                    if (remote && sessionSettings?.resolution == StreamResolution.QHD_1440 &&
                                        transmissionReady && (metrics.decodedFrames ?: 0) > 0 && metrics.height != null) {
                                        if (qhdRequest !== liveResolutionAttempt) {
                                            qhdRequest = liveResolutionAttempt
                                            qhdStarted = null
                                        }
                                        if (metrics.height >= 1440) qhdStarted = null
                                        else if (qhdStarted == null) qhdStarted = now
                                        else if (now - checkNotNull(qhdStarted) >= 15000 &&
                                            webrtcClient?.requestResolution(StreamResolution.HD_1080) == true) {
                                            recordResolutionRequest(StreamResolution.HD_1080)
                                            sessionSettings = sessionSettings?.copy(resolution = StreamResolution.HD_1080)
                                            sessionOptionsSnapshot = sessionOptionsSnapshot?.copy(resolution = StreamResolution.HD_1080)
                                            Toast.makeText(this@MainActivity, "1440p indisponível. Solicitado 1080p.", Toast.LENGTH_LONG).show()
                                        }
                                    } else qhdStarted = null
                                    latestInput = input
                                    if (transmissionReady && activityVisible) networkQuality.observe(metrics)
                                    if (activityVisible) { checkDataWarning(tracker); renderStatistics() }
                                }
                            }
                        }
                    }, lowLatencyVideo = settings.videoMode.lowLatency, streamResolution = resolution,
                    nativeTouch = touchMode==TouchMode.NATIVE,
                    onRumble = { command -> if(current() && recoveryState.phase==TransmissionRecoveryState.Phase.ACTIVE) rumble.play(command) },compatibility=compatible,
                    videoCodec=settings.videoCodec,maxBitrateKbps=maxBitrateKbps,
                    ipPreference=settings.ipPreference,nativeKeyboardMouse=sessionDesktopMode==DesktopInputMode.NATIVE,
                    localCoOp=settings.localCoOp,
                    microphoneAllowed=settings.microphone,outputGain=playbackSettings.audioGain,audioMode=settings.audioMode,
                    avcTrial=avcTrial,tryIdleGamepadCadence=settings.tryIdleGamepadCadence && touchMode == TouchMode.OFF,
                    trySkipAudioSamples=settings.trySkipAudioSamples,directVideoTarget=directTarget,
                    responsiveTvPad=televisionInput && (settings.tryDirectOutput || settings.videoMode.lowLatency),
                    latency=tracker.imagePerformance.latency,
                    networkMode=if (settings.tryDirectOutput) StreamNetworkMode.LATENCY else sessionOptions.networkMode,
                    fixedNetworkOnly=fixedOnly,
                    onServerDisconnect = { notice -> runOnUiThread {
                        if (current()) connection.failure.complete(XboxServerDisconnectException(notice))
                    } },
                    remotePlay=remote, preferLan=remote && consoleProfile.preferLan,
                    onTitleFocusChanged={ focused -> runOnUiThread { if(current()) guideTouchControls.onTitleFocusChanged(focused) } },
                    onGameTimeChanged={ time -> runOnUiThread {
                        if(!remote && current()) {
                            sessionTime.updateFromXbox(time.secondsLeft,android.os.SystemClock.elapsedRealtime())
                            if(firstFrame.isCompleted && recoveryState.phase==TransmissionRecoveryState.Phase.ACTIVE)
                                renderSessionTime(sessionTime)
                        }
                    } },
                    onTouchLayoutChanged={ notice -> if (official!=null) runOnUiThread {
                        if (current()) {
                            official.receive(notice)
                            applyOfficialTouch(official)
                        }
                    } }
                    ) }
                }
                var rtc=buildRtc(initialTransport)
                if (!activityVisible) rtc.setAudioForeground(false)
                tracker.sessionVersion = packageManager.getPackageInfo(packageName, 0).versionName
                val appVersion = tracker.sessionVersion ?: "n/d"
                tracker.inputDetails = {
                    "$startupInput\n" + (if (remote) "" else
                        dashboard?.cloudPlaytimeDiagnostics()?.let { "$it\n" }.orEmpty() +
                            sessionTime.diagnostics(android.os.SystemClock.elapsedRealtime()) + "\n") +
                        (official?.let { "${it.diagnostics()}\n${it.noticeDiagnostics()}\n${touchView.officialRouteDiagnostics()}\n" } ?: "") +
                        UiText.text("xCLOUD {0} • Entrada inicial: {1} • {2}",UiText.nested(appVersion),
                            UiText.nested(touchMode.label),UiText.nested(rtc.inputDiagnostics())) +
                        "\n${controllerPath.diagnostics()}\n${controllerPath.buttonDiagnostics()}\n${signaling.startupDiagnostics()}\n" +
                        "USB direto: ${usbDirect.snapshot().status.label} • ${usbDirect.snapshot().valid}/${usbDirect.snapshot().packets} • OUT ${usbDirect.snapshot().writes}\n" +
                        devicePlatform.diagnostics() + "\n" + inputDevice.diagnostics() + when (touchMode) {
                            TouchMode.NATIVE -> "\n${touchView.hudDiagnostics()}"
                            TouchMode.VIRTUAL -> "\n${touchView.hudDiagnostics()}"
                            else -> ""
                        } + "\n${joystickDispatch.diagnostics()}\n${rumble.diagnostics()}\n${gyro.diagnostics()}\n" +
                        signaling.keepAliveDiagnostics() + "\n" + signaling.dnsDiagnostics() +
                        "\nMKB/${sessionDesktopMode.name}; capture=$desktopCaptured; " +
                        "androidCapture=${Build.VERSION.SDK_INT >= 26 && window.decorView.hasPointerCapture()}"
                }
                tracker.microphoneSnapshot = rtc::microphoneSnapshot
                tracker.mediaDetails = {
                    listOf(rtc.audioDiagnostics(), rtc.codecDiagnostics(), rtc.latencyDiagnostics(), rtc.iceDiagnostics(), rtc.statisticsDiagnostics(),
                        signaling.profileDiagnostics(), playbackDisplay.diagnostics(window.decorView.display),
                        videoDiagnostics(), surfaceRenderer.memoryDiagnostics(), recoveryState.diagnostics()).joinToString("\n")
                }
                surfaceRenderer.displayDimensions()?.let(rtc::updateDisplayDimensions)
                if(touchMode!=TouchMode.NATIVE) (0..3).filter { controllers.sourceFor(it)!=null }.forEach { publishGamepad(it) }
                val startupStage: (PlaybackStage) -> Unit = { timeline.mark(0, it) }
                val startupProgress: (String) -> Unit = { progress -> runOnUiThread {
                    if (generation == playbackGeneration && !firstFrame.isCompleted) {
                        queuePanel.updateProgress(progress)
                        hudTextView.text = progress
                        hudTextView.setTextColor(Color.YELLOW)
                    }
                } }
                val startupError: suspend (Exception) -> Unit = { error ->
                    withContext(Dispatchers.Main.immediate) { reportStartupFailure(error) }
                }
                val connected = if (remoteConsole != null) signaling.startRemotePlay(remoteConsole, rtc, settings.resolution,
                    sessionOptions, startupStage, startupProgress, startupError, microphone = settings.microphone)
                else signaling.startAndConnectWebRtcSession(titleId, rtc, resolution = settings.resolution,
                    nativeTouch=touchMode==TouchMode.NATIVE,options=sessionOptions,microphone=settings.microphone,
                    onStage=startupStage,onFailure=startupError,onQueueStatus = { status -> runOnUiThread {
                        if (generation == playbackGeneration) showQueue(status)
                    } },onProgress=startupProgress)
                connected.getOrThrow()
                if (touchMode == TouchMode.NATIVE) rtc.setNativeTouchEnabled(true)
                if (!firstFrame.isCompleted) queuePanel.updateProgress("VIDEO:")
                initialTransport.awaitFirstFrame()
                sessionTime.startFromSessionState(signaling.sessionTimeLimitSeconds(),sessionStartedAtMs)
                if (!remote && activityVisible && transmissionReady && gameplayInputEnabled()) {
                    sessionStartNotice.show(sessionTime.remainingSeconds(android.os.SystemClock.elapsedRealtime()))
                }
                renderSessionTime(sessionTime)
                val recovery = VideoRecoveryPolicy(compatible)
                var visibilityEpoch = videoVisibilityEpoch
                val nativeReadiness=com.xcloud.tclnative.webrtc.NativeTouchReadiness()
                var lastToken = -1L
                var recovering = false
                fun interruptionDetails() = listOf(controllerPath.buttonDiagnostics(), signaling.keepAliveDiagnostics(),
                    rtc.iceDiagnostics(),rtc.inputDiagnostics(),rtc.codecDiagnostics(),rtc.statisticsDiagnostics()).joinToString("\n")
                recoverImage={
                    playbackScope.launch {
                        if (recoveryState.phase != TransmissionRecoveryState.Phase.ACTIVE) {
                            Toast.makeText(this@MainActivity,UiText.text("Use Recarregar transmissão para tentar reconectar."),Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        val epoch = recoveryState.epoch
                        try {
                            resetController();recovery.retry(android.os.SystemClock.elapsedRealtime());recoveryState.repaired()
                            surfaceRenderer.rebuildSurface()
                            if (!recoveryState.current(epoch) || recoveryState.phase != TransmissionRecoveryState.Phase.ACTIVE) return@launch
                            val requested=rtc.recoverVideoDecoder()
                            rumble.enabled=!screenOnly && settings.rumble;resumeAuxiliaryInput();resynchronizeUsbInput()
                            Toast.makeText(this@MainActivity,if(requested) UiText.text("Recuperação de imagem solicitada.")
                                else UiText.text("Use Recarregar transmissão para tentar reconectar."),Toast.LENGTH_SHORT).show()
                        } catch(cancelled: CancellationException) { throw cancelled }
                        catch(error: Exception) {
                            if (generation != playbackGeneration || !recoveryState.current(epoch) ||
                                recoveryState.phase != TransmissionRecoveryState.Phase.ACTIVE)
                                return@launch
                            tracker.recordInterruption(error,interruptionDetails(),epoch)
                            recoveryState.interrupted(recoveryState.epoch,error);transmissionReady=false;renderStatistics()
                            pendingRecoveryTouch=currentTouchMode;currentTouchMode=TouchMode.OFF;touchView.configure(TouchMode.OFF,game)
                            presentTransmissionInterruption()
                        }
                    }
                }
                fun reload(bitrate: Int?, automatic: Boolean): Boolean {
                    if (!allowedDataNetwork()) {
                        Toast.makeText(this@MainActivity, UiText.text("Conecte-se ao Wi-Fi ou Ethernet para jogar."), Toast.LENGTH_LONG).show()
                        return false
                    }
                    val token = recoveryState.begin(automatic) ?: return false
                    liveResolutionDialog?.dismiss()
                    val retryResolution = liveResolutionAttempt?.resolution
                    stopGameRecording()
                    sessionCompatibility = null
                    holdingForFixedNetwork = false
                    tracker.beginTransport()
                    tracker.noteHealth(android.os.SystemClock.elapsedRealtime(), HealthEventKind.RECONNECT)
                    maxBitrateKbps=bitrate ?: maxBitrateKbps
                    timeline.beginReconnect(token)
                    val previousInput=interruptionDetails()
                    val savedTouch=pendingRecoveryTouch ?: currentTouchMode
                    pendingRecoveryTouch=savedTouch
                    transmissionReady=false;latestMetrics=null;renderStatistics()
                    resetController();currentTouchMode=TouchMode.OFF;touchView.configure(TouchMode.OFF,game)
                    videoRecoveryDialog?.dismiss();nativeTouchDialog?.dismiss()
                    hudTextView.visibility=View.VISIBLE;hudTextView.setTextColor(Color.YELLOW)
                    hudTextView.text=UiText.text("Recarregando áudio e vídeo da partida atual…")
                    val progress = if (automatic) TransmissionRecoveryPanel.reconnecting(this@MainActivity) {
                        cancelAutomaticReconnect?.invoke()
                    }.also { videoRecoveryDialog = it } else null
                    val job = playbackScope.launch(start = CoroutineStart.ATOMIC) {
                        try {
                            val completed=withTimeoutOrNull(if (automatic) 25_000L else 65_000L) {
                                microphoneJob?.cancelAndJoin();microphoneJob=null;pendingMicrophoneGeneration=null
                                // Detach the sink before disposing its native VideoTrack/decoder.
                                attempt.releaseTransport()
                                surfaceRenderer.rebuildSurface()
                                timeline.mark(token, PlaybackStage.RENDERER_READY)
                                if (retryResolution != null) recordResolutionRequest(retryResolution, renegotiated = true)
                                val replacement = PlaybackTransport(token)
                                transport = replacement
                                surfaceRenderer.onFirstFrameSubmitted={ submittedAtNs ->
                                    if (transportIsCurrent(replacement)) {
                                        timeline.markFirstSubmission(token, submittedAtNs, direct = surfaceRenderer.directOutputState() == "DIRECT")
                                        replacement.firstFrame.complete(Unit)
                                    }
                                }
                                surfaceRenderer.onRenderError = { error ->
                                    if (transportIsCurrent(replacement)) replacement.failure.complete(RenderFailureException(error))
                                }
                                rtc = buildRtc(replacement, if (bitrate == null) rtc.videoBitrate else null)
                                rtc.setAudioForeground(activityVisible)
                                surfaceRenderer.displayDimensions()?.let(rtc::updateDisplayDimensions)
                                signaling.reconnectExistingSession(rtc,microphone=settings.microphone,
                                    onStage={ timeline.mark(token, it) }).getOrThrow()
                                rtc.setNativeTouchEnabled(savedTouch==TouchMode.NATIVE)
                                replacement.awaitFirstFrame()
                                true
                            } ?: false
                            if(!completed) throw java.io.IOException("RECONNECT_TIMEOUT: tempo limite aguardando transmissão")
                            if(generation==playbackGeneration && recoveryState.connected(token)) {
                                tracker.noteHealth(android.os.SystemClock.elapsedRealtime(), HealthEventKind.RECONNECTED)
                                recovery.retry(android.os.SystemClock.elapsedRealtime());recovering=false
                                currentTouchMode=savedTouch;touchView.configure(savedTouch,game,activeHudStore.read(titleId))
                                pendingRecoveryTouch=null
                                applySavedResolution()
                                rumble.enabled=!screenOnly && settings.rumble
                                (0..3).filter { controllers.sourceFor(it)!=null }.forEach { publishGamepad(it) }
                                progress?.dismiss()
                                if (videoRecoveryDialog === progress) videoRecoveryDialog = null
                                transmissionReady=true;updateJoystickDispatch();resumeAuxiliaryInput();renderStatistics();resynchronizeUsbInput()
                                official?.let(::applyOfficialTouch)
                                hudTextView.visibility=View.GONE
                            }
                        } catch (cancelled: CancellationException) {
                            if (automatic && generation == playbackGeneration && recoveryState.current(token)) {
                                withContext(NonCancellable) {
                                    runCatching { attempt.releaseTransport() }.onFailure {
                                        android.util.Log.w("xCloudMedia", "RECONNECT_RELEASE/${it.javaClass.simpleName}")
                                    }
                                    if (generation == playbackGeneration && recoveryState.current(token)) {
                                        recoveryState.failed(token)
                                        if (!allowedDataNetwork()) {
                                            holdingForFixedNetwork = true
                                            fixedNetworkReturnShown = false
                                        }
                                        presentTransmissionInterruption()
                                    }
                                }
                            }
                            throw cancelled
                        } catch(error: Exception) {
                            if(generation==playbackGeneration && recoveryState.current(token)) {
                                tracker.recordInterruption(error,previousInput,token)
                                try {
                                    attempt.releaseTransport()
                                } catch (releaseError: Exception) {
                                    if (releaseError !== error) error.addSuppressed(releaseError)
                                    android.util.Log.w("xCloudMedia", "RECONNECT_RELEASE/${releaseError.javaClass.simpleName}")
                                }
                                if (generation != playbackGeneration || !recoveryState.current(token)) return@launch
                                recoveryState.failed(token,error);transmissionReady=false;renderStatistics()
                                sessionCompatibility = compatibilityAction(compatibilityKey.takeIf { canOfferCompatibility }, SessionFailure.from(error))
                                tracker.noteHealth(android.os.SystemClock.elapsedRealtime(),
                                    if (recoveryState.phase == TransmissionRecoveryState.Phase.SESSION_ENDED) HealthEventKind.SESSION_ENDED
                                    else HealthEventKind.INTERRUPTED)
                                hudTextView.text=if(recoveryState.phase==TransmissionRecoveryState.Phase.SESSION_ENDED) UiText.text("A sessão Xbox foi encerrada. Volte ao catálogo para iniciar outra partida.") else UiText.text("A transmissão não voltou. Você pode tentar reconectar à sessão atual.")
                                presentTransmissionInterruption()
                            }
                        } finally {
                            if (automatic) {
                                cancelAutomaticReconnect = null
                                progress?.dismiss()
                                if (videoRecoveryDialog === progress) videoRecoveryDialog = null
                            }
                        }
                    }
                    transmissionReloadJob = job
                    if (automatic) cancelAutomaticReconnect = { job.cancel() }
                    return true
                }
                reloadTransmission = { reload(it, false) }
                kotlinx.coroutines.coroutineScope {
                    launch { signaling.maintainSession() }
                    if (official!=null) {
                        loadOfficialTouch = {
                            if (generation==playbackGeneration && officialTouch===official && official.beginLoad()) launch {
                                val result = try {
                                    withTimeoutOrNull(20_000) {
                                        signaling.officialTouchBundle(game,sessionOptions.locale,cacheDir)
                                    } ?: OfficialTouchLoad.Failed(OfficialTouchLoad.Stage.TIMEOUT)
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    OfficialTouchLoad.Failed(OfficialTouchLoad.Stage.METADATA)
                                }
                                if (generation==playbackGeneration && officialTouch===official) {
                                    val manual = official.waitingForManualLoad
                                    official.load(result)
                                    if (manual) finishManualOfficialTouch(official) else applyOfficialTouch(official)
                                }
                            }
                        }
                        loadOfficialTouch?.invoke()
                    }
                    while (isActive) {
                        if(recoveryState.phase!=TransmissionRecoveryState.Phase.ACTIVE) {
                            hideSessionTimeNotice()
                            delay(250)
                            continue
                        }
                        val connection = transport
                        val token = connection.epoch
                        val failure = withTimeoutOrNull(1000) { connection.failure.await() }
                        if(recoveryState.phase!=TransmissionRecoveryState.Phase.ACTIVE || !transportIsCurrent(connection)) continue
                        if(failure!=null) {
                            if(recoveryState.interrupted(token,failure)) {
                                stopGameRecording()
                                sessionCompatibility = compatibilityAction(compatibilityKey.takeIf { canOfferCompatibility }, SessionFailure.from(failure))
                                if (recoveryState.phase == TransmissionRecoveryState.Phase.SESSION_ENDED) {
                                    signaling.refreshAfterCloudDisconnect()
                                    if (sessionSaved) throw failure
                                }
                                tracker.recordInterruption(failure,interruptionDetails(),token)
                                tracker.noteHealth(android.os.SystemClock.elapsedRealtime(),
                                    if (recoveryState.phase == TransmissionRecoveryState.Phase.SESSION_ENDED) HealthEventKind.SESSION_ENDED
                                    else HealthEventKind.INTERRUPTED)
                                transmissionReady=false;renderStatistics();resetController()
                                pendingRecoveryTouch=currentTouchMode;currentTouchMode=TouchMode.OFF
                                touchView.configure(TouchMode.OFF,game.takeUnless { sessionSaved })
                                val canReconnect = activityVisible && !sessionSaved && !isInPictureInPictureMode &&
                                    allowedDataNetwork() && connectivity?.activeNetwork != null
                                if (!canReconnect || !reload(null, automatic = true)) presentTransmissionInterruption()
                            }
                            continue
                        }
                        renderSessionTime(sessionTime)
                        if (!activityVisible || sessionSaved || isInPictureInPictureMode) continue
                        if (visibilityEpoch != videoVisibilityEpoch) {
                            visibilityEpoch = videoVisibilityEpoch
                            recovery.reset()
                        }
                        val now = android.os.SystemClock.elapsedRealtime()
                        if(nativeReadiness.offer(now,currentTouchMode==TouchMode.NATIVE,rtc.nativeTouchMetadataReady(),
                                activityVisible && gameplayInputEnabled())) {
                            nativeTouchDialog=com.xcloud.tclnative.ui.dashboard.NativeTouchPanel.waiting(this@MainActivity) { enableGameHud() }
                                .also { dialog -> dialog.setOnDismissListener { if(nativeTouchDialog===dialog) nativeTouchDialog=null } }
                        }
                        val health = surfaceRenderer.probeVideoHealth()
                        val receiving=streamHistory.receivingVideo(now)
                        val action = recovery.observe(now, health.submittedToken, health.deliveredRecently,receiving)
                        tracker.observe(now,health.submittedToken,receiving,action)
                        if (health.submittedToken != lastToken && recovering) {
                            recovering = false
                            hudTextView.visibility = View.GONE
                            videoRecoveryDialog?.dismiss();nativeTouchDialog?.dismiss()
                            hudTextView.text = UiText.text("Vídeo nativo ativo [{0}]",UiText.nested(gameName))
                            hudTextView.setTextColor(Color.GREEN)
                        }
                        lastToken = health.submittedToken
                        when (action) {
                            VideoRecoveryAction.NONE -> Unit
                            VideoRecoveryAction.REQUEST_KEYFRAME -> {
                                recovering = true
                                hudTextView.visibility = View.VISIBLE
                                hudTextView.text = UiText.text("Vídeo sem novos quadros. Solicitando atualização da imagem…")
                                hudTextView.setTextColor(Color.YELLOW)
                                rtc.requestVideoKeyframe()
                            }
                            VideoRecoveryAction.RESET_DECODER -> {
                                hudTextView.text = UiText.text("Recuperando vídeo: reiniciando decoder no próximo quadro-chave…")
                                rtc.recoverVideoDecoder()
                            }
                            VideoRecoveryAction.REBUILD_SURFACE -> {
                                hudTextView.text = UiText.text("Recuperando vídeo: recriando superfície de exibição…")
                                surfaceRenderer.rebuildSurface()
                                rtc.requestVideoKeyframe()
                            }
                            VideoRecoveryAction.OFFER_RETRY -> {
                                hudTextView.text = UiText.text("O vídeo ainda não voltou. A sessão Xbox continua aberta.")
                                resetController()
                                val dialog = ConsoleDialogs.message(this@MainActivity,UiText.text("Imagem sem atualização"),
                                    UiText.text("A imagem não voltou após 30 segundos. Recuperar o vídeo mantém a partida aberta. Voltar ao catálogo encerra a sessão."),
                                    listOf(ConsoleAction(UiText.text("Recuperar vídeo")) {
                                        recovery.retry(android.os.SystemClock.elapsedRealtime())
                                        playbackScope.launch {
                                            if (recoveryState.phase != TransmissionRecoveryState.Phase.ACTIVE) return@launch
                                            val connection = transport
                                            try {
                                                if (surfaceRenderer.probeVideoHealth().deliveredRecently) surfaceRenderer.rebuildSurface()
                                                if (transportIsCurrent(connection) && recoveryState.phase == TransmissionRecoveryState.Phase.ACTIVE)
                                                    rtc.recoverVideoDecoder()
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (error: Exception) {
                                                if (transportIsCurrent(connection)) connection.failure.complete(RenderFailureException(error))
                                            }
                                        }
                                    }, ConsoleAction(FeatureStatus.REVIEW.label(UiText.text("Recarregar transmissão"))) { showTransmissionRecovery() },
                                        ConsoleAction(UiText.text("Voltar ao catálogo")) { cancelPlayback() }),
                                    onCancel = { showGameMenu() })
                                videoRecoveryDialog = dialog
                                dialog.setOnDismissListener { if (videoRecoveryDialog === dialog) videoRecoveryDialog = null }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failed=true
                val failure = SessionFailure.from(error)
                startupFailure = failure.code
                val openingFailure = reportStartupFailure(error)
                if (!openingFailure) tracker.recordFailure(error, recoveryState.epoch)
                if (!openingFailure && generation == playbackGeneration && !sessionSaved && !settingsStore.read().sessionReport) {
                    val details = if (error is FixedNetworkUnavailableException) UiText.text("Conecte-se ao Wi-Fi ou Ethernet para jogar.")
                        else error.message ?: UiText.text("Falha na sessão")
                    hudTextView.text = details
                    hudTextView.setTextColor(Color.RED)
                    if (remote) remoteError = details else showCopyableErrorDialog(gameName, details)
                }
            } finally {
                // Always release the local decoder and server session together.
                withContext(NonCancellable) {
                    val returnTimer = mainScope.launch {
                        delay(PlaybackCoordinator.CLEANUP_WAIT_MS)
                        if (generation == playbackGeneration) returnAfterSlowCleanup()
                    }
                    if (nanoTest != null) {
                        if (localControllerPresent()) nanoTest.noteLocalController()
                        nanoTest.finish()
                    }
                    val expiredWhileSaved = generation == playbackGeneration && sessionSaved
                    if (expiredWhileSaved) clearSavedSession()
                    if (recoveryState.phase == TransmissionRecoveryState.Phase.SESSION_ENDED) {
                        signaling.refreshAfterCloudDisconnect()
                    }
                    recoveryState.close()
                    transmissionReloadJob?.cancelAndJoin();transmissionReloadJob=null
                    if (remoteConsole != null) lastRemoteRoute?.let { remoteProfiles?.saveRoute(remoteConsole.serverId, it) }
                    val rtc = attempt.peer
                    val startupDetails = if (!firstFrame.isCompleted) runCatching {
                        val version = packageManager.getPackageInfo(packageName,0).versionName ?: "n/d"
                        val summary = "xCLOUD $version\nSTARTUP/NO_VIDEO; input=${touchMode.name}; failure=${startupFailure ?: "NONE"}\n"+
                            "$startupInput\nREQUESTED_PROFILE/${settings.resolution.name}; os=${settings.resolution.osName}; codec=${settings.videoCodec.name}; mode=${settings.videoMode.name}"
                        val details = signaling.startupDiagnostics()+"\n"+signaling.dnsDiagnostics()+"\n"+surfaceRenderer.memoryDiagnostics()+"\n"+
                            (rtc?.inputDiagnostics() ?: "")
                        summary to details
                    }.getOrNull() else null
                    tracker.finish(android.os.SystemClock.elapsedRealtime(),if(failed) SessionEnd.FAILURE else SessionEnd.USER,rtc?.currentInputMetrics())
                    microphoneJob?.cancelAndJoin();microphoneJob=null;pendingMicrophoneGeneration=null
                    rtc?.silenceMicrophoneForTeardown()
                    gyro.stop();setDesktopCapture(false)
                    if (generation == playbackGeneration) {
                        clearPlaybackBindings()
                        if (!expiredWhileSaved) showCatalogReturn(game,pendingLoadingGame==null)
                        finishLoading()
                        hideSessionTimeNotice()
                    }
                    allowTransitionFrame()
                    videoRecoveryDialog?.dismiss();nativeTouchDialog?.dismiss()
                    resetController()
                    currentTouchMode=TouchMode.OFF
                    touchView.installOfficialControls(null)
                    touchView.configure(TouchMode.OFF)
                    try {
                        attempt.release()
                    } catch (error: Exception) {
                        android.util.Log.w("xCloudMedia", "SESSION_RELEASE/${error.javaClass.simpleName}")
                    } finally {
                        returnTimer.cancel()
                    }
                    if (startupDetails != null && reportTracker === tracker) runCatching {
                        val snapshot = timeline.snapshot()
                        startupReportStore.save(gameName, "${startupDetails.first}\n${snapshot.text()}\n${startupDetails.second}", snapshot)
                    }
                    if (generation == playbackGeneration) {
                        activeGame=null
                        if (expiredWhileSaved && dashboard != null) {
                            remotePlayReturn = null
                            if (failed && activityVisible) Toast.makeText(this@MainActivity,
                                UiText.text("A sessão salva não está mais disponível."), Toast.LENGTH_LONG).show()
                        } else restoreDashboard(reopenRemote = !failed)
                        if (activityVisible && !isFinishing && !isDestroyed) remoteStartupProblem?.let { (failure, snapshot) ->
                            startupProblemShown = true
                            showStartupProblem(gameName, failure, snapshot, compatibilityKey.takeIf { canOfferCompatibility }, returnToConsoleList)
                        }
                        remoteError?.takeIf { activityVisible && !isFinishing && !isDestroyed }?.let {
                            showCopyableErrorDialog(gameName, it, onBack = returnToConsoleList)
                        }
                    }
                    finishSessionReport(tracker, showAutomatically = !expiredWhileSaved && !startupProblemShown)
                }
            }
        }
    }

    private fun adaptiveDnsNetworkKey(): String? {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return null
        val network = manager.activeNetwork ?: return null
        val capabilities = manager.getNetworkCapabilities(network) ?: return null
        val properties = manager.getLinkProperties(network) ?: return null
        if (manager.defaultProxy != null || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
            properties.requiresSystemDns() || manager.activeNetwork != network) return null
        return "${network.networkHandle}/${properties.dnsServers.hashCode()}"
    }

    private fun beginLoading(game: GameTitle, remote: Boolean = false) {
        val latest=currentGames.firstOrNull { it.titleId==game.titleId }?.withMetadataFallback(game) ?: game
        pendingLoadingGame = latest
        catalogWork.setLoadingArt(!remote)
        queuePanel.begin(latest, remotePlay = remote)
        loadingArtJob?.cancel()
        if(!remote && latest.posterUrl==null && latest.tileUrl==null) loadingArtJob=mainScope.launch {
            // Resolve only this validated title; bulk catalog work remains paused while playing.
            createCatalogService().hydrate(listOf(latest)) { enriched -> withContext(Dispatchers.Main) {
                val fresh=enriched.firstOrNull() ?: return@withContext
                if(fresh.posterUrl==null && fresh.tileUrl==null) return@withContext
                if(pendingLoadingGame?.titleId==game.titleId) {
                    currentGames=currentGames.map { if(it.titleId==game.titleId) fresh.withMetadataFallback(it) else it }
                    refreshLoadingArt()
                    val snapshot=currentGames
                    withContext(Dispatchers.IO) { catalogCache.save(snapshot) }
                }
            } }
        }
        queueTicker?.cancel()
        queueTicker = mainScope.launch {
            while (isActive && pendingLoadingGame != null) {
                queuePanel.render(System.nanoTime()/1_000_000)
                delay(1000)
            }
        }
    }
    private fun refreshLoadingArt() {
        val pending = pendingLoadingGame ?: return
        currentGames.firstOrNull { it.titleId==pending.titleId }?.let { game -> pendingLoadingGame = game; queuePanel.setGame(game) }
    }
    private fun finishLoading(forPlayback: Boolean = false) {
        pendingLoadingGame = null
        catalogWork.setLoadingArt(false)
        loadingArtJob?.cancel(); loadingArtJob=null
        queueTicker?.cancel(); queueTicker = null
        queuePanel.dismiss(forPlayback)
    }
    private fun showQueue(status: com.xcloud.tclnative.signaling.QueueStatus?) {
        if (pendingLoadingGame != null) queuePanel.updateQueue(status)
    }

    private fun showSound(back: () -> Unit) {
        fun reopen() { showSound(back) }
        com.xcloud.tclnative.ui.dashboard.SoundPanel(this, webrtcClient?.sound,
            test = if (activeGame == null) micCheck::start else null,
            party = if (remotePlayReturn != null && !sessionSaved && !screenOnly) ({
                val voice = webrtcClient?.canUseMicrophone() == true
                val text = if (voice) "No Guia, entre em Partes e bate-papos. Para conversar, use o microfone da partida."
                    else "No Guia, entre em Partes e bate-papos. O canal de voz remoto está indisponível. Use um headset no Xbox."
                ConsoleDialogs.message(this, "Party Chat", text, listOf(ConsoleAction("Abrir Guia") {
                    auxiliaryHandler.post { pressXboxButton() }
                }, ConsoleAction("Voltar") { reopen() }))
                Unit
            }) else null,
            hold = holdToTalk, toggle = {
                pressTalk(false)
                webrtcClient?.setMicrophoneMuted(true)
                holdToTalk = !holdToTalk
                getSharedPreferences("sound", MODE_PRIVATE).edit().putBoolean("ptt",holdToTalk).apply()
                updateTalkButton()
                reopen()
            }, back = back).show()
    }

    private fun updateTalkButton() {
        if (!::talkButton.isInitialized) return
        val show = holdToTalk && activityResumed && gamePresentationActive && transmissionReady &&
            !isInPictureInPictureMode && !sessionSaved && !devicePlatform.television &&
            webrtcClient?.canUseMicrophone() == true && hasWindowFocus()
        talkButton.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun pressTalk(down: Boolean) {
        if (down) {
            if (!holdToTalk || talking || !gameplayInputEnabled()) return
            talking = true
            toggleMicrophone()
        } else {
            if (talking) webrtcClient?.setMicrophoneMuted(true)
            talking = false
        }
        if (::talkButton.isInitialized) talkButton.isPressed = talking
    }

    private fun toggleMicrophone() {
        if (sessionSaved) return
        if(transmissionRecovery?.phase!=TransmissionRecoveryState.Phase.ACTIVE) return
        val rtc=webrtcClient ?: return
        if(rtc.microphoneActive) { rtc.setMicrophoneMuted(true);return }
        if(microphoneJob?.isActive==true) { Toast.makeText(this,UiText.text("Negociando microfone…"),Toast.LENGTH_SHORT).show();return }
        if(!rtc.canUseMicrophone()) {
            ConsoleDialogs.message(this,UiText.text("Microfone"),rtc.microphoneUnavailableReason())
            return
        }
        if(androidx.core.content.ContextCompat.checkSelfPermission(this,android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
            pendingMicrophoneGeneration=playbackGeneration
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO),2206)
            return
        }
        val generation=playbackGeneration
        val wasHold = holdToTalk
        microphoneJob=mainScope.launch {
            try {
                if(!rtc.microphoneNegotiated()) {
                    withTimeout(35000) {
                        val offer=rtc.createChatOffer()
                        val answer=playbackSignaling?.renegotiateChat(offer) ?: throw java.io.IOException("CHAT: sessão encerrada")
                        ensureActive()
                        if(generation!=playbackGeneration || webrtcClient!==rtc) throw CancellationException("session replaced")
                        rtc.applyChatAnswer(answer)
                    }
                }
                if(activityVisible && generation==playbackGeneration && webrtcClient===rtc &&
                    wasHold == holdToTalk && (!holdToTalk || talking && gameplayInputEnabled())) rtc.setMicrophoneMuted(false)
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                rtc.rejectChat()
                if (generation == playbackGeneration && webrtcClient === rtc && activityVisible) {
                    Toast.makeText(this@MainActivity, "O chat demorou a responder. O microfone ficou mudo.", Toast.LENGTH_LONG).show()
                }
            } catch(cancelled: CancellationException) {
                withContext(NonCancellable) { rtc.rejectChat() };throw cancelled
            } catch(error: Exception) {
                rtc.rejectChat()
                if(generation==playbackGeneration) showCopyableErrorDialog(UiText.text("Microfone"),error.message ?: "CHAT: não foi possível negociar o microfone")
            }
        }
    }
    override fun onRequestPermissionsResult(requestCode: Int,permissions: Array<out String>,grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if (requestCode == 2207 && activeGame == null && activityVisible && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
            micCheck.start()
        if(requestCode==2206) {
            val generation=pendingMicrophoneGeneration;pendingMicrophoneGeneration=null
            if(!holdToTalk && generation==playbackGeneration && activityVisible && grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED) toggleMicrophone()
        }
    }
    // cancel() advances the generation. The old coroutine's finally must not clear a newer
    // game's UI, so the cancelling owner drops its own callbacks and settings immediately.
    private fun clearPlaybackBindings() {
        if (::surfaceRenderer.isInitialized) surfaceRenderer.imagePerformance = null
        transmissionRecovery?.close()
        transmissionRecovery = null
        transmissionReady = false
        activeSessionTime = null
        restrictCurrentTransport = null
        holdingForFixedNetwork = false
        recoverImage = null
        reloadTransmission = null
        sessionCompatibility = null
        pendingResumeResolution = null
        liveResolutionAttempt = null
        sessionDesktopMode = DesktopInputMode.OFF
        sessionSettings = null
        sessionOptionsSnapshot = null
        sessionImages = null
        previewComparison = null
        gameControllerPrefix = null
        screenOnly = false
        latestMetrics = null
        latestInput = InputMetrics()
        officialTouch = null
        loadOfficialTouch = null
        pendingMicrophoneGeneration = null
        screenshotJob?.cancel()
    }

    private fun cancelPlayback() {
        hideSessionTimeNotice()
        if(transitionPanel.exiting) return
        clearSavedSession()
        showCatalogReturn(activeGame ?: pendingLoadingGame,pendingLoadingGame==null)
        reportTracker?.finish(android.os.SystemClock.elapsedRealtime(),SessionEnd.USER,webrtcClient?.currentInputMetrics())
        nanoCloudConnectTest?.takeIf { it.running(playbackGeneration) }?.let { test ->
            if (localControllerPresent()) test.noteLocalController()
            test.finish()
        }
        if (transmissionRecovery?.phase in setOf(TransmissionRecoveryState.Phase.WAITING_RETRY,
                TransmissionRecoveryState.Phase.SESSION_ENDED)) {
            playbackSignaling?.refreshAfterCloudDisconnect()
        }
        val (generation, closing) = playback.cancel()
        clearPlaybackBindings()
        activeGame = null
        shortcutSwitchDialog?.dismiss()
        gameMenuDialog?.dismiss()
        videoRecoveryDialog?.dismiss();nativeTouchDialog?.dismiss()
        resetController()
        currentTouchMode=TouchMode.OFF
        touchView.installOfficialControls(null)
        touchView.configure(TouchMode.OFF)
        finishLoading()
        hudTextView.visibility = View.GONE
        catalogReturnJob=mainScope.launch {
            val released = withTimeoutOrNull(PlaybackCoordinator.CLEANUP_WAIT_MS) {
                closing?.join()
                true
            } == true
            if(generation==playbackGeneration && transitionPanel.exiting) {
                if (released) {
                    reportTracker?.let { finishSessionReport(it) }
                    restoreDashboard()
                } else returnAfterSlowCleanup()
            }
        }
    }

    private fun returnAfterSlowCleanup() {
        android.util.Log.w("xCloudMedia", "SESSION_RELEASE_WAIT_EXPIRED")
        playback.cancel()
        clearPlaybackBindings()
        activeGame = null
        if (reportTracker?.timeline == null) reportTracker = null
        finishLoading()
        if (activityVisible) Toast.makeText(this, UiText.text(
            "A liberação do vídeo está demorando. Tente abrir o jogo novamente em instantes."), Toast.LENGTH_LONG).show()
        restoreDashboard(reopenRemote = false)
    }

    private fun hideSessionTimeNotice() {
        if (::sessionStartNotice.isInitialized) sessionStartNotice.hide()
        hideSessionTimeWarning()
    }

    private fun hideSessionTimeWarning() {
        if (!::sessionTimeView.isInitialized) return
        sessionTimeView.removeCallbacks(dismissSessionTimeNotice)
        sessionTimeView.visibility = View.GONE
    }

    private fun renderSessionTime(limit: SessionTimeLimit) {
        val seconds = limit.remainingSeconds(android.os.SystemClock.elapsedRealtime())
        if (!activityVisible || !transmissionReady || !gameplayInputEnabled()) {
            hideSessionTimeNotice()
            return
        }
        sessionStartNotice.update(seconds)
        if (seconds == null || seconds == 0L) {
            hideSessionTimeWarning()
            return
        }
        val minutes = limit.takeWarningMinutes(seconds) ?: return
        sessionTimeView.text = if (minutes == 1)
            UiText.text("Resta até 1 minuto nesta partida. Salve seu progresso no jogo.")
        else UiText.text("Restam até 5 minutos nesta partida. Salve seu progresso no jogo.")
        sessionTimeView.visibility = View.VISIBLE
        sessionTimeView.announceForAccessibility(sessionTimeView.text)
        sessionTimeView.removeCallbacks(dismissSessionTimeNotice)
        sessionTimeView.postDelayed(dismissSessionTimeNotice, 4_500)
    }

    private fun showCopyableErrorDialog(gameName: String, fullError: String,onBack: (() -> Unit)?=null,
                                        export: (() -> Unit)?=null) {
        ConsoleDialogs.message(this,UiText.text("Diagnóstico de sessão ({0})",UiText.nested(gameName)),fullError,listOf(
            ConsoleAction(UiText.text("Copiar detalhes")) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(UiText.text("xCloud Error"), fullError))
                Toast.makeText(this,UiText.text("Detalhes copiados!"),Toast.LENGTH_LONG).show()
                onBack?.invoke()
            }, ConsoleAction(UiText.text("Fechar")) { onBack?.invoke() }),onCancel={ onBack?.invoke() })
            .also { dialog -> if (export != null) dialog.addPersistentAction(UiText.text("Exportar diagnóstico"), export) }
    }

    private fun gameplayInputEnabled() = !isInPictureInPictureMode && !sessionSaved && controlPanel.visibility == View.GONE &&
        transitionPanel.visibility!=View.VISIBLE && queuePanel.visibility != View.VISIBLE && gameMenuDialog?.isShowing != true && videoRecoveryDialog?.isShowing != true && nativeTouchDialog?.isShowing != true && webrtcClient != null &&
        transmissionRecovery?.phase==TransmissionRecoveryState.Phase.ACTIVE && !touchView.isEditing && hasWindowFocus()

    private fun updateJoystickDispatch() { joystickDispatch.request(activityVisible && immediateJoystickForSession && gameplayInputEnabled()) }

    private fun combinedInput(slot: Int, physicalOverride: GamepadState? = null, inputDevice: InputDevice? = null): GamepadState {
        if (screenOnly) return GamepadState()
        val raw=physicalOverride ?: controllers.physical(slot)
        val source=controllers.sourceFor(slot)
        val device = (source as? ControllerSource.Android)?.let { sourcePad ->
            inputDevice?.takeIf { it.id == sourcePad.deviceId } ?: InputDevice.getDevice(sourcePad.deviceId)
        }
        val nanoTest = nanoCloudConnectTest
        if (nanoTest?.running(playbackGeneration) == true && source != null && raw != GamepadState()) {
            nanoTest.noteLocalController()
        }
        val profile=when {
            source is ControllerSource.Usb -> controllerProfiles.readFor(source.profileKey, gameControllerPrefix)
            device!=null -> controllerProfiles.readFor(device, gameControllerPrefix)
            else -> null
        }
        val physical=profile?.apply(raw) ?: raw
        controllerPath.record(slot,source,raw,physical,profile)
        // Shape only player one's physical stick before merging any touch, phone or mouse input.
        val primary = if (slot == 0 && source != null) gyro.applyStick(physical) else physical
        val base=controllers.combined(slot,primary)
        if (slot!=0) return base
        val playerOne = if (phonePad != null) ControllerRouter.merge(base, phoneState) else base
        val merged=if(sessionDesktopMode==DesktopInputMode.EMULATED) ControllerRouter.merge(playerOne,desktopGamepad.state()) else playerOne
        val guideButtons=if (::guideTouchControls.isInitialized) guideTouchControls.buttons else 0
        return gyro.apply(if (guideButtons==0) merged else merged.copy(buttons=merged.buttons or guideButtons))
    }
    // Android InputEvent.eventTime uses uptimeMillis, not elapsedRealtime.
    // Convert only the event age, while both clocks are sampled in the same dispatch.
    private fun eventTimeNs(timeMs: Long, key: Boolean): Long {
        val trace = reportTracker?.imagePerformance?.latency
        // The V2 sender also compares event times on devices without TV tracing.
        if (trace == null && webrtcClient?.usesModernInput != true) return -1
        val age = android.os.SystemClock.uptimeMillis() - timeMs
        if (age !in 0..10_000) return -1
        val ns = android.os.SystemClock.elapsedRealtimeNanos()
        trace?.android(ns, age, key)
        return ns - age * 1_000_000
    }

    private fun publishGamepad(slot: Int, temporary: Boolean = false, preserveButtonEdges: Boolean = false,
                               eventNs: Long = -1, inputDevice: InputDevice? = null) {
        val auxiliary=slot==0 && currentTouchMode==TouchMode.NATIVE && controllers.sourceFor(0)==null &&
            (temporary || sessionSettings?.gyroNativeTouch==true)
        val officialTouch = slot == 0 && currentTouchMode == TouchMode.NATIVE &&
            controllers.sourceFor(0) == null && touchView.usingOfficialControls
        webrtcClient?.updateGamepad(combinedInput(slot, inputDevice = inputDevice), slot, auxiliary, preserveButtonEdges, officialTouch, eventNs,
            androidPrimary = slot == 0 && televisionInput && controllers.sourceFor(0) is ControllerSource.Android)
        if (slot == 0 && reportTracker?.imagePerformance?.latency?.buttons(controllers.physical(0).buttons,
                android.os.SystemClock::elapsedRealtimeNanos) == true) {
            Toast.makeText(this, "✓ " + UiText.text("Diagnóstico da partida"), Toast.LENGTH_SHORT).show()
        }
    }
    private fun setDesktopCapture(enabled: Boolean) {
        val active=enabled && sessionDesktopMode!=DesktopInputMode.OFF && webrtcClient!=null
        desktopCaptured=active;lastMousePosition=null
        if(!active) { desktopGamepad.reset();auxiliaryHandler.removeCallbacks(releaseMouseMotion);webrtcClient?.releaseDesktop() }
        if(Build.VERSION.SDK_INT>=26) {
            if(active) {
                if(desktopFocusState==null) desktopFocusState=window.decorView.isFocusable to window.decorView.isFocusableInTouchMode
                window.decorView.isFocusableInTouchMode=true;window.decorView.isFocusable=true
                window.decorView.setOnCapturedPointerListener { _,event -> handleDesktopMouse(event,true) }
                window.decorView.requestFocus();window.decorView.requestPointerCapture()
            } else { window.decorView.releasePointerCapture();window.decorView.setOnCapturedPointerListener(null)
                desktopFocusState?.let { window.decorView.isFocusableInTouchMode=it.second;window.decorView.isFocusable=it.first };desktopFocusState=null }
        }
        if(webrtcClient!=null) publishGamepad(0)
    }
    private fun resumeAuxiliaryInput() {
        val settings=sessionSettings ?: return
        if(!gameplayInputEnabled() || guideTouchControls.active) return
        resumeGyro(settings)
        if(sessionDesktopMode!=DesktopInputMode.OFF) setDesktopCapture(true)
    }

    private fun resumeGyro(settings: PlaybackSettings) {
        if (screenOnly) return
        val controllerId = gyroControllerId()
        gyro.start(settings.gyroMode,settings.gyroSensitivity,currentTouchMode==TouchMode.NATIVE,
            settings.gyroNativeTouch || controllers.sourceFor(0)!=null || localControllerPresent(),
            settings.gyroSource,controllerId,invertY=settings.gyroInvertY,
            sensitivityY=settings.gyroSensitivityY,invertX=settings.gyroInvertX,method=settings.gyroMethod)
    }

    private fun gyroControllerId(): Int? = when (val primary = controllers.sourceFor(0)) {
        is ControllerSource.Android -> primary.deviceId
        is ControllerSource.Usb -> usbDirect.androidAliases().singleOrNull() ?: -1
        null -> preferredControllerId?.takeIf { id ->
            InputDevice.getDevice(id)?.let { !it.isVirtual && AndroidGamepadPolicy.supportsGamepad(it.sources) } == true
        }
    }

    private fun refreshControllerGyro(rebind: Boolean = false) {
        val settings=sessionSettings ?: return
        if(settings.gyroMode==GyroMode.OFF || !gameplayInputEnabled() || guideTouchControls.active) return
        if(settings.gyroSource==GyroSource.DEVICE && currentTouchMode!=TouchMode.NATIVE) return
        if (rebind && settings.gyroSource != GyroSource.DEVICE) gyro.stop()
        resumeGyro(settings)
        publishGamepad(0)
    }

    private fun handleDesktopMouse(event: MotionEvent,captured: Boolean=false): Boolean {
        if(!desktopCaptured || sessionDesktopMode==DesktopInputMode.OFF || !gameplayInputEnabled()) return false
        val movement=event.actionMasked==MotionEvent.ACTION_MOVE || event.actionMasked==MotionEvent.ACTION_HOVER_MOVE
        val previous=lastMousePosition
        val dx=if(!movement) 0f else if(captured) event.x else if(previous==null) 0f else event.x-previous.first
        val dy=if(!movement) 0f else if(captured) event.y else if(previous==null) 0f else event.y-previous.second
        if(movement) lastMousePosition=event.x to event.y
        if(sessionDesktopMode==DesktopInputMode.NATIVE) {
            webrtcClient?.desktopMouse(NativeMouse(dx.toInt(),dy.toInt(),(event.getAxisValue(MotionEvent.AXIS_HSCROLL)*120).toInt(),
                (event.getAxisValue(MotionEvent.AXIS_VSCROLL)*120).toInt(),event.buttonState))
        } else {
            desktopGamepad.mouse(dx,dy,event.buttonState,sessionSettings?.mouseSensitivity ?: 100);publishGamepad(0)
            auxiliaryHandler.removeCallbacks(releaseMouseMotion);auxiliaryHandler.postDelayed(releaseMouseMotion,30)
        }
        return true
    }
    private fun controllerSlot(deviceId: Int,source: Int,confirmedGamepad: Boolean,register: Boolean = true): Int? {
        controllers.androidSlot(deviceId)?.let { return it }
        if (!televisionInput) {
            if (!AndroidGamepadPolicy.supportsGamepad(source)) return 0
            return if (register) controllers.slot(deviceId, InputDevice.getDevice(deviceId)?.descriptor).also { if(it==0) refreshControllerGyro() } else null
        }
        val primary = controllers.sourceFor(0)
        if (primary != null && !controllers.coOp) {
            // A TV can miss the disconnect callback while another window has focus.
            // Reclaim only an absent Android device, never a connected player or USB slot.
            if (primary !is ControllerSource.Android || !confirmedGamepad || !register || deviceId < 0 ||
                sessionSettings?.tryDirectOutput != true || InputDevice.getDevice(primary.deviceId) != null) return null
            val connected = InputDevice.getDeviceIds()
            if (primary.deviceId in connected || deviceId !in connected) return null
            removeController(primary.deviceId)
            if (preferredControllerId == primary.deviceId) preferredControllerId = null
        }
        if(deviceId>=0 && confirmedGamepad && register) {
            return controllers.slot(deviceId, InputDevice.getDevice(deviceId)?.descriptor).also { if(it==0) refreshControllerGyro() }
        }
        return 0.takeUnless { primary != null }
    }
    private fun removeController(deviceId: Int) {
        if (recoveryMenuDeviceId == deviceId) {
            recoveryMenuShortcut.reset()
            recoveryMenuDeviceId = null
        }
        val slot=controllers.remove(deviceId) ?: return
        resetControllerShortcut(slot)
        webrtcClient?.removeGamepad(slot)
        if(slot==0 && currentTouchMode==TouchMode.VIRTUAL) publishGamepad(0)
        rumble.stop()
    }

    private fun reconcileDirectController() {
        if (!activityVisible || sessionSettings?.tryDirectOutput != true || !televisionInput ||
            !hasWindowFocus() || gameMenuDialog?.isShowing == true) return
        joystickLayout = null
        val primary = controllers.sourceFor(0) as? ControllerSource.Android ?: return
        val device = InputDevice.getDevice(primary.deviceId)
        // A missed removal while the menu owned focus must not leave a phantom
        // primary. A connected controller retains its slot, even when idle.
        if (device == null && primary.deviceId !in InputDevice.getDeviceIds())
            deviceListener.onInputDeviceRemoved(primary.deviceId)
    }

    private fun resynchronizeUsbInput() {
        if(!gameplayInputEnabled()) return
        val source=usbDirect.source ?: return
        val state=usbDirect.currentInput()
        usbBlockedButtons=usbBlockedButtons or state.buttons
        handleUsbInput(source,state)
    }
    private fun handleUsbInput(source: ControllerSource.Usb,state: GamepadState) {
        if(usbDirect.source!=source || !activityVisible) return
        if(!gameplayInputEnabled()) {
            usbBlockedButtons=state.buttons
            usbNavigation.update(state)
            return
        }
        usbNavigation.clear()
        val slot=controllers.slot(source) ?: return
        usbBlockedButtons=usbBlockedButtons and state.buttons
        val filtered=state.copy(buttons=state.buttons and usbBlockedButtons.inv())
        touchView.physicalInput(filtered)
        val held=filtered.buttons and ControllerShortcut.BOTH
        val old=usbShortcutHeld;usbShortcutHeld=held
        val forwarded=controllers.physical(slot).buttons and ControllerShortcut.BOTH
        controllers.update(slot,filtered.copy(buttons=(filtered.buttons and ControllerShortcut.BOTH.inv()) or forwarded))
        publishGamepad(slot)
        for(mask in intArrayOf(ControllerShortcut.START,ControllerShortcut.SELECT))
            if((held xor old) and mask!=0) handleControllerShortcut(slot,mask,held and mask!=0)
    }
    private fun removeUsbController(source: ControllerSource.Usb) {
        val slot=controllers.remove(source) ?: return
        usbNavigation.clear();usbBlockedButtons=0;usbShortcutHeld=0
        resetControllerShortcut(slot)
        webrtcClient?.removeGamepad(slot)
        if(slot==0) refreshControllerGyro()
        if(slot==0 && currentTouchMode==TouchMode.VIRTUAL) publishGamepad(0)
    }

    private fun toggleStatistics() {
        statistics.toggle(statisticsSettings.detailed)
        renderStatistics()
    }
    private fun refreshStatisticsSettings() {
        statisticsSettings=statisticsStore.read();statistics.configure(statisticsSettings.detailed)
        reportTracker?.imagePerformance?.latency?.configureMarker(statisticsStore.readMarker(), controllers.physical(0).buttons)
        renderStatistics()
    }
    private fun renderStatistics() {
        renderNetworkStatus()
        renderStatisticsOverlay()
    }
    private fun renderStatisticsOverlay() {
        if (!::statsView.isInitialized) return
        if (statistics.mode == 0 || !activityVisible || !activityResumed || !gamePresentationActive || !transmissionReady ||
            !hasPlaybackBehindPanels() || controlPanel.visibility == View.VISIBLE || queuePanel.visibility == View.VISIBLE ||
            transitionPanel.visibility == View.VISIBLE || portraitPip || isInPictureInPictureMode) {
            statsView.visibility = View.GONE
            return
        }
        val rightControl = if (networkIndicator.visibility == View.VISIBLE) networkIndicator.cornerWidth
            else if (guideTouchControls.active) guideTouchControls.cornerControlSize else 0
        statsView.place(statisticsSettings, displayCutout, touchView.menuCornerWidth, rightControl)
        val metrics = latestMetrics
        if (metrics == null) {
            statsView.show(emptyList(), UiText.text("Estatísticas: aguardando amostras WebRTC..."), "")
            return
        }
        val detailed = statistics.mode == 2
        val settings = sessionSettings ?: playbackSettings
        val remote = remotePlayReturn != null
        val fields = statisticsSettings.fields
        val showPlaytime = !remote && (detailed || StatisticField.PLAYTIME in fields)
        if (showPlaytime) dashboard?.let { refreshCloudPlaytime(it, duringPlayback = true) }
        val status = listOfNotNull(
            surfaceRenderer.frameGenerationSummary(),
            if (showPlaytime) (dashboard?.cloudPlaytimeSnapshot() ?: CloudPlaytime()).label else null,
            if (StatisticField.FPS in fields) CustomStatistics.localPresentation(metrics) else null
        ).joinToString("\n")
        val details = if (detailed) metrics.overlay(latestInput, "", settings.resolution,
            settings.videoMode == VideoMode.COMPATIBILITY, webrtcClient?.maxBitrateKbps ?: 0) +
            surfaceRenderer.diagnostics() + "\n" + (webrtcClient?.latencyDiagnostics() ?: "") else ""
        statsView.show(CustomStatistics.readouts(metrics, latestInput, fields), status, details)
    }
    private fun renderNetworkStatus() {
        if (!::networkIndicator.isInitialized) return
        val live = transmissionReady && activityVisible && !sessionSaved && !isInPictureInPictureMode
        if (!live) networkQuality.reset()
        networkPanel?.update(latestMetrics.takeIf { live }, networkQuality.quality, reportTracker?.transportBytes())
        networkIndicator.showQuality(networkQuality.quality)
        networkIndicator.visibility = if (live && networkWarningsEnabled && hasWindowFocus()) View.VISIBLE else View.GONE
    }
    private fun showTransmissionRecovery() = showTransmissionRecovery(::showGameMenu)
    private fun showTransmissionRecovery(onBack: () -> Unit) {
        if(sessionSaved || reloadTransmission==null) return
        when (transmissionRecovery?.phase) {
            TransmissionRecoveryState.Phase.WAITING_RETRY, TransmissionRecoveryState.Phase.SESSION_ENDED -> {
                showTransmissionInterrupted(onBack); return
            }
            TransmissionRecoveryState.Phase.ACTIVE -> Unit
            else -> return
        }
        TransmissionRecoveryPanel.show(this,{ recoverImage?.invoke() },{ reloadTransmission?.invoke(null) },onBack)
    }
    private fun presentTransmissionInterruption() {
        if (!activityVisible || sessionSaved || isInPictureInPictureMode) return
        if (holdingForFixedNetwork && !allowedDataNetwork()) {
            hudTextView.visibility = View.VISIBLE
            hudTextView.setTextColor(Color.YELLOW)
            hudTextView.text = UiText.text("Transmissão pausada. Volte ao Wi-Fi ou Ethernet para reconectar.")
            return
        }
        val phase = transmissionRecovery?.phase
        videoRecoveryDialog?.dismiss(); nativeTouchDialog?.dismiss()
        if (phase==TransmissionRecoveryState.Phase.WAITING_RETRY && sessionCompatibility == null &&
            InputDeviceProfile.read(this, devicePlatform).touchDevice) {
            hudTextView.visibility=View.VISIBLE
            hudTextView.setTextColor(Color.YELLOW)
            hudTextView.text=UiText.text("A transmissão foi interrompida. Você pode tentar reconectar à sessão atual.")
        } else showTransmissionInterrupted()
    }
    private fun showTransmissionInterrupted(onBack: () -> Unit = ::showGameMenu) {
        if (!activityVisible || sessionSaved || isInPictureInPictureMode) return
        (gameMenuDialog as? GameShortcutBar)?.dismiss()
        videoRecoveryDialog?.dismiss();nativeTouchDialog?.dismiss()
        videoRecoveryDialog=TransmissionRecoveryPanel.failed(this,
            { reloadTransmission?.invoke(null) },{ cancelPlayback() },onBack,
            sessionEnded=transmissionRecovery?.phase==TransmissionRecoveryState.Phase.SESSION_ENDED,
            compatibility = sessionCompatibility).also { dialog ->
                dialog.setOnDismissListener { if(videoRecoveryDialog===dialog) videoRecoveryDialog=null }
            }
    }

    private fun applyShortcut(slot: Int, update: ShortcutUpdate) {
        val state = controllers.physical(slot)
        val forwarded = state.copy(buttons = (state.buttons and ControllerShortcut.BOTH.inv()) or update.forwardedButtons)
        if (update.pulse != 0) {
            webrtcClient?.updateGamepad(combinedInput(slot,forwarded.copy(buttons = forwarded.buttons or update.pulse)),slot)
        }
        controllers.update(slot,forwarded)
        publishGamepad(slot)
        if (update.openMenu) {
            controllerPath.menuChord()
            showGameMenu()
        }
    }

    private fun handleControllerShortcut(slot: Int, mask: Int, down: Boolean, emitPulse: Boolean = true): Boolean {
        if (mask != ControllerShortcut.START && mask != ControllerShortcut.SELECT) return false
        val shortcut = controllerShortcuts[slot]
        shortcutFlushJobs[slot]?.cancel()
        applyShortcut(slot,shortcut.change(mask, down, android.os.SystemClock.elapsedRealtime(), emitPulse))
        shortcut.flushAtMs?.let { deadline ->
            shortcutFlushJobs[slot] = mainScope.launch {
                delay((deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
                if (gameplayInputEnabled()) applyShortcut(slot,shortcut.flush(android.os.SystemClock.elapsedRealtime()))
            }
        }
        return true
    }

    private fun resetControllerShortcut(slot: Int) {
        shortcutFlushJobs[slot]?.cancel()
        shortcutFlushJobs[slot] = null
        controllerShortcuts[slot].reset()
    }

    private fun resetController() {
        xboxButtonJob?.cancel()
        hideGuideTouchControls()
        gyro.stop();setDesktopCapture(false)
        controllerShortcuts.indices.forEach(::resetControllerShortcut)
        recoveryMenuShortcut.reset()
        recoveryMenuDeviceId = null
        usbShortcutHeld=0
        usbNavigation.clear();usbBlockedButtons=usbDirect.currentInput().buttons
        if(::touchView.isInitialized) touchView.releaseInputs()
        phoneState = GamepadState()
        phoneArmed = false
        controllers.reset()
        AndroidControllerMonitor.resetInputs()
        webrtcClient?.resetInput()
        rumble.enabled=false; rumble.stop()
    }

    private var joystickLayout: com.xcloud.tclnative.webrtc.JoystickLayout? = null

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (usbDirect.ownsAndroid(event.deviceId)) return true
        if (immediateJoystickForSession && reportTracker?.imagePerformance?.latency != null && event.action == MotionEvent.ACTION_MOVE &&
            event.isFromSource(InputDevice.SOURCE_JOYSTICK) && gameplayInputEnabled()) {
            return joystickMotion(event, observe = true)
        }
        AppControllerWindows.triggers(this).observe(event)
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE) && handleDesktopMouse(event)) return true
        if (event.action == MotionEvent.ACTION_MOVE && event.isFromSource(InputDevice.SOURCE_JOYSTICK) &&
            gameplayInputEnabled()) return joystickMotion(event, observe = false)
        return super.onGenericMotionEvent(event)
    }

    private fun joystickMotion(event: MotionEvent, observe: Boolean): Boolean {
        val receivedAt = android.os.SystemClock.uptimeMillis()
        val eventNs = eventTimeNs(event.eventTime, false)
        val device = event.device
        val layout = joystickLayout?.takeIf { it.matches(device, event.source) }
            ?: com.xcloud.tclnative.webrtc.JoystickLayout(device, event.source).also { joystickLayout = it }
        val axes = layout.read(event)
        if (observe) AppControllerWindows.triggers(this).observe(event, device, axes.leftTrigger, axes.rightTrigger)
        val slot = controllers.androidSlot(event.deviceId) ?: run {
            if (televisionInput && !AndroidGamepadPolicy.confirmsJoystick(axes)) return true
            controllerSlot(event.deviceId, event.source, confirmedGamepad = true) ?: return true
        }
        webrtcClient?.recordControllerEvent(event.eventTime, receivedAt, event.historySize, device?.name)
        controllers.updateAndroidMotion(slot, axes)
        touchView.physicalInput(controllers.physical(slot))
        publishGamepad(slot, eventNs = eventNs, inputDevice = device)
        return true
    }

    private fun gamepadButton(key: Int, event: KeyEvent): Int = when (key) {
        KeyEvent.KEYCODE_BUTTON_MODE -> ControllerRouter.XBOX_BUTTON
        KeyEvent.KEYCODE_BUTTON_START -> 4
        KeyEvent.KEYCODE_BUTTON_SELECT -> 8
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> 16
        KeyEvent.KEYCODE_ENTER -> if (televisionInput && event.device?.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC) 16 else 0
        KeyEvent.KEYCODE_BUTTON_B -> 32
        KeyEvent.KEYCODE_BUTTON_X -> 64
        KeyEvent.KEYCODE_BUTTON_Y -> 128
        KeyEvent.KEYCODE_DPAD_UP -> 256
        KeyEvent.KEYCODE_DPAD_DOWN -> 512
        KeyEvent.KEYCODE_DPAD_LEFT -> 1024
        KeyEvent.KEYCODE_DPAD_RIGHT -> 2048
        KeyEvent.KEYCODE_BUTTON_L1 -> 4096
        KeyEvent.KEYCODE_BUTTON_R1 -> 8192
        KeyEvent.KEYCODE_BUTTON_THUMBL -> 16384
        KeyEvent.KEYCODE_BUTTON_THUMBR -> 32768
        else -> 0
    }

    private fun dispatchGameplayButton(event: KeyEvent): Boolean {
        val mask = gamepadButton(event.keyCode, event)
        val down = event.action == KeyEvent.ACTION_DOWN
        if (mask == 0 || (!down && event.action != KeyEvent.ACTION_UP)) return false
        if (down && event.repeatCount > 0) {
            controllerPath.ignoredRepeat()
            return true
        }
        if (down && event.isCanceled) return true
        val eventNs = eventTimeNs(event.eventTime, true)
        // For a known player, avoid asking Android for the pad's supported
        // keys on every A or B press. Unassigned TV remotes still need proof.
        val slot = controllers.androidSlot(event.deviceId)
            ?: controllerSlot(event.deviceId, event.source, confirmedGamepad = down &&
                televisionInput && AndroidGamepadPolicy.confirmsGamepad(event), register = down) ?: return true
        if (down) touchView.physicalInput(GamepadState(buttons = mask))
        if (handleControllerShortcut(slot, mask, down, emitPulse = !event.isCanceled)) return true
        if (controllers.updateAndroidKey(slot, event.deviceId, event.keyCode, mask, down)) publishGamepad(slot, eventNs = eventNs)
        return true
    }

    private fun canOpenRecoveryMenu() = !sessionSaved && hasWindowFocus() && controlPanel.visibility==View.GONE &&
        transitionPanel.visibility!=View.VISIBLE && queuePanel.visibility!=View.VISIBLE && reloadTransmission!=null &&
        (transmissionRecovery?.phase==TransmissionRecoveryState.Phase.WAITING_RETRY ||
            transmissionRecovery?.phase==TransmissionRecoveryState.Phase.RELOADING)

    private fun dispatchRecoveryMenuButton(event: KeyEvent): Boolean {
        if (event.keyCode==KeyEvent.KEYCODE_F7 && event.device?.keyboardType==InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
            if (event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) showGameMenu()
            return true
        }
        val mask = gamepadButton(event.keyCode,event)
        if (mask!=ControllerShortcut.START && mask!=ControllerShortcut.SELECT) return false
        val down = event.action==KeyEvent.ACTION_DOWN
        if (!down && event.action!=KeyEvent.ACTION_UP || event.repeatCount>0 || (down && event.isCanceled)) return true
        if (down && recoveryMenuDeviceId==null) recoveryMenuDeviceId=event.deviceId
        if (recoveryMenuDeviceId!=event.deviceId) return true
        val update = recoveryMenuShortcut.change(mask,down,android.os.SystemClock.elapsedRealtime(),emitPulse=false)
        if (update.openMenu) {
            controllerPath.menuChord()
            showGameMenu()
        } else if (recoveryMenuShortcut.flushAtMs==null) recoveryMenuDeviceId=null
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) pressTalk(false)
        updateTalkButton()
        renderStatistics()
        updateJoystickDispatch()
        if (!hasFocus) {
            hideSessionTimeNotice()
            resetController()
        }
        else {
            reconcileDirectController()
            rumble.enabled=!screenOnly && !sessionSaved && !isInPictureInPictureMode && playbackSettings.rumble && webrtcClient!=null
            resumeAuxiliaryInput();resynchronizeUsbInput()
            ImmersiveWindow.apply(window,edgeToEdge=true)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if(transitionPanel.visibility==View.VISIBLE && (keyCode==KeyEvent.KEYCODE_BACK || keyCode==KeyEvent.KEYCODE_BUTTON_B)) {
            if(!transitionPanel.exiting && event.repeatCount==0) showExitDialog()
            return true
        }
        if(::touchView.isInitialized && touchView.isEditing && (keyCode==KeyEvent.KEYCODE_BACK || keyCode==KeyEvent.KEYCODE_BUTTON_B)) {
            if(event.repeatCount==0) touchView.cancelEditing()
            return true
        }
        if ((keyCode == KeyEvent.KEYCODE_INFO || keyCode == KeyEvent.KEYCODE_F10) &&
            transitionPanel.visibility!=View.VISIBLE && controlPanel.visibility == View.GONE && queuePanel.visibility != View.VISIBLE) {
            if (event.repeatCount == 0) {
                toggleStatistics()
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && controlPanel.visibility == View.GONE) {
            if(touchView.isEditing) { touchView.cancelEditing(); return true }
            if (queuePanel.visibility == View.VISIBLE) cancelPlayback() else if(event.repeatCount == 0) showGameMenu()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun updatePlaybackScreenAwake() {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (activityVisible && activeGame != null && !sessionSaved) window.addFlags(flag)
        else window.clearFlags(flag)
    }

    private fun syncGameplayNotificationCondition(inMiniPlayer: Boolean = isInPictureInPictureMode) {
        if (Build.VERSION.SDK_INT >= 29) {
            GameplayNotificationConditionProvider.setGameplayActive(
                activityResumed && transmissionReady && !sessionSaved && !inMiniPlayer
            )
        }
    }

    /** Reuse the pending device code after the browser returns. Never start a second poll here. */
    private fun restoreAccountScreen() {
        if (activeGame != null || isInPictureInPictureMode || isFinishing || isDestroyed) return
        if (transitionPanel.visibility == View.VISIBLE) return
        val login = loginView
        if (login != null) {
            if (login.parent == null && controlPanel.childCount == 0) {
                controlPanel.addView(login, LinearLayout.LayoutParams(-1, -1))
            }
            if (login.parent === controlPanel) {
                login.visibility = View.VISIBLE
                controlPanel.visibility = View.VISIBLE
                login.requestApplyInsets()
                login.requestLayout()
                login.invalidate()
            }
        } else if (controlPanel.visibility != View.VISIBLE || controlPanel.childCount == 0) {
            when {
                accountSwitchJob?.isActive == true -> renderSessionRestore()
                dashboard?.parent === controlPanel -> controlPanel.visibility = View.VISIBLE
                accountJob?.isActive == true || currentSession != null -> renderSessionRestore()
                else -> renderLoginMenu()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        val savedLanguage = com.xcloud.tclnative.i18n.AppLanguageStore(this).read()
        if (UiText.language != savedLanguage) {
            UiText.apply(this, savedLanguage)
            UiText.refresh(rootLayout)
        }
        restoreAccountScreen()
        updateTalkButton()
        syncGameplayNotificationCondition()
        offerCaptureDocument()
        if (!isInPictureInPictureMode) {
            miniPlayerSession = false
            setGamePresentation(gamePresentationActive)
            updateDataNetwork()
            if ((!holdingForFixedNetwork || !allowedDataNetwork()) &&
                transmissionRecovery?.phase in setOf(TransmissionRecoveryState.Phase.WAITING_RETRY,
                    TransmissionRecoveryState.Phase.SESSION_ENDED)) presentTransmissionInterruption()
        }
    }

    override fun onPause() {
        activityResumed = false
        syncStreamWifi()
        pressTalk(false)
        updateTalkButton()
        micCheck.close()
        externalPlayback?.enable(false)
        renderStatisticsOverlay()
        syncGameplayNotificationCondition()
        super.onPause()
    }

    override fun onStart() {
        super.onStart(); activityVisible=true; reportTracker?.setVisible(!sessionSaved)
        refreshPlayingDisplay()
        if (activeGame == null || sessionSaved) dashboard?.resumeArtworkIfPaused()
        if (!sessionSaved) { webrtcClient?.resumeAudio();webrtcClient?.setAudioForeground(!isInPictureInPictureMode) }
        usbRumble.setForeground(true);usbDirect.setForeground(true)
        rumble.enabled=!screenOnly && !sessionSaved && !isInPictureInPictureMode && playbackSettings.rumble && webrtcClient!=null
        updateJoystickDispatch()
        renderStatistics()
        if(activeGame==null && dashboard!=null && controlPanel.visibility==View.VISIBLE && transitionPanel.visibility!=View.VISIBLE) {
            refreshCloudPlaytime(dashboard!!)
            val signaling=currentSignaling; val library=gameLibrary
            if(signaling!=null && library!=null) refreshCloudHistory(dashboard!!,signaling,library)
        }
    }
    override fun onStop() {
        endPhonePairing()
        activityVisible = false
        reportReadJob?.cancel()
        stopGameRecording()
        if (miniPlayerSession && !isChangingConfigurations && activeGame != null) {
            miniPlayerSession = false
            cancelPlayback()
        }
        networkAnalysisDialog?.dismiss()
        restoreVideoOutput()
        dashboard?.pauseArtwork()
        hideSessionTimeNotice()
        dashboard?.closeServiceMenu()
        renderStatistics()
        videoVisibilityEpoch++
        shortcutSwitchDialog?.dismiss()
        friendsPanel?.close();friendsPanel=null
        val heldUsb=usbDirect.currentInput().buttons
        joystickDispatch.request(false);rumble.enabled=false;rumble.stop()
        usbRumble.setForeground(false);usbDirect.setForeground(false);usbNavigation.clear();resetController()
        usbBlockedButtons=heldUsb
        microphoneJob?.cancel();webrtcClient?.setAudioForeground(false)
        reportTracker?.setVisible(false);super.onStop()
    }

    override fun onDestroy() {
        if (::rootLayout.isInitialized) rootLayout.miniPlayer?.close()
        externalPlayback?.enable(false)
        endPhonePairing()
        activityVisible = false
        stopGameRecording()
        val closingRecording = recordingClosed
        if (observingDataNetwork) runCatching { connectivity?.unregisterNetworkCallback(dataNetworkCallback) }
        hideSessionTimeNotice()
        remotePlayPanel?.let { panel -> remotePlayPanel = null; panel.dialog.dismiss() }
        remotePlayReturn = null
        closeGameTools()
        shortcutSwitchDialog?.dismiss()
        friendsPanel?.close();friendsPanel=null
        joystickDispatch.request(false)
        playbackDisplay.restore()
        reportTracker?.finish(android.os.SystemClock.elapsedRealtime(),SessionEnd.APP_CLOSED,webrtcClient?.currentInputMetrics())
        postSessionDialog?.dismiss()
        startupFailureDialog?.dismiss()
        playback.cancel()
        clearPlaybackBindings()
        gyro.stop();setDesktopCapture(false);auxiliaryHandler.removeCallbacksAndMessages(null)
        val activityJobs = mainScope.coroutineContext.job
        activityJobs.cancel()
        (getSystemService(Context.INPUT_SERVICE) as InputManager).unregisterInputDeviceListener(deviceListener)
        rumble.enabled=false; rumble.stop()
        usbRumble.close();usbDirect.close();usbNavigation.clear()
        com.xcloud.tclnative.ui.dashboard.AppControllerWindows.clear(this)
        dashboard?.close()
        shortcutPosters.close()
        gameMenuDialog?.dismiss()
        loginView?.close()
        transitionPanel.close()
        queuePanel.close()
        videoRecoveryDialog?.dismiss();nativeTouchDialog?.dismiss()
        // A cancelled startup may still be returning from a native peer operation. Its owner
        // releases the track and transport first, while keeping the shared EGL context alive.
        CoroutineScope(Dispatchers.Main.immediate).launch {
            activityJobs.join()
            withTimeoutOrNull(2500L) { closingRecording?.await() }
            val cleanup = com.xcloud.tclnative.webrtc.MediaCleanup()
            cleanup.step("shared-egl") { surfaceRenderer.release() }
            android.util.Log.i("xCloudMedia", "ACTIVITY_RELEASE/ ${cleanup.diagnostics()}")
        }
        streamWifi.update(false, false)
        super.onDestroy()
    }
}
