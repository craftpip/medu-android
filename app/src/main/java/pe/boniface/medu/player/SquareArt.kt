package pe.boniface.medu.player

import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors

/** The largest square from the middle of [src]; square images come back unchanged. */
fun centerSquare(src: Bitmap): Bitmap {
    val (x, y, side) = centerSquareRect(src.width, src.height)
    return if (x == 0 && y == 0 && side == src.width && side == src.height) src else Bitmap.createBitmap(src, x, y, side, side)
}

/** Left, top and side of the centred square inside a width × height image. */
fun centerSquareRect(width: Int, height: Int): Triple<Int, Int, Int> {
    val side = minOf(width, height)
    return Triple((width - side) / 2, (height - side) / 2, side)
}

/** A square tile of a mosaic: left, top and side in pixels. */
data class Tile(val left: Int, val top: Int, val side: Int)

/** A 2×2 grid for four or more covers; one full-size tile for one to three; nothing for none. */
fun mosaicTiles(size: Int, count: Int): List<Tile> {
    val half = size / 2
    return when {
        count >= 4 -> listOf(Tile(0, 0, half), Tile(size - half, 0, half), Tile(0, size - half, half), Tile(size - half, size - half, half))
        count >= 1 -> listOf(Tile(0, 0, size))
        else -> emptyList()
    }
}

/**
 * A playlist cover from its tracks' covers, as on the desktop app: each one centre-cropped
 * to a square and never stretched (Jellyfin's own collage squeezes non-square covers).
 */
fun mosaic(covers: List<Bitmap>, size: Int): Bitmap? {
    val tiles = mosaicTiles(size, covers.size)
    if (tiles.isEmpty()) return null
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(out)
    val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
    tiles.forEachIndexed { i, t ->
        val c = covers[i]
        val (x, y, side) = centerSquareRect(c.width, c.height)
        canvas.drawBitmap(c, android.graphics.Rect(x, y, x + side, y + side), android.graphics.Rect(t.left, t.top, t.left + t.side, t.top + t.side), paint)
    }
    return out
}

/** Coil transformation: crop artwork to its centre square. */
class SquareCrop : coil.transform.Transformation {
    override val cacheKey: String = "center-square"
    override suspend fun transform(input: Bitmap, size: coil.size.Size): Bitmap = centerSquare(input)
}

/** Artwork for the notification, lock screen and other controllers, cropped to its centre square. */
@UnstableApi
class SquareBitmapLoader(private val inner: BitmapLoader) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean = inner.supportsMimeType(mimeType)
    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = square(inner.decodeBitmap(data))
    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = square(inner.loadBitmap(uri))
    private fun square(f: ListenableFuture<Bitmap>): ListenableFuture<Bitmap> =
        Futures.transform(f, ::centerSquare, MoreExecutors.directExecutor())
}
