package app.linkora

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.linkora.data.DownloadItem
import app.linkora.data.FormatOption
import app.linkora.data.ResolvedMedia
import app.linkora.engine.OnDevice
import app.linkora.data.DownloadState
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.download.DownloadService
import app.linkora.download.PublicDownloads
import app.linkora.net.ResolveResult
import app.linkora.player.AudioController
import app.linkora.player.PlaybackService
import app.linkora.player.VideoPip
import app.linkora.theme.LinkoraTheme
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.ThemeMode
import app.linkora.ui.AmbientWaveBackground
import app.linkora.ui.AnimatedDownloadBar
import app.linkora.ui.AuthScreen
import app.linkora.ui.BottomNav
import app.linkora.ui.DownloadsScreen
import app.linkora.ui.HomeScreen
import app.linkora.ui.HomeState
import app.linkora.ui.InfoPage
import app.linkora.ui.InfoScreen
import app.linkora.ui.LibraryScreen
import app.linkora.ui.LogoMark
import app.linkora.ui.platformColor
import app.linkora.ui.OnboardingScreen
import app.linkora.ui.PlayerScreen
import app.linkora.ui.ProfileScreen
import app.linkora.ui.SettingsScreen
import app.linkora.ui.StorageScreen
import app.linkora.ui.Tab
import app.linkora.ui.TrimSheet
import app.linkora.update.UpdateInfo
import app.linkora.update.Updater
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Screen { SPLASH, ONBOARDING, MAIN, AUTH, PROFILE, SETTINGS, INFO, STORAGE, DOWNLOADS }

class MainActivity : ComponentActivity() {

    private var sharedLink by mutableStateOf<String?>(null)
    private var openLibrary by mutableStateOf(false)
    private var openPlayer by mutableStateOf(false)

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    // Play/pause button inside the PiP mini-player window.
    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == VideoPip.ACTION_TOGGLE) {
                VideoPip.togglePlayPause()
                VideoPip.updateParams(this@MainActivity)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedLink = extractSharedLink(intent)
        openLibrary = intent?.getBooleanExtra(
            DownloadService.EXTRA_OPEN_LIBRARY, false
        ) == true
        openPlayer = intent?.getBooleanExtra(
            PlaybackService.EXTRA_OPEN_PLAYER, false
        ) == true
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        ContextCompat.registerReceiver(
            this, pipActionReceiver,
            IntentFilter(VideoPip.ACTION_TOGGLE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val app = application as LinkoraApp
        setContent {
            // Safe-area padding lives in LinkoraRoot so video
            // fullscreen can drop it and fill the whole screen.
            LinkoraRoot(
                app, sharedLink, openLibrary, openPlayer,
                onSharedConsumed = { sharedLink = null },
                onLibraryOpened = { openLibrary = false },
                onPlayerOpened = { openPlayer = false },
            )
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipActionReceiver) }
        super.onDestroy()
    }

    // Leaving the app (Home, app switch, another app) while a
    // video plays: shrink into the floating PiP mini-player
    // instead of pausing, like YouTube Premium. Params also
    // carry autoEnterEnabled on Android 12+ for the smooth Home
    // gesture; entering here as well covers paths auto-enter
    // does not (notification tap into another app, recents on
    // some OEM skins) and is a no-op if PiP already started.
    // If PiP is unavailable/disabled, enter() returns false and
    // the player lifecycle observer pauses as before.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        VideoPip.enter(this)
    }

    // PiP entered: Compose switches to video-only. Tapping the
    // PiP window expands back here with inPip=false and the full
    // player UI returns, playback uninterrupted. Dismissing the
    // PiP window also lands here, then onStop pauses the video.
    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(
            isInPictureInPictureMode, newConfig)
        VideoPip.onModeChanged(isInPictureInPictureMode)
        if (!isInPictureInPictureMode) VideoPip.updateParams(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedLink(intent)?.let { sharedLink = it }
        if (intent.getBooleanExtra(DownloadService.EXTRA_OPEN_LIBRARY, false)) {
            openLibrary = true
        }
        // Audio notification tap while the app is already running
        // (warm start): same Player navigation as cold start.
        if (intent.getBooleanExtra(PlaybackService.EXTRA_OPEN_PLAYER, false)) {
            openPlayer = true
        }
    }

    private fun extractSharedLink(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
        return Regex("https?://\\S+").find(text)?.value
    }
}

