package app.linkora

import android.app.Application
import app.linkora.crash.CrashReporter
import app.linkora.data.Backup
import app.linkora.data.Db
import app.linkora.data.Prefs
import app.linkora.download.DownloadEngine
import app.linkora.engine.NewPipeDownloader
import app.linkora.engine.OnDevice
import app.linkora.net.Api
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class LinkoraApp : Application(), ImageLoaderFactory {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var prefs: Prefs
    lateinit var db: Db
    lateinit var api: Api
    lateinit var engine: DownloadEngine

    override fun onCreate() {
        super.onCreate()
        // First, so even a startup crash leaves a report for next launch.
        CrashReporter.install(this)
        prefs = Prefs(this)
        db = Db(this)
        // Reinstall memory: on a fresh install, restore history,
        // favorites, settings and avatar from the public-Downloads
        // backup BEFORE the UI/engine read them, so the same phone
        // is recognised and nothing is forgotten. No-op otherwise.
        Backup.restoreIfFresh(this, prefs, db)
        api = Api(this, prefs)
        engine = DownloadEngine(this, db, prefs, api)
        engine.restore()
        // Keep that backup current (settings changes included).
        Backup.startAutoBackup(this, prefs, db)
        // Non-blocking background engine startup on Dispatchers.IO:
        // 1) NewPipeExtractor binds to the shared OkHttpClient immediately (~1 ms),
        // 2) yt-dlp checks for stale updates + pre-warms Python silently in parallel
        //    so neither YoutubeDL.init nor updateIfStale ever blocks link fetching.
        appScope.launch {
            runCatching { NewPipeDownloader.ensureInit(api.http) }
            runCatching { OnDevice.updateIfStale(this@LinkoraApp) }
        }
        appScope.launch {
            runCatching {
                OnDevice.preWarm(this@LinkoraApp)
                delay(4_000)
                OnDevice.ensureFfmpegInit(this@LinkoraApp)
            }
        }
        // Upload any crash reports from previous runs (no-op in demo mode).
        CrashReporter.uploadPending(this, api)
    }

    /** Bounded thumbnail cache: at most ~12% of app heap, so history
     *  scrolling never starves a 2 GB RAM phone. */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.12)
                    .build()
            }
            .crossfade(false)
            .build()
}
