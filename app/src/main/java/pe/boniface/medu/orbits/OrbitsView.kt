// Orbits: based on AudiOrbits by Hexxon (GPLv3), ported from the MĒDU desktop app (src/orbits/).
package pe.boniface.medu.orbits

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.TextureView

/**
 * The Orbits picture as a view: it draws ([OrbitsRenderer]) only while its surface exists, that
 * is while it is on screen, and lets the GPU go as soon as it is not. Its inputs can be set at
 * any time; they reach the next frame.
 */
class OrbitsView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    private var renderer: OrbitsRenderer? = null
    private var playing = false
    private var colors = Triple(Rgb(0.95f, 0.75f, 0.25f), Rgb(0.25f, 0.23f, 0.22f), Rgb(0.09f, 0.08f, 0.08f))
    private var settings = SceneSettings()
    private var frameNanos = Orbits.frameNanos(1)

    init {
        surfaceTextureListener = this
        isOpaque = true
        // The screen stays on while the picture shows, as with a video.
        keepScreenOn = true
    }

    fun set(playing: Boolean, accent: Rgb, bg: Rgb, deep: Rgb, settings: SceneSettings, frameNanos: Long) {
        this.playing = playing
        colors = Triple(accent, bg, deep)
        this.settings = settings
        this.frameNanos = frameNanos
        renderer?.let(::feed)
    }

    private fun feed(r: OrbitsRenderer) {
        r.playing = playing
        r.accent = colors.first
        r.bg = colors.second
        r.deep = colors.third
        r.settings = settings
        r.frameNanos = frameNanos
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        renderer = OrbitsRenderer(surface, width, height).also { feed(it); it.start() }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        renderer?.resize(width, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val r = renderer ?: return true
        renderer = null
        // The surface is let go once the renderer has finished with it.
        r.stop { surface.release() }
        return false
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
}
