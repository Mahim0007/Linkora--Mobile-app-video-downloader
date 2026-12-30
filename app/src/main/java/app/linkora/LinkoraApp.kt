package app.linkora

import android.app.Application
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
        prefs = Prefs(this)
        db = Db(this)
        api = Api(prefs)
        engine = DownloadEngine(this, db, prefs, api)
        engine.restore()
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
