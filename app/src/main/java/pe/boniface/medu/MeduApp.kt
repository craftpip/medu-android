package pe.boniface.medu

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.ui.MosaicFetcher

class MeduApp : Application(), ImageLoaderFactory {
    /** The app's object graph; see [AppContainer]. */
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.15).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(150L * 1024 * 1024).build() }
        .crossfade(220)
        .respectCacheHeaders(false)
        .components { add(MosaicFetcher.Factory { container.backend.value }) }
        .build()
}