@Composable
private fun LinkoraRoot(
    app: LinkoraApp,
    sharedLink: String?,
    openLibrary: Boolean,
    openPlayer: Boolean,
    onSharedConsumed: () -> Unit,
    onLibraryOpened: () -> Unit,
    onPlayerOpened: () -> Unit,
) {
    var themeMode by remember { mutableStateOf(app.prefs.themeMode) }
    var ambientMotion by remember { mutableStateOf(app.prefs.ambientMotion) }
    LinkoraTheme(themeMode) {
        val c = LocalLinkoraColors.current
        val scope = rememberCoroutineScope()
        val context = LocalContext.current

        var screen by remember { mutableStateOf(Screen.SPLASH) }
        var tab by remember { mutableStateOf(Tab.GRAB) }
        var homeState by remember { mutableStateOf<HomeState>(HomeState.Idle) }
        var linkText by remember { mutableStateOf("") }
        var playing by remember { mutableStateOf<DownloadItem?>(null) }
        var authBusy by remember { mutableStateOf(false) }
        var authError by remember { mutableStateOf<String?>(null) }
        var email by remember { mutableStateOf(app.prefs.userEmail) }
        var infoPage by remember { mutableStateOf(InfoPage.ABOUT) }
        var infoReturn by remember { mutableStateOf(Screen.PROFILE) }
        var storageReturn by remember { mutableStateOf(Screen.PROFILE) }
        var settingsReturn by remember { mutableStateOf(Screen.PROFILE) }
        var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
        var updateProgress by remember { mutableStateOf<Float?>(null) }
        var updateError by remember { mutableStateOf<String?>(null) }
        // Item whose Trim / Ringtone sheet is open (null = closed).
        var trimItem by remember { mutableStateOf<DownloadItem?>(null) }
        // True fullscreen: hide bottom nav + safe-area padding.
        var playerFullscreen by remember { mutableStateOf(false) }
        // Tab switch animation: content slides in from the side
        // of the tab you came from, with a fade. Single content
        // (no duplicate composition), so the player is untouched.
        val tabAnim = remember { Animatable(1f) }
        var prevTabOrdinal by remember { mutableStateOf(tab.ordinal) }
        var tabSlideDir by remember { mutableStateOf(1f) }
        LaunchedEffect(tab) {
            if (tab.ordinal != prevTabOrdinal) {
                tabSlideDir = if (tab.ordinal > prevTabOrdinal) 1f else -1f
                prevTabOrdinal = tab.ordinal
                tabAnim.snapTo(0f)
                tabAnim.animateTo(
                    1f, tween(320, easing = FastOutSlowInEasing),
                )
            }
        }
        LaunchedEffect(screen, tab) {
            if (screen != Screen.MAIN || tab != Tab.PLAYER) {
                playerFullscreen = false
            }
        }
        // Screen transition (e.g. Home gear -> Settings): the new
        // screen slides in from the right with a fade. MAIN keeps
        // its own tab animation, splash/onboarding stay still.
        val screenAnim = remember { Animatable(1f) }
        var prevScreen by remember { mutableStateOf(screen) }
        LaunchedEffect(screen) {
            if (screen != prevScreen) {
                prevScreen = screen
                if (screen != Screen.MAIN &&
                    screen != Screen.SPLASH &&
                    screen != Screen.ONBOARDING
                ) {
                    screenAnim.snapTo(0f)
                    screenAnim.animateTo(
                        1f, tween(360, easing = FastOutSlowInEasing),
                    )
                } else {
                    screenAnim.snapTo(1f)
                }
            }
        }

        // Step-by-step back navigation: every screen/tab change is
        // recorded; back returns to the previous destination instead
        // of exiting the app. Sheets/dialogs handle their own back
        // first (they compose later, so their handler wins), player
        // fullscreen exits before this, and only root Home exits
        // (double-back with a toast).
        var backStack by remember {
            mutableStateOf<List<Pair<Screen, Tab>>>(emptyList())
        }
        var lastDest by remember { mutableStateOf<Pair<Screen, Tab>?>(null) }
        var restoringDest by remember { mutableStateOf(false) }
        var lastRootBackAt by remember { mutableStateOf(0L) }
        LaunchedEffect(screen, tab) {
            val dest = screen to tab
            if (screen == Screen.SPLASH || screen == Screen.ONBOARDING) {
                lastDest = dest
                return@LaunchedEffect
            }
            if (restoringDest) {
                restoringDest = false
                lastDest = dest
                return@LaunchedEffect
            }
            val prev = lastDest
            if (prev != null && prev != dest &&
                prev.first != Screen.SPLASH &&
                prev.first != Screen.ONBOARDING
            ) {
                backStack = (backStack + prev).takeLast(30)
            }
            lastDest = dest
        }
        BackHandler(
            enabled = screen != Screen.SPLASH &&
                screen != Screen.ONBOARDING,
        ) {
            when {
                backStack.isNotEmpty() -> {
                    val dest = backStack.last()
                    backStack = backStack.dropLast(1)
                    restoringDest = true
                    screen = dest.first
                    tab = dest.second
                }
                screen != Screen.MAIN || tab != Tab.GRAB -> {
                    restoringDest = true
                    screen = Screen.MAIN
                    tab = Tab.GRAB
                }
                System.currentTimeMillis() - lastRootBackAt < 2000 -> {
                    (context as? ComponentActivity)?.finish()
                }
                else -> {
                    lastRootBackAt = System.currentTimeMillis()
                    Toast.makeText(
                        context, "Press back again to exit",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }

        val items by app.engine.items.collectAsState()
        val speeds by app.engine.speeds.collectAsState()
        val startingIds by app.engine.starting.collectAsState()
        val doneItems = items.filter { it.state == DownloadState.DONE }

        // Generation guard: a slow earlier resolve (or its
        // background quality-enrich update) must never overwrite
        // the state of a newer paste.
        var resolveGeneration by remember { mutableStateOf(0) }
        fun resolve(url: String, fromClipboard: Boolean = false) {
            val clean = url.trim()
            if (clean.isEmpty()) return
            val generation = ++resolveGeneration
            linkText = clean
            homeState = HomeState.Loading(url = clean)
            // Instant title/thumbnail (oEmbed) while formats resolve.
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val preview = OnDevice.quickPreview(clean)
                if (preview != null) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        val cur = homeState
                        if (generation == resolveGeneration &&
                            cur is HomeState.Loading && cur.url == clean) {
                            homeState = cur.copy(
                                previewTitle = preview.title,
                                previewAuthor = preview.author,
                                previewThumb = preview.thumbnailUrl,
                            )
                        }
                    }
                }
            }
            scope.launch {
                // onUsable: options on screen as soon as a usable
                // format list exists (~5 s target); the final
                // result replaces it with all qualities.
                val result = app.api.resolve(clean) { usable ->
                    if (usable is ResolveResult.Ok) {
                        scope.launch {
                            if (generation == resolveGeneration) {
                                homeState = HomeState.Ready(
                                    usable.media, fromClipboard)
                            }
                        }
                    }
                }
                if (generation == resolveGeneration) {
                    homeState = when (result) {
                        is ResolveResult.Ok ->
                            HomeState.Ready(result.media, fromClipboard)
                        is ResolveResult.Playlist ->
                            HomeState.PlaylistReady(result.playlist)
                        is ResolveResult.Error ->
                            HomeState.Failed(result.kind, result.message)
                    }
                }
            }
        }

        fun checkClipboard() {
            if (!app.prefs.clipboardDetect) return
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip: ClipData = cm.primaryClip ?: return
            if (clip.itemCount == 0) return
            val text = clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim() ?: return
            val url = Regex("https?://\\S+").find(text)?.value ?: return
            if (Platform.fromUrl(url) == Platform.UNKNOWN) return
            val hash = url.hashCode()
            if (hash == app.prefs.lastClipboardHash) return  // don't repeat the popup
            app.prefs.lastClipboardHash = hash
            resolve(url, fromClipboard = true)
        }

        fun enterMain() {
            screen = Screen.MAIN
            if (sharedLink != null) {
                resolve(sharedLink)
                onSharedConsumed()
            } else if (!openLibrary && !openPlayer) {
                checkClipboard()
            }
        }

        LaunchedEffect(Unit) {
            // Short splash: clipboard/shared-link fetching should
            // start almost immediately, not after a long logo hold.
            delay(800)
            if (app.prefs.onboardingDone) {
                enterMain()
            } else {
                screen = Screen.ONBOARDING
            }
            // In-app update check (GitHub Releases). Skipped entirely on
            // debug, CI/emulator test builds and emulator runs so the
            // popup never blocks tests; only official releases on real
            // phones get the update prompt.
            updateInfo = if (Updater.isTestBuild()) null else Updater.check()
        }
        LaunchedEffect(sharedLink) {
            if (sharedLink != null && screen == Screen.MAIN) {
                resolve(sharedLink)
                onSharedConsumed()
            }
        }
        // Download-complete notification tap -> Library tab.
        LaunchedEffect(openLibrary, screen) {
            if (openLibrary && screen != Screen.SPLASH && screen != Screen.ONBOARDING) {
                screen = Screen.MAIN
                tab = Tab.LIBRARY
                onLibraryOpened()
            }
        }
        // Audio playback notification tap -> Player tab, showing
        // the track that is actually playing. The UI's `playing`
        // state can be stale (queue advanced from the notification)
        // or empty (activity recreated while audio kept playing),
        // so sync it from the media controller's current item
        // before landing. Playback itself is untouched: the player
        // screen sees the same queue/song loaded and leaves it be.
        LaunchedEffect(openPlayer, screen) {
            if (openPlayer && screen != Screen.SPLASH && screen != Screen.ONBOARDING) {
                AudioController.connect(context) { controller ->
                    val currentId = controller.currentMediaItem
                        ?.mediaId?.toLongOrNull()
                    if (currentId != null) {
                        app.db.all().firstOrNull {
                            it.id == currentId &&
                                it.state == DownloadState.DONE
                        }?.let { playing = it }
                    }
                }
                screen = Screen.MAIN
                tab = Tab.PLAYER
                onPlayerOpened()
            }
        }

        // A link copied while the app is in the background is picked up when
        // the user returns to the Grab tab (the first call still happens in
        // enterMain; lastClipboardHash stops repeats and in-flight resolves
        // are never replaced).
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, screen, tab) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME &&
                    screen == Screen.MAIN && tab == Tab.GRAB &&
                    homeState !is HomeState.Loading
                ) {
                    checkClipboard()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        fun shareItem(item: DownloadItem) {
            val path = item.filePath ?: return
            if (!PublicDownloads.exists(context, path)) {
                Toast.makeText(context, "File not found on device", Toast.LENGTH_SHORT).show()
                return
            }
            val uri: Uri = PublicDownloads.shareUri(context, path)
            val mime = when {
                item.kind == MediaKind.AUDIO && item.ext.equals("mp3", true) ->
                    "audio/mpeg"
                item.kind == MediaKind.AUDIO && item.ext.equals("m4a", true) ->
                    "audio/mp4"
                item.kind == MediaKind.AUDIO -> "audio/*"
                item.ext.equals("mp4", true) -> "video/mp4"
                item.ext.equals("mkv", true) -> "video/x-matroska"
                item.ext.equals("webm", true) -> "video/webm"
                else -> "video/*"
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                context.startActivity(Intent.createChooser(intent, "Share file"))
            } catch (e: android.content.ActivityNotFoundException) {
                Toast.makeText(
                    context, "No app found to share this file",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        fun openWithItem(item: DownloadItem) {
            val path = item.filePath
            if (path == null || !PublicDownloads.exists(context, path)) {
                Toast.makeText(context, "File not found on device",
                    Toast.LENGTH_SHORT).show()
                return
            }
            val uri: Uri = PublicDownloads.shareUri(context, path)
            val mime = when {
                item.kind == MediaKind.AUDIO -> "audio/*"
                item.ext.equals("mp4", true) -> "video/mp4"
                item.ext.equals("mkv", true) -> "video/x-matroska"
                item.ext.equals("webm", true) -> "video/webm"
                else -> "video/*"
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                context.startActivity(Intent.createChooser(intent, "Open with"))
            } catch (e: android.content.ActivityNotFoundException) {
                Toast.makeText(
                    context,
                    "No other player found on this phone",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        // Keyboard: targetSdk 35 is edge-to-edge, so adjustResize no
        // longer shrinks the window — imePadding lifts the whole UI
        // (auth form included) above the keyboard, and scrollable
        // forms then bring the focused field into view.
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val screenSlidePx = with(LocalDensity.current) { 56.dp.toPx() }
        // Large screens (tablets, unfolded foldables): keep the
        // phone layout at a readable max width, centered, instead
        // of stretching rows edge to edge. Landscape phones (short
        // height) and fullscreen/PiP are never capped.
        val configuration = LocalConfiguration.current
        val capContentWidth = !playerFullscreen && !VideoPip.inPip &&
            configuration.screenWidthDp >= 600 &&
            configuration.screenHeightDp >= 600
        Box(
            Modifier.fillMaxSize().background(
                if (playerFullscreen || VideoPip.inPip) Color.Black
                else c.canvas
            ),
            contentAlignment = Alignment.TopCenter,
        ) {
        val playingVideo = screen == Screen.MAIN && tab == Tab.PLAYER && playing?.kind == MediaKind.VIDEO
        AmbientWaveBackground(
            enabled = ambientMotion && !playerFullscreen && !VideoPip.inPip && !playingVideo,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.then(
                if (capContentWidth) {
                    Modifier.fillMaxHeight().widthIn(max = 680.dp)
                        .fillMaxWidth()
                } else Modifier.fillMaxSize()
            )
        ) {
        Box(
            Modifier.fillMaxSize().then(
                if (playerFullscreen || VideoPip.inPip) Modifier
                // safeDrawing = status + navigation + display
                // cutout, so landscape content clears side notches.
                else Modifier.safeDrawingPadding().imePadding()
            ).graphicsLayer {
                alpha = 0.3f + 0.7f * screenAnim.value
                translationX = (1f - screenAnim.value) * screenSlidePx
            }
        ) {
        when (screen) {
            Screen.SPLASH -> SplashScreen()
            Screen.ONBOARDING -> OnboardingScreen(
                onFinish = {
                    app.prefs.onboardingDone = true
                    enterMain()
                },
            )
            Screen.INFO -> {
                InfoScreen(
                    page = infoPage,
                    onBack = { screen = infoReturn },
                    onOpenPage = { infoPage = it },
                )
            }
            Screen.STORAGE -> {
                StorageScreen(
                    items = items,
                    onBack = { screen = storageReturn },
                    onClearHistory = {
                        // Metadata only — downloaded files stay on disk.
                        // Stop background playback too: the playing
                        // track is leaving the library.
                        AudioController.onItemsDeleted(
                            context, items.map { it.id })
                        app.db.clearHistory()
                        app.engine.refresh()
                    },
                    onDeleteAllDownloads = {
                        // Files + history for saved items, one refresh at the end.
                        AudioController.onItemsDeleted(
                            context, doneItems.map { it.id })
                        doneItems.forEach { item ->
                            PublicDownloads.delete(context, item.filePath)
                            app.db.delete(item.id)
                        }
                        app.engine.refresh()
                    },
                )
            }
            Screen.AUTH -> AuthScreen(
                onBack = { screen = Screen.MAIN },
                busy = authBusy, error = authError,
                onGuest = { screen = Screen.MAIN },
                onForgotPassword = { app.api.forgotPassword(it) },
                onResetPassword = { token, password ->
                    app.api.resetPassword(token, password)
                },
                onAuth = { create, mail, password ->
                    authBusy = true; authError = null
                    scope.launch {
                        val result = app.api.auth(
                            if (create) "register" else "login", mail, password
                        )
                        authBusy = false
                        result.onSuccess {
                            email = mail
                            // Unique cartoon avatar seed, stored
                            // with the account (derived from email,
                            // so it is the same on every device).
                            app.prefs.avatarSeed = mail.trim().lowercase()
                            screen = Screen.MAIN
                            Toast.makeText(context, "Welcome to Linkora", Toast.LENGTH_SHORT).show()
                        }.onFailure { authError = it.message }
                    }
                },
            )
            Screen.PROFILE -> ProfileScreen(
                email = email,
                savedCount = doneItems.size,
                storageBytes = doneItems.sumOf { it.totalBytes },
                onBack = { screen = Screen.MAIN },
                onSignIn = { screen = Screen.AUTH },
                onSignOut = {
                    // Revoke this device's session on the server too
                    // (audit-logged), then clear local state.
                    scope.launch { app.api.logout() }
                    email = null
                },
                onSettings = {
                    settingsReturn = Screen.PROFILE
                    screen = Screen.SETTINGS
                },
                onHistory = { screen = Screen.MAIN; tab = Tab.LIBRARY },
                onToggleTheme = {
                    themeMode = if (themeMode == ThemeMode.DARK) ThemeMode.LIGHT else ThemeMode.DARK
                    app.prefs.themeMode = themeMode
                },
                loadActivity = { app.api.fetchAccountActivity() },
                onRevokeSession = { sessionId -> app.api.revokeSession(sessionId) },
                onOpenStorage = {
                    storageReturn = Screen.PROFILE; screen = Screen.STORAGE
                },
                onOpenInfo = { page ->
                    infoPage = page; infoReturn = Screen.PROFILE; screen = Screen.INFO
                },
                // Account avatar when signed in; as guest, the
                // phone-tied avatar (same after reinstall).
                avatarSeed = app.prefs.avatarSeed ?: email
                    ?: app.prefs.guestAvatarSeed,
                emailVerified = app.prefs.emailVerified,
                onRefreshMe = { app.api.fetchMe() },
                onResendVerification = { onDevToken ->
                    app.api.resendVerification(onDevToken)
                },
                onVerifyEmail = { app.api.verifyEmail(it) },
                onChangePassword = { current, new ->
                    app.api.changePassword(current, new)
                },
                onDeleteAccount = { app.api.deleteAccount(it) },
                onAccountDeleted = {
                    // Local session already wiped by Api.deleteAccount;
                    // downloads/history on this phone stay untouched.
                    email = null
                    screen = Screen.MAIN
                    Toast.makeText(context, "Account deleted",
                        Toast.LENGTH_LONG).show()
                },
            )
            Screen.SETTINGS -> SettingsScreen(
                prefs = app.prefs, themeMode = themeMode,
                onThemeChange = { themeMode = it; app.prefs.themeMode = it },
                ambientMotion = ambientMotion,
                onAmbientMotionChange = { ambientMotion = it; app.prefs.ambientMotion = it },
                onBack = { screen = settingsReturn },
                onOpenStorage = {
                    storageReturn = Screen.SETTINGS; screen = Screen.STORAGE
                },
                onOpenDownloads = { screen = Screen.DOWNLOADS },
                downloadsCount = doneItems.size,
                downloadsBytes = doneItems.sumOf { it.totalBytes },
                onOpenInfo = { page ->
                    infoPage = page; infoReturn = Screen.SETTINGS; screen = Screen.INFO
                },
            )
            Screen.DOWNLOADS -> DownloadsScreen(
                items = items,
                onBack = { screen = Screen.SETTINGS },
                onPlay = {
                    playing = it; screen = Screen.MAIN; tab = Tab.PLAYER
                },
                onDelete = { item, deleteFile -> app.engine.delete(item, deleteFile) },
                onOpenWith = { openWithItem(it) },
                onRename = { id, name -> app.engine.rename(id, name) },
                onShare = { shareItem(it) },
                onToggleFavorite = { item ->
                    app.db.setFavorite(item.id, !item.favorite)
                    app.engine.refresh()
                },
                onTrim = { trimItem = it },
            )
            Screen.MAIN -> Scaffold(
                containerColor = if (playerFullscreen || VideoPip.inPip) Color.Black else Color.Transparent,
                bottomBar = {
                    // Hidden while typing so it doesn't float above
                    // the keyboard and eat form space.
                    if (!playerFullscreen && !imeVisible && !VideoPip.inPip) BottomNav(tab) { tab = it }
                },
            ) { padding ->
                val slidePx = with(LocalDensity.current) { 48.dp.toPx() }
                Box(
                    Modifier.padding(padding).graphicsLayer {
                        alpha = 0.35f + 0.65f * tabAnim.value
                        translationX = (1f - tabAnim.value) *
                            tabSlideDir * slidePx
                    },
                ) {
                    when (tab) {
                        Tab.GRAB -> HomeScreen(
                            state = homeState,
                            linkText = linkText,
                            onLinkChange = { linkText = it },
                            onPaste = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                        as ClipboardManager
                                val text = cm.primaryClip?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                if (text.isNotBlank()) resolve(text) else
                                    Toast.makeText(context, "Clipboard is empty",
                                        Toast.LENGTH_SHORT).show()
                            },
                            onClear = { homeState = HomeState.Idle; linkText = "" },
                            onResolve = { resolve(it) },
                            onDownload = { media, format ->
                                app.engine.enqueue(media, format)
                                Toast.makeText(context, "Starting download\u2026",
                                    Toast.LENGTH_SHORT).show()
                                tab = Tab.LIBRARY
                            },
                            recent = doneItems,
                            onOpenLibrary = { tab = Tab.LIBRARY },
                            onOpenProfile = { screen = Screen.PROFILE },
                            onOpenSettings = {
                                settingsReturn = Screen.MAIN
                                screen = Screen.SETTINGS
                            },
                            // Signed in: account avatar. Guest:
                            // phone-tied avatar from the first
                            // entry, identical after reinstall.
                            avatarSeed = app.prefs.avatarSeed ?: email
                                ?: app.prefs.guestAvatarSeed,
                            onToggleTheme = {
                                themeMode = if (themeMode == ThemeMode.DARK)
                                    ThemeMode.LIGHT else ThemeMode.DARK
                                app.prefs.themeMode = themeMode
                            },
                            onPlayItem = { playing = it; tab = Tab.PLAYER },
                            onShareItem = { shareItem(it) },
                            onOpenWithItem = { openWithItem(it) },
                            onDeleteItem = { item, deleteFile ->
                                app.engine.delete(item, deleteFile)
                            },
                            onRenameItem = { id, name -> app.engine.rename(id, name) },
                            onToggleFavoriteItem = { item ->
                                app.db.setFavorite(item.id, !item.favorite)
                                app.engine.refresh()
                            },
                            defaultQuality = app.prefs.defaultQuality,
                            defaultAudio = app.prefs.defaultAudio,
                            hasServer = app.api.hasServer,
                            onSearch = { app.api.search(it) },
                            onTrimItem = { trimItem = it },
                            onQueuePlaylist = { playlist, entries, kind ->
                                entries.forEach { entry ->
                                    app.engine.enqueueByUrl(
                                        url = entry.url,
                                        title = entry.title,
                                        author = entry.uploader
                                            .ifEmpty { playlist.uploader },
                                        platform = playlist.platform,
                                        kind = kind,
                                        thumbnailUrl = entry.thumbnailUrl,
                                    )
                                }
                                Toast.makeText(
                                    context,
                                    "${entries.size} added to download queue",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                tab = Tab.LIBRARY
                            },
                        )
                        Tab.LIBRARY -> LibraryScreen(
                            items = items, speeds = speeds,
                            startingIds = startingIds,
                            onPlay = { playing = it; tab = Tab.PLAYER },
                            onPause = { app.engine.pause(it) },
                            onResume = { app.engine.resume(it) },
                            onCancel = { app.engine.cancel(it) },
                            onDelete = { item, deleteFile -> app.engine.delete(item, deleteFile) },
                            onOpenWith = { openWithItem(it) },
                            onRename = { id, name -> app.engine.rename(id, name) },
                            onShare = { shareItem(it) },
                            onPasteLink = { tab = Tab.GRAB },
                            onToggleFavorite = { item ->
                                app.db.setFavorite(item.id, !item.favorite)
                                app.engine.refresh()
                            },
                            onTrim = { trimItem = it },
                        )
                        Tab.PLAYER -> PlayerScreen(
                            item = playing?.let { p -> items.firstOrNull { it.id == p.id } ?: p },
                            queue = doneItems,
                            onBack = { tab = Tab.LIBRARY },
                            onShare = { shareItem(it) },
                            onOpenWith = { openWithItem(it) },
                            onNext = { playing = it },
                            onFullscreenChanged = { playerFullscreen = it },
                            onExtractAudio = { item ->
                                if (!item.url.startsWith("http")) {
                                    Toast.makeText(context,
                                        "Original link unavailable for this file",
                                        Toast.LENGTH_SHORT).show()
                                } else {
                                // P05 extract: queue MP3 320k of the same link.
                                app.engine.enqueue(
                                    ResolvedMedia(
                                        url = item.url, platform = item.platform,
                                        title = item.title, author = item.author,
                                        durationSec = 0,
                                        thumbnailUrl = item.thumbnailUrl,
                                        formats = emptyList(),
                                    ),
                                    FormatOption(
                                        formatId = "mp3-320", kind = MediaKind.AUDIO,
                                        label = "MP3 \u00b7 320 kbps",
                                        detail = "Studio audio", sizeBytes = 0,
                                        ext = "mp3", recommended = true,
                                    ),
                                )
                                Toast.makeText(context,
                                    "Extracting audio MP3 320k",
                                    Toast.LENGTH_SHORT).show()
                                tab = Tab.LIBRARY
                                }
                            },
                            onTrim = { trimItem = it },
                        )
                    }
                }
            }
        }

        if (!VideoPip.inPip) trimItem?.let { item ->
            TrimSheet(
                item = item,
                db = app.db,
                onDismiss = { trimItem = null },
                onSaved = { hint ->
                    trimItem = null
                    app.engine.refresh()
                    Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
                },
            )
        }

        if (!VideoPip.inPip) updateInfo?.let { info ->
            AlertDialog(
                onDismissRequest = { if (updateProgress == null) updateInfo = null },
                title = { Text("Update available · v${info.versionName}") },
                text = {
                    Column {
                        Text(
                            if (info.notes.isNotBlank()) info.notes
                            else "A new version of Linkora is ready. Your history and files stay as they are."
                        )
                        if (updateProgress != null) {
                            Spacer(Modifier.height(16.dp))
                            AnimatedDownloadBar(progress = updateProgress ?: 0f)
                            Spacer(Modifier.height(8.dp))
                            Text("Downloading… ${((updateProgress ?: 0f) * 100).toInt()}%")
                        }
                        if (updateError != null) {
                            Spacer(Modifier.height(10.dp))
                            Text(updateError!!, color = c.accent)
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = updateProgress == null,
                        onClick = {
                            if (!Updater.canInstall(context)) {
                                Updater.requestInstallPermission(context)
                                updateError = "Allow Linkora to install updates, then tap Update again."
                            } else {
                                updateError = null
                                updateProgress = 0f
                                scope.launch {
                                    runCatching {
                                        val apk = Updater.download(context, info) {
                                            updateProgress = it
                                        }
                                        Updater.install(context, apk)
                                    }.onFailure {
                                        updateError = it.message ?: "Update failed"
                                    }
                                    updateProgress = null
                                }
                            }
                        },
                    ) { Text("Update now") }
                },
                dismissButton = {
                    TextButton(
                        enabled = updateProgress == null,
                        onClick = { updateInfo = null },
                    ) { Text("Later") }
                },
            )
        }
        }
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SplashScreen() {
    val c = LocalLinkoraColors.current
    Box(
        Modifier.fillMaxSize().background(c.canvas),
        contentAlignment = Alignment.Center,
    ) {
        // Scrollable so landscape / split-screen / large font
        // never clips the logo or version line.
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LogoMark(92)
            Spacer(Modifier.height(22.dp))
            Text("Linkora", color = c.ink, fontSize = 38.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(8.dp))
            Text("Save video & audio from any link", color = c.secondaryInk, fontSize = 15.sp)
            Spacer(Modifier.height(16.dp))
            // S01 platform row: one chip per supported platform.
            // FlowRow: chips wrap to a second line on narrow
            // phones instead of clipping off the edge.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(
                    6.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 24.dp),
            ) {
                        listOf(Platform.YOUTUBE, Platform.INSTAGRAM, Platform.FACEBOOK,
                            Platform.X, Platform.REDDIT, Platform.TIKTOK).forEach { platform ->
                    Row(
                        Modifier.clip(RoundedCornerShape(9.dp))
                            .background(c.surface)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(platformColor(platform))
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(platform.label, color = c.secondaryInk,
                            fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.height(40.dp))
            LinearProgressIndicator(
                modifier = Modifier.width(150.dp).height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = c.accent, trackColor = c.raised,
            )
            Spacer(Modifier.height(16.dp))
            Text("v${BuildConfig.VERSION_NAME} · Studio Edition",
                color = c.mutedInk, fontSize = 12.sp)
        }
    }
}
