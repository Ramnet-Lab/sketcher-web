package bg.smartsketcher.kids

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.smartsketcher.kids.ai.ParentAiService
import bg.smartsketcher.kids.ble.BleProjectorClient
import bg.smartsketcher.kids.ble.SketcherProtocol
import bg.smartsketcher.kids.drawing.BitmapTransform
import bg.smartsketcher.kids.drawing.CatalogItem
import bg.smartsketcher.kids.drawing.ColorGuideTheme
import bg.smartsketcher.kids.drawing.CustomDrawingStore
import bg.smartsketcher.kids.drawing.DrawingActivity
import bg.smartsketcher.kids.drawing.FrameTransform
import bg.smartsketcher.kids.drawing.PastelkiSvgRenderer
import bg.smartsketcher.kids.drawing.PhotoToSketchProcessor
import bg.smartsketcher.kids.drawing.VectorStepRenderer
import bg.smartsketcher.kids.drawing.WorksheetEntry
import bg.smartsketcher.kids.drawing.WorksheetImporter
import bg.smartsketcher.kids.server.DrawingSyncServer
import bg.smartsketcher.kids.ui.AppLanguage
import bg.smartsketcher.kids.ui.AppStrings
import bg.smartsketcher.kids.ui.BleDiagnosticsDialog
import bg.smartsketcher.kids.ui.LetterTracingScreen
import bg.smartsketcher.kids.ui.SoundFeedback
import bg.smartsketcher.kids.ui.SurpriseWheelDialog
import bg.smartsketcher.kids.update.GitHubAppUpdater
import bg.smartsketcher.kids.update.ReleaseUpdateInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private lateinit var bleClient: BleProjectorClient
    private lateinit var aiService: ParentAiService
    private lateinit var customStore: CustomDrawingStore
    private lateinit var syncServer: DrawingSyncServer
    private lateinit var soundFeedback: SoundFeedback
    private lateinit var appUpdater: GitHubAppUpdater
    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false
    private val libraryVersion = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bleClient = BleProjectorClient(applicationContext)
        aiService = ParentAiService(applicationContext)
        customStore = CustomDrawingStore(applicationContext)
        appUpdater = GitHubAppUpdater(applicationContext)
        soundFeedback = SoundFeedback().apply {
            enabled = aiService.isSoundEnabled()
        }

        bleClient.fastModeEnabled = aiService.isFastModeEnabled()
        bleClient.swapNextPrevButtons = aiService.isSwapButtonsEnabled()
        bleClient.autoReconnectEnabled = aiService.isAutoReconnectEnabled()
        bleClient.savedDeviceAddress = aiService.getLastProjectorAddress()
        bleClient.onDeviceConnected = { address, _ ->
            aiService.saveLastProjectorAddress(address)
        }

        syncServer = DrawingSyncServer(
            store = customStore,
            port = 8765,
            onLibraryChanged = {
                runOnUiThread { libraryVersion.intValue++ }
            },
        )
        runCatching { syncServer.start() }

        val initialLang = aiService.getLanguage()
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(initialLang.toLocale())
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }

        setContent {
            MaterialTheme {
                SmartSketcherApp(
                    bleClient = bleClient,
                    aiService = aiService,
                    customStore = customStore,
                    syncServer = syncServer,
                    soundFeedback = soundFeedback,
                    appUpdater = appUpdater,
                    libraryVersion = libraryVersion.intValue,
                    onLibraryMutated = { libraryVersion.intValue++ },
                    onLanguageApplied = { lang ->
                        if (tts != null) {
                            val res = tts?.setLanguage(lang.toLocale())
                            ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                        }
                    },
                    speakText = { text ->
                        if (ttsReady) {
                            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "step")
                        }
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        syncServer.stop()
        bleClient.disconnect()
        tts?.shutdown()
    }
}

private enum class Screen { HOME, PLAYER, LETTERS, WORKSHEETS, SETTINGS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SmartSketcherApp(
    bleClient: BleProjectorClient,
    aiService: ParentAiService,
    customStore: CustomDrawingStore,
    syncServer: DrawingSyncServer,
    soundFeedback: SoundFeedback,
    appUpdater: GitHubAppUpdater,
    libraryVersion: Int,
    onLibraryMutated: () -> Unit,
    onLanguageApplied: (AppLanguage) -> Unit,
    speakText: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var language by remember { mutableStateOf(aiService.getLanguage()) }
    val strings = remember(language) { AppStrings.forLang(language) }

    val updateLanguage: (AppLanguage) -> Unit = { next ->
        language = next
        aiService.setLanguage(next)
        onLanguageApplied(next)
    }

    // 10 hand-crafted favorite drawings + 641 MIT Pastelki SVGs + persistent custom drawings
    val bundledDrawings = remember { VectorStepRenderer.loadBundledDrawings(context) }
    val bundledMap = remember(bundledDrawings) { bundledDrawings.associateBy { it.id } }
    val defaultFavoriteIds = remember(bundledDrawings) { bundledDrawings.map { it.id }.toSet() }
    var favoriteIds by remember(defaultFavoriteIds) { mutableStateOf(aiService.getFavoriteIds(defaultFavoriteIds)) }
    val pastelkiItems = remember { PastelkiSvgRenderer.loadCatalog(context) }

    val customItems = remember(libraryVersion) { customStore.listCatalogItems() }
    val allCatalogItems = remember(bundledDrawings, pastelkiItems, customItems) {
        buildList {
            addAll(customItems)
            for (d in bundledDrawings) {
                add(
                    CatalogItem(
                        id = d.id,
                        titleBg = d.titleBg,
                        titleEn = d.titleEn,
                        categoryBg = "⭐ Любими",
                        categoryEn = "⭐ Favorites",
                        kind = CatalogItem.Kind.BUNDLED_VECTOR,
                    )
                )
            }
            addAll(pastelkiItems)
        }
    }

    val backStack = remember { mutableStateListOf(Screen.HOME) }
    val screen = backStack.last()
    val navigateTo: (Screen) -> Unit = { target ->
        if (backStack.lastOrNull() != target) {
            backStack.add(target)
        }
    }
    val popBack: () -> Unit = {
        if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        }
    }

    var backSwipeProgress by remember { mutableFloatStateOf(0f) }
    var backSwipeEdge by remember { mutableIntStateOf(0) }

    // Android 14/15 Predictive Back Gesture: interactively previews going back to previous screen
    // instead of exiting the app; when on HOME (stack size == 1), delegates to system back-to-home.
    PredictiveBackHandler(enabled = backStack.size > 1) { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                backSwipeProgress = backEvent.progress
                backSwipeEdge = backEvent.swipeEdge
            }
            popBack()
        } catch (_: CancellationException) {
            // User released swipe before threshold; stay on current screen
        } finally {
            backSwipeProgress = 0f
        }
    }

    var activeDrawing by remember { mutableStateOf<DrawingActivity?>(null) }
    var activeStepIdx by remember { mutableIntStateOf(0) }
    var frameTransform by remember { mutableStateOf(FrameTransform()) }
    var showFinalPreview by remember { mutableStateOf(false) }
    var showColorGuide by remember { mutableStateOf(false) }
    var colorGuideTheme by remember { mutableStateOf(ColorGuideTheme.ORIGINAL) }
    var renderedColorGuide by remember { mutableStateOf<Bitmap?>(null) }
    var pulseHighlight by remember { mutableStateOf(true) }
    var projectTrigger by remember { mutableIntStateOf(0) }
    var statusToast by remember { mutableStateOf<String?>(null) }
    var isGeneratingVoice by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<ReleaseUpdateInfo?>(null) }
    var dismissedUpdateTag by remember { mutableStateOf(appUpdater.getDismissedTag()) }

    // Silent, rate-limited (every 6h) GitHub Releases check on app launch
    LaunchedEffect(Unit) {
        if (appUpdater.shouldRunStartupAutoCheck()) {
            val res = appUpdater.checkForUpdate()
            if (res is GitHubAppUpdater.CheckResult.UpdateAvailable) {
                availableUpdate = res.release
            }
        }
    }

    val connState by bleClient.connectionState.collectAsState()
    val transferProgress by bleClient.transferProgress.collectAsState()
    val brightness by bleClient.brightness.collectAsState()
    val lastRawNotification by bleClient.lastRawNotification.collectAsState()
    val discoveredDevices by bleClient.discoveredDevices.collectAsState()
    val bleDebugLog by bleClient.debugLog.collectAsState()
    var showBleDiagnostics by remember { mutableStateOf(false) }

    val blePermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            scope.launch { bleClient.scanAndConnect() }
        } else {
            statusToast = strings.blePermissionNeeded
        }
    }

    val openDrawing: (DrawingActivity) -> Unit = { activity ->
        activeDrawing = activity
        activeStepIdx = 0
        frameTransform = FrameTransform()
        showFinalPreview = false
        showColorGuide = false
        colorGuideTheme = ColorGuideTheme.ORIGINAL
        renderedColorGuide = activity.colorGuideBitmap
        bleClient.clearDiffCache()
        navigateTo(Screen.PLAYER)
    }

    val openCatalogItem: (CatalogItem) -> Unit = { item ->
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                when (item.kind) {
                    CatalogItem.Kind.BUNDLED_VECTOR -> bundledMap[item.id]
                    CatalogItem.Kind.PASTELKI_SVG -> PastelkiSvgRenderer.renderActivityFromAsset(context, item)
                    CatalogItem.Kind.CUSTOM_LOCAL -> item.customDirId?.let { customStore.loadActivity(it) }
                }
            }
            if (loaded != null) {
                openDrawing(loaded)
            } else {
                statusToast = strings.loadDrawingFailed
            }
        }
    }

    // Unlocked voice microphone right on the Home screen (bilingual BG / EN)
    val homeSpeechLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
        if (!spoken.isNullOrBlank()) {
            scope.launch {
                isGeneratingVoice = true
                statusToast = "${strings.voiceHeardPrefix}: „$spoken“ — ${strings.voiceGenerating}"
                runCatching {
                    val generated = aiService.generateDrawing(spoken, lang = language)
                    withContext(Dispatchers.IO) {
                        customStore.saveDrawingActivity(generated, categoryBg = "✨ Мои рисунки")
                    }
                    onLibraryMutated()
                    generated
                }.onSuccess { activity ->
                    isGeneratingVoice = false
                    statusToast = null
                    openDrawing(activity)
                }.onFailure { err ->
                    isGeneratingVoice = false
                    statusToast = err.message ?: "${strings.errorPrefix}"
                }
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val created = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val bmp = BitmapFactory.decodeStream(stream) ?: return@use null
                            val act = PhotoToSketchProcessor.photoToTracingActivity(bmp)
                            customStore.saveDrawingActivity(act, categoryBg = "✨ Мои рисунки")
                            act
                        }
                    }.getOrNull()
                }
                if (created != null) {
                    onLibraryMutated()
                    openDrawing(created)
                } else {
                    statusToast = strings.photoOpenFailed
                }
            }
        }
    }

    // Play kid-friendly chime / celebration fanfare when stepping inside Player
    LaunchedEffect(activeDrawing, activeStepIdx, screen) {
        val drawing = activeDrawing ?: return@LaunchedEffect
        if (screen != Screen.PLAYER) return@LaunchedEffect
        if (drawing.steps.size > 1 && activeStepIdx == drawing.steps.lastIndex) {
            soundFeedback.playCelebration()
        } else if (activeStepIdx > 0) {
            soundFeedback.playStepChime()
        }
    }

    // Re-render full-color Magic Coloring Guide whenever the user taps a live palette swatch
    LaunchedEffect(activeDrawing, showColorGuide, colorGuideTheme) {
        val drawing = activeDrawing ?: return@LaunchedEffect
        if (!showColorGuide) return@LaunchedEffect
        renderedColorGuide = withContext(Dispatchers.Default) {
            when {
                colorGuideTheme == ColorGuideTheme.ORIGINAL && drawing.colorGuideBitmap != null ->
                    drawing.colorGuideBitmap
                drawing.sourceSvg != null ->
                    PastelkiSvgRenderer.renderColorGuideFromSvg(drawing.sourceSvg, colorGuideTheme)
                drawing.sourceVectorJson != null ->
                    VectorStepRenderer.renderColorGuideFromJson(drawing.sourceVectorJson, colorGuideTheme)
                        ?: drawing.colorGuideBitmap
                else -> drawing.colorGuideBitmap
            }
        }
    }

    // Project automatically whenever active drawing, step, transform, preview/color mode, or connection changes
    LaunchedEffect(
        activeDrawing,
        activeStepIdx,
        frameTransform,
        showFinalPreview,
        showColorGuide,
        renderedColorGuide,
        projectTrigger,
        connState,
        screen,
    ) {
        val drawing = activeDrawing ?: return@LaunchedEffect
        if (screen == Screen.PLAYER && connState is BleProjectorClient.ConnectionState.Connected) {
            val step = drawing.steps.getOrNull(activeStepIdx) ?: return@LaunchedEffect
            val colorBmp = renderedColorGuide ?: drawing.colorGuideBitmap
            val sourceBitmap = when {
                showColorGuide && colorBmp != null -> colorBmp
                showFinalPreview -> drawing.steps.last().bitmap
                else -> step.bitmap
            }
            val instr = if (language == AppLanguage.BG) step.instructionBg else step.instructionEn
            if (!showFinalPreview && !showColorGuide) speakText(instr)

            val transformed = withContext(Dispatchers.Default) {
                BitmapTransform.apply(sourceBitmap, frameTransform)
            }
            val allowPartial = activeStepIdx > 0 && frameTransform.isIdentity && !showFinalPreview && !showColorGuide
            val res = bleClient.sendBitmap(transformed, allowPartialDiff = allowPartial)
            if (transformed !== sourceBitmap) transformed.recycle()
            if (res.isFailure) {
                statusToast = res.exceptionOrNull()?.message
            }
        }
    }

    // Physical projector Next / Prev / Repeat buttons drive custom steps live
    LaunchedEffect(Unit) {
        bleClient.buttonEvents.collect { action ->
            val drawing = activeDrawing ?: return@collect
            if (screen != Screen.PLAYER) return@collect
            showFinalPreview = false
            showColorGuide = false
            when (action) {
                SketcherProtocol.ButtonAction.NEXT -> {
                    activeStepIdx = if (activeStepIdx + 1 < drawing.steps.size) activeStepIdx + 1 else 0
                    projectTrigger++
                }
                SketcherProtocol.ButtonAction.PREV -> {
                    activeStepIdx = (activeStepIdx - 1).coerceAtLeast(0)
                    projectTrigger++
                }
                SketcherProtocol.ButtonAction.REPEAT -> {
                    projectTrigger++
                }
            }
        }
    }

    val predictiveBackModifier = if (backSwipeProgress > 0f) {
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = backSwipeProgress.coerceIn(0f, 1f)
                val scale = 1f - 0.08f * p
                scaleX = scale
                scaleY = scale
                val dir = if (backSwipeEdge == 0) 1f else -1f
                translationX = dir * 32.dp.toPx() * p
                alpha = 1f - 0.12f * p
            }
            .clip(RoundedCornerShape((24f * backSwipeProgress).dp))
    } else {
        Modifier.fillMaxSize()
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFFEDE7F6))) {
        Box(modifier = predictiveBackModifier) {
            when (screen) {
                Screen.HOME -> HomeScreen(
                    language = language,
                    strings = strings,
                    allItems = allCatalogItems,
                    favoriteIds = favoriteIds,
                    bundledMap = bundledMap,
                    customStore = customStore,
                    soundFeedback = soundFeedback,
                    connState = connState,
                    syncUrl = syncServer.endpointUrl(),
                    isGeneratingVoice = isGeneratingVoice,
                    statusToast = statusToast,
                    availableUpdate = availableUpdate?.takeIf { it.tagName != dismissedUpdateTag },
                    onDismissUpdate = { tag ->
                        dismissedUpdateTag = tag
                        appUpdater.dismissTag(tag)
                    },
                    onOpenUpdateInSettings = { navigateTo(Screen.SETTINGS) },
                    onToggleLanguage = { updateLanguage(if (language == AppLanguage.BG) AppLanguage.EN else AppLanguage.BG) },
                    onToggleFavorite = { id -> favoriteIds = aiService.toggleFavorite(id, favoriteIds) },
                    onConnectClick = { blePermissionLauncher.launch(blePermissions) },
                    onDisconnectClick = { bleClient.disconnect() },
                    onOpenBleDiagnostics = { showBleDiagnostics = true },
                    onVoiceClick = {
                        statusToast = null
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.localeTag)
                            putExtra(RecognizerIntent.EXTRA_PROMPT, strings.voicePrompt)
                        }
                        runCatching { homeSpeechLauncher.launch(intent) }
                            .onFailure { statusToast = strings.voiceUnavailable }
                    },
                    onSelectItem = openCatalogItem,
                    onOpenLetters = { navigateTo(Screen.LETTERS) },
                    onOpenWorksheets = { navigateTo(Screen.WORKSHEETS) },
                    onPickPhoto = { photoPicker.launch("image/*") },
                    onOpenSettings = { navigateTo(Screen.SETTINGS) },
                )

                Screen.PLAYER -> {
                    val drawing = activeDrawing
                    if (drawing == null) {
                        popBack()
                    } else {
                        StepPlayerScreen(
                            language = language,
                            strings = strings,
                            drawing = drawing,
                            stepIdx = activeStepIdx,
                            frameTransform = frameTransform,
                            showFinalPreview = showFinalPreview,
                            showColorGuide = showColorGuide,
                            colorGuideTheme = colorGuideTheme,
                            colorGuideBitmap = renderedColorGuide ?: drawing.colorGuideBitmap,
                            pulseHighlight = pulseHighlight,
                            connState = connState,
                            transferProgress = transferProgress,
                            brightness = brightness,
                            lastRawNotification = lastRawNotification,
                            onBackHome = popBack,
                            onConnectClick = { blePermissionLauncher.launch(blePermissions) },
                            onOpenBleDiagnostics = { showBleDiagnostics = true },
                            onPrev = {
                                showFinalPreview = false
                                showColorGuide = false
                                activeStepIdx = (activeStepIdx - 1).coerceAtLeast(0)
                            },
                            onNext = {
                                showFinalPreview = false
                                showColorGuide = false
                                activeStepIdx = (activeStepIdx + 1).coerceAtMost(drawing.steps.lastIndex)
                            },
                            onRepeat = {
                                val step = drawing.steps[activeStepIdx]
                                val instr = if (language == AppLanguage.BG) step.instructionBg else step.instructionEn
                                speakText(instr)
                                bleClient.clearDiffCache()
                                projectTrigger++
                            },
                            onSpeak = {
                                val step = drawing.steps[activeStepIdx]
                                speakText(if (language == AppLanguage.BG) step.instructionBg else step.instructionEn)
                            },
                            onTransformChange = { next ->
                                frameTransform = next
                                bleClient.clearDiffCache()
                            },
                            onToggleFinalPreview = {
                                showColorGuide = false
                                showFinalPreview = !showFinalPreview
                                bleClient.clearDiffCache()
                            },
                            onToggleColorGuide = {
                                showFinalPreview = false
                                showColorGuide = !showColorGuide
                                bleClient.clearDiffCache()
                            },
                            onSelectColorTheme = { nextTheme ->
                                colorGuideTheme = nextTheme
                                showFinalPreview = false
                                showColorGuide = true
                                bleClient.clearDiffCache()
                            },
                            onTogglePulse = { pulseHighlight = !pulseHighlight },
                            onBrightnessChange = { br -> scope.launch { bleClient.setBrightness(br) } },
                        )
                    }
                }

                Screen.LETTERS -> LetterTracingScreen(
                    language = language,
                    strings = strings,
                    onBack = popBack,
                    onOpenTracing = openDrawing,
                )

                Screen.WORKSHEETS -> WorksheetBrowserScreen(
                    strings = strings,
                    customStore = customStore,
                    onBack = popBack,
                    onImported = { activity ->
                        onLibraryMutated()
                        openDrawing(activity)
                    },
                )

                Screen.SETTINGS -> SettingsAndSyncScreen(
                    language = language,
                    strings = strings,
                    aiService = aiService,
                    bleClient = bleClient,
                    soundFeedback = soundFeedback,
                    appUpdater = appUpdater,
                    initialUpdate = availableUpdate,
                    onUpdateDiscovered = { availableUpdate = it },
                    customStore = customStore,
                    syncServer = syncServer,
                    libraryVersion = libraryVersion,
                    onLanguageChange = updateLanguage,
                    onBack = popBack,
                    onLibraryMutated = onLibraryMutated,
                    onOpenDrawing = openDrawing,
                )
            }
        }
    }

    if (showBleDiagnostics) {
        BleDiagnosticsDialog(
            strings = strings,
            devices = discoveredDevices,
            debugLog = bleDebugLog,
            onScanNearby = { bleClient.scanNearbyDevices() },
            onConnectAddress = { addr, name ->
                scope.launch { bleClient.connectByAddress(addr, name) }
            },
            onDismiss = { showBleDiagnostics = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    language: AppLanguage,
    strings: AppStrings,
    allItems: List<CatalogItem>,
    favoriteIds: Set<String>,
    bundledMap: Map<String, DrawingActivity>,
    customStore: CustomDrawingStore,
    soundFeedback: SoundFeedback,
    connState: BleProjectorClient.ConnectionState,
    syncUrl: String,
    isGeneratingVoice: Boolean,
    statusToast: String?,
    availableUpdate: ReleaseUpdateInfo?,
    onDismissUpdate: (String) -> Unit,
    onOpenUpdateInSettings: () -> Unit,
    onToggleLanguage: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onOpenBleDiagnostics: () -> Unit,
    onVoiceClick: () -> Unit,
    onSelectItem: (CatalogItem) -> Unit,
    onOpenLetters: () -> Unit,
    onOpenWorksheets: () -> Unit,
    onPickPhoto: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    // Stable logical category keys so switching BG <-> EN preserves the user's selected chip!
    val categories = remember(allItems, language) {
        val ordered = mutableListOf(
            "CAT_FAV" to strings.catFavorites,
            "CAT_CUSTOM" to strings.catMyDrawings,
            "CAT_ALL" to strings.catAll,
        )
        val seen = HashSet<String>()
        for (item in allItems) {
            if (item.kind == CatalogItem.Kind.PASTELKI_SVG && seen.add(item.categoryBg)) {
                ordered.add(item.categoryBg to item.displayCategory(language))
            }
        }
        ordered
    }
    var selectedCategoryKey by remember { mutableStateOf("CAT_FAV") }
    var searchQuery by remember { mutableStateOf("") }
    var showSurpriseWheel by remember { mutableStateOf(false) }

    val visibleItems = remember(allItems, favoriteIds, selectedCategoryKey, searchQuery) {
        val q = searchQuery.trim().lowercase()
        allItems.filter { item ->
            val catMatch = if (q.isNotEmpty() || selectedCategoryKey == "CAT_ALL") {
                true
            } else {
                when (selectedCategoryKey) {
                    "CAT_FAV" -> item.id in favoriteIds
                    "CAT_CUSTOM" -> item.kind == CatalogItem.Kind.CUSTOM_LOCAL
                    else -> item.categoryBg == selectedCategoryKey
                }
            }
            val textMatch = q.isEmpty() ||
                item.titleBg.lowercase().contains(q) ||
                item.titleEn.lowercase().contains(q)
            catMatch && textMatch
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "${strings.appTitle} (${allItems.size})",
                        fontWeight = FontWeight.Bold,
                        fontSize = 19.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFFFFF3E0),
                    titleContentColor = Color(0xFF4A148C),
                ),
                actions = {
                    OutlinedButton(
                        onClick = onToggleLanguage,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Text(
                            if (language == AppLanguage.BG) "BG" else "EN",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF6A1B9A),
                        )
                    }
                    IconButton(onClick = onOpenWorksheets) {
                        Icon(
                            Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = strings.btnWorksheets,
                            tint = Color(0xFF6A1B9A),
                        )
                    }
                    IconButton(onClick = onPickPhoto) {
                        Icon(
                            Icons.Default.PhotoLibrary,
                            contentDescription = strings.btnPhoto,
                            tint = Color(0xFF6A1B9A),
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = strings.btnSettings,
                            tint = Color(0xFF6A1B9A),
                        )
                    }
                },
            )
        },
        containerColor = Color(0xFFFFFBF5),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            if (availableUpdate != null) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFE3F2FD)),
                    border = BorderStroke(1.5.dp, Color(0xFF42A5F5)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = Color(0xFF1565C0))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            strings.updateBannerText(availableUpdate.tagName),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = Color(0xFF0D47A1),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { onDismissUpdate(availableUpdate.tagName) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Text(strings.updateLaterBtn, fontSize = 12.sp)
                        }
                        Spacer(Modifier.width(6.dp))
                        Button(
                            onClick = onOpenUpdateInSettings,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2)),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Text(strings.updateActionBtn, fontSize = 12.sp)
                        }
                    }
                }
            }
            ProjectorStatusBanner(
                strings = strings,
                connState = connState,
                onConnectClick = onConnectClick,
                onDisconnectClick = onDisconnectClick,
                onOpenDiagnostics = onOpenBleDiagnostics,
            )

            Spacer(Modifier.height(10.dp))

            // BIG UNLOCKED VOICE BUTTON RIGHT ON THE HOME SCREEN
            Button(
                onClick = onVoiceClick,
                enabled = !isGeneratingVoice,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE91E63)),
            ) {
                if (isGeneratingVoice) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        color = Color.White,
                        strokeWidth = 3.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(strings.voiceGenerating, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                } else {
                    Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(strings.voiceButton, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(8.dp))

            // PLAYFUL KID ACTION ROW: Surprise Me! Spin Wheel + Write My Name & АБВ/ABC Studio
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { showSurpriseWheel = true },
                    enabled = allItems.isNotEmpty(),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF8F00)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) {
                    Text(
                        strings.btnSurpriseMe,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = onOpenLetters,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00897B)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) {
                    Text(
                        strings.btnLettersStudio,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!statusToast.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    statusToast,
                    color = Color(0xFF6A1B9A),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text(strings.searchPlaceholder) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((key, label) in categories) {
                    FilterChip(
                        selected = selectedCategoryKey == key && searchQuery.isBlank(),
                        onClick = {
                            searchQuery = ""
                            selectedCategoryKey = key
                        },
                        label = { Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) },
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            if (visibleItems.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        when {
                            searchQuery.isNotBlank() -> strings.emptySearch
                            selectedCategoryKey == "CAT_CUSTOM" -> strings.emptyMyDrawings(syncUrl)
                            selectedCategoryKey == "CAT_FAV" -> strings.emptyFavorites
                            else -> strings.emptySearch
                        },
                        textAlign = TextAlign.Center,
                        color = Color(0xFF7B1FA2),
                        fontSize = 16.sp,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    contentPadding = PaddingValues(bottom = 20.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(visibleItems, key = { it.id }) { item ->
                        CatalogDrawingCard(
                            language = language,
                            strings = strings,
                            item = item,
                            isFavorite = item.id in favoriteIds,
                            bundledMap = bundledMap,
                            customStore = customStore,
                            onToggleFavorite = { onToggleFavorite(item.id) },
                            onClick = { onSelectItem(item) },
                        )
                    }
                }
            }
        }
    }

    if (showSurpriseWheel) {
        SurpriseWheelDialog(
            language = language,
            strings = strings,
            categoryItems = visibleItems,
            allItems = allItems,
            bundledMap = bundledMap,
            customStore = customStore,
            soundFeedback = soundFeedback,
            onDismiss = { showSurpriseWheel = false },
            onPickWinner = { chosen ->
                showSurpriseWheel = false
                onSelectItem(chosen)
            },
        )
    }
}

