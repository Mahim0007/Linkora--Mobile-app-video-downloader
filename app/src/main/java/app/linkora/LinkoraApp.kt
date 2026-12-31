package app.linkora

import android.app.Application
import app.linkora.crash.CrashReporter
import app.linkora.data.Backup
import app.linkora.data.Db
import app.linkora.data.Prefs
import app.linkora.download.DownloadEngine
import app.linkora.net.Api
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache

class LinkoraApp : Application(), ImageLoaderFactory {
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
        // On-device yt-dlp engine: init + weekly update off main thread.
        Thread {
            runCatching {
                // Update first (background unless engine is too
                // old), then warm the engine that will actually
                // serve the first paste.
                app.linkora.engine.OnDevice.updateIfStale(this)
                app.linkora.engine.OnDevice.preWarm(this)
            }
        }.start()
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