@Composable
private fun CatalogDrawingCard(
    language: AppLanguage,
    strings: AppStrings,
    item: CatalogItem,
    isFavorite: Boolean,
    bundledMap: Map<String, DrawingActivity>,
    customStore: CustomDrawingStore,
    onToggleFavorite: () -> Unit,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val title = item.displayTitle(language)
    val thumbnail by produceState<Bitmap?>(initialValue = null, key1 = item.id) {
        value = withContext(Dispatchers.IO) {
            when (item.kind) {
                CatalogItem.Kind.BUNDLED_VECTOR -> bundledMap[item.id]?.thumbnail
                CatalogItem.Kind.PASTELKI_SVG -> PastelkiSvgRenderer.getOrRenderThumbnail(context, item)
                CatalogItem.Kind.CUSTOM_LOCAL -> item.customDirId?.let { customStore.loadThumbnail(it) }
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(2.dp, if (isFavorite) Color(0xFFFFB300) else Color(0xFFFFCC80)),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(160f / 128f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = thumbnail
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = title,
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.None,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                }

                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xCCFFFFFF)),
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                        contentDescription = if (isFavorite) strings.favoriteRemoveDesc else strings.favoriteAddDesc,
                        tint = if (isFavorite) Color(0xFFFFB300) else Color(0xFF9E9E9E),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF4A148C),
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ProjectorStatusBanner(
    strings: AppStrings,
    connState: BleProjectorClient.ConnectionState,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    val isConnected = connState is BleProjectorClient.ConnectionState.Connected
    val bgColor = when (connState) {
        is BleProjectorClient.ConnectionState.Connected -> Color(0xFFE8F5E9)
        is BleProjectorClient.ConnectionState.Reconnecting -> Color(0xFFFFF8E1)
        is BleProjectorClient.ConnectionState.Error -> Color(0xFFFFEBEE)
        else -> Color(0xFFEDE7F6)
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(
                    if (isConnected) Icons.Default.BluetoothConnected else Icons.Default.Bluetooth,
                    contentDescription = null,
                    tint = if (isConnected) Color(0xFF2E7D32) else Color(0xFF5E35B1),
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.width(8.dp))
                val label = when (connState) {
                    BleProjectorClient.ConnectionState.Disconnected -> strings.bleDisconnected
                    BleProjectorClient.ConnectionState.Scanning -> strings.bleScanning
                    is BleProjectorClient.ConnectionState.Connecting -> strings.bleConnecting(connState.deviceName)
                    is BleProjectorClient.ConnectionState.Reconnecting ->
                        strings.bleReconnecting(connState.deviceName, connState.attempt, connState.maxAttempts)
                    is BleProjectorClient.ConnectionState.Connected -> strings.bleConnected(connState.deviceName)
                    is BleProjectorClient.ConnectionState.Error -> connState.messageBg
                }
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF212121))
            }
            IconButton(
                onClick = onOpenDiagnostics,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    Icons.Default.Search,
                    contentDescription = strings.bleDiagTitle,
                    tint = Color(0xFF5E35B1),
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            if (isConnected) {
                OutlinedButton(
                    onClick = onDisconnectClick,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text(strings.btnDisconnect)
                }
            } else {
                Button(
                    onClick = onConnectClick,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7B1FA2)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text(strings.btnConnect)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StepPlayerScreen(
    language: AppLanguage,
    strings: AppStrings,
    drawing: DrawingActivity,
    stepIdx: Int,
    frameTransform: FrameTransform,
    showFinalPreview: Boolean,
    showColorGuide: Boolean,
    colorGuideTheme: ColorGuideTheme,
    colorGuideBitmap: Bitmap?,
    pulseHighlight: Boolean,
    connState: BleProjectorClient.ConnectionState,
    transferProgress: BleProjectorClient.TransferProgress,
    brightness: Int,
    lastRawNotification: String,
    onBackHome: () -> Unit,
    onConnectClick: () -> Unit,
    onOpenBleDiagnostics: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onRepeat: () -> Unit,
    onSpeak: () -> Unit,
    onTransformChange: (FrameTransform) -> Unit,
    onToggleFinalPreview: () -> Unit,
    onToggleColorGuide: () -> Unit,
    onSelectColorTheme: (ColorGuideTheme) -> Unit,
    onTogglePulse: () -> Unit,
    onBrightnessChange: (Int) -> Unit,
) {
    val step = drawing.steps[stepIdx]
    val total = drawing.steps.size
    val isFinalStep = total > 1 && stepIdx == drawing.steps.lastIndex
    val title = if (language == AppLanguage.BG) drawing.titleBg else drawing.titleEn
    val instruction = if (language == AppLanguage.BG) step.instructionBg else step.instructionEn

    val sourceBitmap = when {
        showColorGuide && colorGuideBitmap != null -> colorGuideBitmap
        showFinalPreview -> drawing.steps.last().bitmap
        else -> step.bitmap
    }
    val displayBitmap = remember(sourceBitmap, frameTransform) {
        BitmapTransform.apply(sourceBitmap, frameTransform)
    }

    // Subtle live trace pulse border for the active new-line step
    val infiniteTransition = rememberInfiniteTransition(label = "tracePulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulseAlpha",
    )
    val frameBorderColor = when {
        showColorGuide -> Color(0xFFE91E63)
        showFinalPreview -> Color(0xFF2E7D32)
        pulseHighlight && stepIdx > 0 -> Color(0xFFE51414).copy(alpha = pulseAlpha)
        else -> Color(0xFFCE93D8)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "$title (${step.stepNumber}/$total)",
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBackHome) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.btnBack)
                    }
                },
                actions = {
                    IconButton(onClick = onSpeak) {
                        Icon(
                            Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = strings.btnSpeak,
                            tint = Color(0xFF6A1B9A),
                        )
                    }
                    IconButton(onClick = onRepeat) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = strings.btnRepeat,
                            tint = Color(0xFF6A1B9A),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFFFF3E0)),
            )
        },
        containerColor = Color(0xFFFFFBF5),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (connState !is BleProjectorClient.ConnectionState.Connected) {
                ProjectorStatusBanner(
                    strings = strings,
                    connState = connState,
                    onConnectClick = onConnectClick,
                    onDisconnectClick = {},
                    onOpenDiagnostics = onOpenBleDiagnostics,
                )
                Spacer(Modifier.height(8.dp))
            }

            // Final-step kid celebration banner + one-tap Magic Coloring Guide CTA
            AnimatedVisibility(visible = isFinalStep && !showFinalPreview && !showColorGuide) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1)),
                    border = BorderStroke(2.dp, Color(0xFFFFB300)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            strings.celebrationTitle,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp,
                            color = Color(0xFFE65100),
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            strings.celebrationSubtitle,
                            fontSize = 13.sp,
                            color = Color(0xFF6D4C41),
                            textAlign = TextAlign.Center,
                        )
                        if (drawing.hasColorGuide) {
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = onToggleColorGuide,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE91E63)),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                                modifier = Modifier.height(38.dp),
                            ) {
                                Icon(Icons.Default.Palette, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(strings.colorGuideCta, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Preview card with live trace-pulse border
            Card(
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(if (pulseHighlight && stepIdx > 0) 4.dp else 3.dp, frameBorderColor),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                Box(modifier = Modifier.fillMaxSize().padding(10.dp), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = displayBitmap.asImageBitmap(),
                        contentDescription = instruction,
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.None,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            // Compact Trace-Assist toolbar: Zoom -, Zoom +, Rotate 90, Final Preview, Pulse
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { onTransformChange(frameTransform.zoomedOut()) },
                    enabled = frameTransform.scale > FrameTransform.MIN_SCALE + 0.01f,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Default.ZoomOut, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Text(
                    "${(frameTransform.scale * 100).roundToInt()}%",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF4A148C),
                )
                OutlinedButton(
                    onClick = { onTransformChange(frameTransform.zoomedIn()) },
                    enabled = frameTransform.scale < FrameTransform.MAX_SCALE - 0.01f,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Default.ZoomIn, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                OutlinedButton(
                    onClick = { onTransformChange(frameTransform.rotatedCw()) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                    if (frameTransform.rotationDeg != 0) {
                        Spacer(Modifier.width(3.dp))
                        Text("${frameTransform.rotationDeg}°", fontSize = 12.sp)
                    }
                }
                if (!frameTransform.isIdentity) {
                    OutlinedButton(
                        onClick = { onTransformChange(frameTransform.reset()) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(strings.transformReset, fontSize = 12.sp)
                    }
                }
                if (drawing.hasColorGuide) {
                    FilterChip(
                        selected = showColorGuide,
                        onClick = onToggleColorGuide,
                        leadingIcon = { Icon(Icons.Default.Palette, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(strings.colorGuideChip, fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                    )
                }
                FilterChip(
                    selected = showFinalPreview,
                    onClick = onToggleFinalPreview,
                    leadingIcon = { Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(if (showFinalPreview) strings.previewStepLabel else strings.previewFinalLabel, fontSize = 12.sp) },
                )
                FilterChip(
                    selected = pulseHighlight,
                    onClick = onTogglePulse,
                    leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(strings.pulseHighlightLabel, fontSize = 12.sp) },
                )
            }

            // Live 6-swatch Magic Coloring Guide palette strip when Color Guide is active
            val supportsDynamicThemes = drawing.sourceSvg != null || drawing.sourceVectorJson != null
            AnimatedVisibility(visible = showColorGuide && supportsDynamicThemes) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        strings.colorGuideHint,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFAD1457),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (theme in ColorGuideTheme.entries) {
                            val label = if (language == AppLanguage.BG) theme.labelBg else theme.labelEn
                            FilterChip(
                                selected = colorGuideTheme == theme,
                                onClick = { onSelectColorTheme(theme) },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(Color(theme.swatchArgb)),
                                    )
                                },
                                label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            if (transferProgress.active && transferProgress.totalSlices > 0) {
                val frac = transferProgress.currentSlice.toFloat() / transferProgress.totalSlices
                LinearProgressIndicator(
                    progress = { frac },
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                    color = Color(0xFF8E24AA),
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    if (transferProgress.isPartialUpdate) strings.sendingPartial else strings.sendingFull,
                    fontSize = 12.sp,
                    color = Color(0xFF6A1B9A),
                )
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFF3E5F5)),
                modifier = Modifier.fillMaxWidth().clickable(onClick = onSpeak),
            ) {
                Text(
                    text = instruction,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF4A148C),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                )
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onPrev,
                    enabled = stepIdx > 0,
                    modifier = Modifier.weight(1f).height(66.dp),
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFA726)),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.btnBack, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = onNext,
                    enabled = stepIdx < total - 1,
                    modifier = Modifier.weight(1f).height(66.dp),
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF66BB6A)),
                ) {
                    Text(strings.btnNext, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(28.dp))
                }
            }

            if (connState is BleProjectorClient.ConnectionState.Connected) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.WbSunny, contentDescription = strings.brightnessLabel, tint = Color(0xFFF57C00))
                    Spacer(Modifier.width(8.dp))
                    Slider(
                        value = brightness.toFloat(),
                        onValueChange = { onBrightnessChange(it.toInt()) },
                        valueRange = SketcherProtocol.MIN_BRIGHTNESS.toFloat()..SketcherProtocol.MAX_BRIGHTNESS.toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    buildString {
                        append(strings.projectorButtonsActive)
                        if (lastRawNotification.isNotBlank()) append(" • BLE: $lastRawNotification")
                    },
                    fontSize = 11.sp,
                    color = Color(0xFF2E7D32),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorksheetBrowserScreen(
    strings: AppStrings,
    customStore: CustomDrawingStore,
    onBack: () -> Unit,
    onImported: (DrawingActivity) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<WorksheetEntry>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var directUrl by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    val filtered = remember(entries, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) entries else entries.filter { it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(strings.worksheetsTitle, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.btnBack)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFFFF3E0)),
            )
        },
        containerColor = Color(0xFFFFFBF5),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(strings.worksheetsSourceCredit, fontSize = 13.sp, color = Color(0xFF5D4037))

            Button(
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        status = strings.worksheetsLoadingCatalog
                        runCatching { WorksheetImporter.fetchThinkabaraCatalog() }
                            .onSuccess { list ->
                                entries = list
                                status = null
                            }
                            .onFailure { err ->
                                status = "${strings.errorPrefix}: ${err.message}"
                            }
                        busy = false
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7B1FA2)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(strings.worksheetsLoadCatalog, fontWeight = FontWeight.Bold)
            }

            // Direct worksheet image or tutorial URL extractor
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = directUrl,
                    onValueChange = { directUrl = it },
                    placeholder = { Text(strings.worksheetsDirectUrlPlaceholder, fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = !busy && directUrl.isNotBlank(),
                    onClick = {
                        scope.launch {
                            busy = true
                            status = strings.worksheetsExtracting(directUrl.substringAfterLast('/'))
                            runCatching {
                                val act = WorksheetImporter.importWorksheetFromUrl(directUrl)
                                withContext(Dispatchers.IO) { customStore.saveDrawingActivity(act) }
                                act
                            }.onSuccess { act ->
                                directUrl = ""
                                status = null
                                onImported(act)
                            }.onFailure { err ->
                                status = "${strings.errorPrefix}: ${err.message}"
                            }
                            busy = false
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = strings.worksheetsImportUrlButton)
                }
            }

            if (busy || !status.isNullOrBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (busy) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    if (!status.isNullOrBlank()) {
                        Text(status!!, color = Color(0xFF6A1B9A), fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    }
                }
            }

            if (entries.isNotEmpty()) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text(strings.worksheetsSearchPlaceholder) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filtered, key = { it.url }) { entry ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            border = BorderStroke(1.5.dp, Color(0xFFE1BEE7)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !busy) {
                                    scope.launch {
                                        busy = true
                                        status = strings.worksheetsExtracting(entry.title)
                                        runCatching {
                                            val act = WorksheetImporter.importWorksheetFromUrl(entry.url, entry.title)
                                            withContext(Dispatchers.IO) { customStore.saveDrawingActivity(act) }
                                            act
                                        }.onSuccess { act ->
                                            status = null
                                            onImported(act)
                                        }.onFailure { err ->
                                            status = "${strings.errorPrefix}: ${err.message}"
                                        }
                                        busy = false
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    entry.title,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = Color(0xFF4A148C),
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color(0xFF7B1FA2))
                            }
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        strings.worksheetsEmptyHint,
                        textAlign = TextAlign.Center,
                        color = Color(0xFF7B1FA2),
                        fontSize = 15.sp,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsAndSyncScreen(
    language: AppLanguage,
    strings: AppStrings,
    aiService: ParentAiService,
    bleClient: BleProjectorClient,
    soundFeedback: SoundFeedback,
    appUpdater: GitHubAppUpdater,
    initialUpdate: ReleaseUpdateInfo?,
    onUpdateDiscovered: (ReleaseUpdateInfo?) -> Unit,
    customStore: CustomDrawingStore,
    syncServer: DrawingSyncServer,
    libraryVersion: Int,
    onLanguageChange: (AppLanguage) -> Unit,
    onBack: () -> Unit,
    onLibraryMutated: () -> Unit,
    onOpenDrawing: (DrawingActivity) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var apiKey by remember { mutableStateOf(aiService.getApiKey()) }
    var fastMode by remember { mutableStateOf(aiService.isFastModeEnabled()) }
    var swapButtons by remember { mutableStateOf(aiService.isSwapButtonsEnabled()) }
    var autoReconnect by remember { mutableStateOf(aiService.isAutoReconnectEnabled()) }
    var soundEnabled by remember { mutableStateOf(aiService.isSoundEnabled()) }
    var serverEnabled by remember { mutableStateOf(syncServer.isRunning) }
    var endpointUrl by remember { mutableStateOf(syncServer.endpointUrl()) }
    var remotePackUrl by remember { mutableStateOf("") }
    var ideaText by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    var updateRelease by remember { mutableStateOf(initialUpdate) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var updateChecking by remember { mutableStateOf(false) }
    var updateDownloading by remember { mutableStateOf(false) }
    var updateProgressPct by remember { mutableIntStateOf(0) }
    var downloadedApkFile by remember { mutableStateOf<File?>(null) }

    val customMeta = remember(libraryVersion) { customStore.listStoredMeta() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(strings.settingsTitle, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.btnBack)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFEDE7F6)),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 0. Language switcher (BG / EN)
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFF3E5F5))) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(strings.languageLabel, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = language == AppLanguage.BG,
                            onClick = { onLanguageChange(AppLanguage.BG) },
                            label = { Text("🇧🇬 Български") },
                        )
                        FilterChip(
                            selected = language == AppLanguage.EN,
                            onClick = { onLanguageChange(AppLanguage.EN) },
                            label = { Text("🇬🇧 English") },
                        )
                    }
                }
            }

            // 0b. Self-Update via GitHub Releases (HTTPS allowlist + SHA-256 verified)
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE3F2FD))) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = Color(0xFF1565C0))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            strings.updateCardTitle(BuildConfig.VERSION_NAME),
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF0D47A1),
                        )
                    }

                    val rel = updateRelease
                    if (rel != null) {
                        val sizeMb = String.format("%.1f", rel.apkSizeBytes / (1024.0 * 1024.0))
                        Text(
                            strings.updateAvailableSummary(rel.tagName, sizeMb),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF1565C0),
                        )
                        if (rel.releaseNotes.isNotBlank()) {
                            Text(
                                rel.releaseNotes.take(280),
                                fontSize = 12.sp,
                                color = Color(0xFF37474F),
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (updateDownloading) {
                        LinearProgressIndicator(
                            progress = { updateProgressPct / 100f },
                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                            color = Color(0xFF1976D2),
                        )
                        Text(strings.updateDownloading(updateProgressPct), fontSize = 12.sp, color = Color(0xFF1565C0))
                    } else if (!updateStatus.isNullOrBlank()) {
                        Text(updateStatus!!, fontSize = 13.sp, color = Color(0xFF1B5E20))
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            enabled = !updateChecking && !updateDownloading,
                            onClick = {
                                scope.launch {
                                    updateChecking = true
                                    updateStatus = strings.updateChecking
                                    when (val res = appUpdater.checkForUpdate()) {
                                        is GitHubAppUpdater.CheckResult.UpdateAvailable -> {
                                            updateRelease = res.release
                                            onUpdateDiscovered(res.release)
                                            updateStatus = null
                                        }
                                        is GitHubAppUpdater.CheckResult.UpToDate -> {
                                            updateRelease = null
                                            onUpdateDiscovered(null)
                                            updateStatus = strings.updateUpToDate(res.currentVersion)
                                        }
                                        is GitHubAppUpdater.CheckResult.NoApkInLatestRelease -> {
                                            updateStatus = strings.updateNoApkHint(res.latestTag)
                                        }
                                        is GitHubAppUpdater.CheckResult.Error -> {
                                            updateStatus = "${strings.errorPrefix}: ${res.message}"
                                        }
                                    }
                                    updateChecking = false
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(strings.updateCheckBtn, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }

                        if (rel != null) {
                            Button(
                                enabled = !updateChecking && !updateDownloading,
                                onClick = {
                                    scope.launch {
                                        val existing = downloadedApkFile?.takeIf { it.exists() }
                                        val apkFile = if (existing != null) {
                                            existing
                                        } else {
                                            updateDownloading = true
                                            updateProgressPct = 0
                                            updateStatus = null
                                            val dl = appUpdater.downloadAndVerifyApk(rel) { done, total ->
                                                if (total > 0L) {
                                                    updateProgressPct = ((done * 100L) / total).toInt().coerceIn(0, 100)
                                                }
                                            }
                                            updateDownloading = false
                                            dl.getOrElse { err ->
                                                updateStatus = "${strings.errorPrefix}: ${err.message}"
                                                return@launch
                                            }
                                        }
                                        downloadedApkFile = apkFile
                                        val outcome = appUpdater.launchInstaller(apkFile)
                                        if (outcome == GitHubAppUpdater.InstallOutcome.NEEDS_UNKNOWN_SOURCES_PERMISSION) {
                                            updateStatus = strings.updatePermissionHint
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(strings.updateDownloadInstallBtn, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            // 1. Live Wi-Fi HTTP Upload Endpoint
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9))) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Wifi, contentDescription = null, tint = Color(0xFF2E7D32))
                        Spacer(Modifier.width(8.dp))
                        Text(strings.wifiServerTitle, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Switch(
                            checked = serverEnabled,
                            onCheckedChange = { on ->
                                if (on) {
                                    endpointUrl = runCatching { syncServer.start() }.getOrElse { endpointUrl }
                                } else {
                                    syncServer.stop()
                                }
                                serverEnabled = syncServer.isRunning
                            },
                        )
                    }
                    if (serverEnabled) {
                        Text(
                            strings.wifiServerBody(endpointUrl),
                            fontSize = 13.sp,
                            color = Color(0xFF1B5E20),
                        )
                    }
                }
            }

            // 2. Pull drawing pack from URL
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.urlImportTitle, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = remotePackUrl,
                        onValueChange = { remotePackUrl = it },
                        placeholder = { Text(strings.urlImportPlaceholder) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = !busy && remotePackUrl.isNotBlank(),
                        onClick = {
                            scope.launch {
                                busy = true
                                statusMsg = strings.downloading
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        val txt = URL(remotePackUrl.trim()).readText(Charsets.UTF_8)
                                        if (remotePackUrl.trim().lowercase().endsWith(".svg") || txt.trimStart().startsWith("<svg")) {
                                            val name = remotePackUrl.substringAfterLast('/').substringBefore('.').ifBlank { "Drawing" }
                                            customStore.saveFromSvg(name, txt)
                                        } else {
                                            customStore.saveFromVectorJson(txt)
                                        }
                                    }
                                }.onSuccess { meta ->
                                    onLibraryMutated()
                                    statusMsg = strings.addedSummary(
                                        if (language == AppLanguage.BG) meta.titleBg else meta.titleEn,
                                        meta.stepCount,
                                    )
                                    remotePackUrl = ""
                                }.onFailure { err ->
                                    statusMsg = "${strings.errorPrefix}: ${err.message}"
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(strings.urlImportButton)
                    }
                }
            }

            // 3. Text prompt for Gemini AI drawing
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.aiPromptTitle, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = ideaText,
                        onValueChange = { ideaText = it },
                        placeholder = { Text(strings.aiPromptPlaceholder) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = !busy && ideaText.isNotBlank(),
                        onClick = {
                            scope.launch {
                                busy = true
                                statusMsg = strings.generating
                                runCatching {
                                    val act = aiService.generateDrawing(ideaText, lang = language)
                                    withContext(Dispatchers.IO) { customStore.saveDrawingActivity(act) }
                                    onLibraryMutated()
                                    act
                                }.onSuccess { act ->
                                    statusMsg = "${strings.readyPrefix}: ${if (language == AppLanguage.BG) act.titleBg else act.titleEn}"
                                    ideaText = ""
                                    onOpenDrawing(act)
                                }.onFailure { err ->
                                    statusMsg = "${strings.errorPrefix}: ${err.message}"
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(strings.aiGenerateButton)
                    }
                }
            }

            if (!statusMsg.isNullOrBlank()) {
                Text(statusMsg!!, color = Color(0xFF6A1B9A), fontWeight = FontWeight.Medium)
            }

            // 4. API key, BLE & audio settings
            OutlinedTextField(
                value = apiKey,
                onValueChange = {
                    apiKey = it
                    aiService.saveApiKey(it)
                },
                label = { Text(strings.apiKeyLabel) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(strings.fastModeTitle, fontWeight = FontWeight.SemiBold)
                    Text(strings.fastModeSubtitle, fontSize = 12.sp, color = Color.Gray)
                }
                Switch(
                    checked = fastMode,
                    onCheckedChange = {
                        fastMode = it
                        aiService.setFastModeEnabled(it)
                        bleClient.fastModeEnabled = it
                    },
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(strings.swapButtonsTitle, fontWeight = FontWeight.SemiBold)
                    Text(strings.swapButtonsSubtitle, fontSize = 12.sp, color = Color.Gray)
                }
                Switch(
                    checked = swapButtons,
                    onCheckedChange = {
                        swapButtons = it
                        aiService.setSwapButtonsEnabled(it)
                        bleClient.swapNextPrevButtons = it
                    },
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(strings.autoReconnectTitle, fontWeight = FontWeight.SemiBold)
                    Text(strings.autoReconnectSubtitle, fontSize = 12.sp, color = Color.Gray)
                }
                Switch(
                    checked = autoReconnect,
                    onCheckedChange = {
                        autoReconnect = it
                        aiService.setAutoReconnectEnabled(it)
                        bleClient.autoReconnectEnabled = it
                    },
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(strings.soundEffectsTitle, fontWeight = FontWeight.SemiBold)
                    Text(strings.soundEffectsSubtitle, fontSize = 12.sp, color = Color.Gray)
                }
                Switch(
                    checked = soundEnabled,
                    onCheckedChange = {
                        soundEnabled = it
                        aiService.setSoundEnabled(it)
                        soundFeedback.enabled = it
                    },
                )
            }

            // 5. Manage dynamic custom drawings
            if (customMeta.isNotEmpty()) {
                Text(strings.savedDrawingsHeader(customMeta.size), fontWeight = FontWeight.Bold)
                for (m in customMeta) {
                    Card(shape = RoundedCornerShape(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(if (language == AppLanguage.BG) m.titleBg else m.titleEn, fontWeight = FontWeight.SemiBold)
                                Text("${m.stepCount} ${strings.stepsUnit} • ${m.source}", fontSize = 12.sp, color = Color.Gray)
                            }
                            IconButton(
                                onClick = {
                                    customStore.delete(m.id)
                                    onLibraryMutated()
                                }
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = strings.deleteDesc, tint = Color(0xFFC62828))
                            }
                        }
                    }
                }
            }
        }
    }
}
