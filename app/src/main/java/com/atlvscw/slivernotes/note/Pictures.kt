package com.atlvscw.slivernotes.note

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.mutableIntStateOf
import com.atlvscw.slivernotes.proto.Image
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Rect
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A picture made ready to go into a note: its file, kept by its SHA-256, and its size as shown. */
class PreparedPicture(val sha: String, val mime: String, val file: File, val bytes: Long, val width: Int, val height: Int)

/**
 * A picture as it sits on its page (Appendix B section 5, Image), in points: the visible box's
 * middle ([cx], [cy]), its size before turning ([w], [h]), its turn in degrees clockwise, the
 * visible part of the whole picture as fractions ([cropX] to [cropH]) and whether it is locked.
 * [clip] is the lasso crop shape (item 97), x and y pairs as fractions of the whole picture, or
 * null; the picture file itself is never changed.
 */
data class Pic(
    val asset: String,
    val cx: Float,
    val cy: Float,
    val w: Float,
    val h: Float,
    val rot: Float,
    val cropX: Float = 0f,
    val cropY: Float = 0f,
    val cropW: Float = 1f,
    val cropH: Float = 1f,
    val locked: Boolean = false,
    val clip: List<Float>? = null,
) {
    /** Half the width and height of the upright box around the turned picture. */
    fun halfExtents(): Pair<Float, Float> {
        val r = Math.toRadians(rot.toDouble())
        val c = abs(cos(r)).toFloat()
        val s = abs(sin(r)).toFloat()
        return (w * c + h * s) / 2f to (w * s + h * c) / 2f
    }

    /** True when the page point ([x], [y]) is on the picture. */
    fun contains(x: Float, y: Float): Boolean {
        val (lx, ly) = toLocal(x, y)
        return abs(lx) <= w / 2f && abs(ly) <= h / 2f
    }

    /** A page point in the picture's own upright measures, from its middle. */
    fun toLocal(x: Float, y: Float): Pair<Float, Float> {
        val r = Math.toRadians(-rot.toDouble())
        val dx = x - cx
        val dy = y - cy
        return (dx * cos(r) - dy * sin(r)).toFloat() to (dx * sin(r) + dy * cos(r)).toFloat()
    }

    /** A point in the picture's own measures, from its middle, on the page. */
    fun toPage(lx: Float, ly: Float): Pair<Float, Float> {
        val r = Math.toRadians(rot.toDouble())
        return (cx + lx * cos(r) - ly * sin(r)).toFloat() to (cy + lx * sin(r) + ly * cos(r)).toFloat()
    }

    /**
     * Fully inside a page [pageW] by [pageH] (items 94.5, 94.6): shrunk if it is too big, turned
     * or not, so all its corners fit, then pushed in. Nothing is ever cut off.
     */
    fun inside(pageW: Float, pageH: Float): Pic {
        var p = this
        val (ex, ey) = p.halfExtents()
        if (ex * 2f > pageW || ey * 2f > pageH) {
            val k = min(pageW / (ex * 2f), pageH / (ey * 2f))
            p = p.copy(w = p.w * k, h = p.h * k)
        }
        val (ex2, ey2) = p.halfExtents()
        return p.copy(cx = p.cx.coerceIn(ex2, max(ex2, pageW - ex2)), cy = p.cy.coerceIn(ey2, max(ey2, pageH - ey2)))
    }

    fun toImage(): Image = Image.newBuilder()
        .setAsset(asset)
        .setFrame(Rect.newBuilder().setX(cx - w / 2f).setY(cy - h / 2f).setW(w).setH(h))
        .setRotation(rot)
        .setCrop(Rect.newBuilder().setX(cropX).setY(cropY).setW(cropW).setH(cropH))
        .setLocked(locked)
        .apply { clip?.let { addAllClipPath(it) } }
        .build()

    companion object {
        fun of(image: Image): Pic {
            val f = image.frame
            val c = if (image.hasCrop() && image.crop.w > 0f && image.crop.h > 0f) image.crop else null
            return Pic(
                asset = image.asset,
                cx = f.x + f.w / 2f,
                cy = f.y + f.h / 2f,
                w = f.w,
                h = f.h,
                rot = image.rotation,
                cropX = c?.x ?: 0f,
                cropY = c?.y ?: 0f,
                cropW = c?.w ?: 1f,
                cropH = c?.h ?: 1f,
                locked = image.locked,
                clip = image.clipPathList.takeIf { it.size >= 6 }?.toList(),
            )
        }
    }
}

/**
 * Pictures brought into notes (items 2, 94; Appendix B section 10 rule 3), and the pictures kept
 * ready to draw.
 */
object Pictures {
    /** A picture's own size in points: one pixel is 0.75 point (96 pixels to the inch). */
    const val PT_PER_PX = 0.75f

    /**
     * Reads a picture the user picked and makes it ready for a note (off the main thread). The
     * file goes in exactly as it is, whatever its size or kind, EXIF and all; it is only shown
     * smaller (the designer, issue #41, which replaces Appendix B section 10 rule 3.2). Null if
     * it is not a picture Android can open.
     */
    suspend fun prepare(context: Context, uri: Uri): PreparedPicture? = withContext(Dispatchers.IO) {
        try {
            val app = context.applicationContext
            val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@withContext null
            val type = (app.contentResolver.getType(uri) ?: "").lowercase(Locale.US)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val mime = (bounds.outMimeType ?: type).lowercase(Locale.US).ifEmpty { type }
            var w = bounds.outWidth
            var h = bounds.outHeight
            if (w <= 0 || h <= 0) {
                // A kind BitmapFactory cannot measure: Android's decoder measures it.
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, info, _ ->
                    w = info.size.width
                    h = info.size.height
                    decoder.setTargetSize(1, 1)
                }.recycle()
            }
            if (w <= 0 || h <= 0 || !mime.startsWith("image/")) return@withContext null
            // Shown turned by its EXIF, so its size as shown has the sides swapped.
            if (turnedOnItsSide(bytes)) {
                val t = w
                w = h
                h = t
            }
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val file = File(app.cacheDir, "pictures/$sha.${NoteFormat.assetExtension(mime)}")
            if (!(file.exists() && file.length() == bytes.size.toLong())) {
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".part")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    return@withContext null
                }
            }
            PreparedPicture(sha, mime, file, bytes.size.toLong(), w, h)
        } catch (e: Exception) {
            Log.w("SliverNotes", "A picture could not be brought in", e)
            null
        }
    }

    private fun turnedOnItsSide(bytes: ByteArray): Boolean = try {
        when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE -> true
            else -> false
        }
    } catch (_: Exception) {
        false
    }

    /**
     * Where a new picture goes (the designer, issue #41): in the exact middle of its page, about
     * a third of the page's size (it fits a box with the page's shape and a third of its area),
     * never bigger than its own size. Only how it is shown; the file is never changed.
     */
    fun placed(p: PreparedPicture, pageW: Float, pageH: Float): Pic {
        val third = kotlin.math.sqrt(1f / 3f)
        var w = p.width * PT_PER_PX
        var h = p.height * PT_PER_PX
        val k = min(1f, min(pageW * third / w, pageH * third / h))
        w *= k
        h *= k
        return Pic(asset = p.sha, cx = pageW / 2f, cy = pageH / 2f, w = w, h = h, rot = 0f).inside(pageW, pageH)
    }

    /** The page's pictures, bottom to top. */
    fun of(items: List<Item>): List<Pair<Item, Pic>> {
        val out = ArrayList<Pair<Item, Pic>>()
        for (item in items) if (item.kindCase == Item.KindCase.IMAGE && item.image.hasFrame()) out += item to Pic.of(item.image)
        return out
    }

    // ---- Kept ready to draw ----

    /** Pictures by asset, at most 2048 pixels on their long side; about 96 MB of them at most. */
    private val bitmaps = object : LruCache<String, Bitmap>(96 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** Goes up each time a picture is ready, so the pages are drawn again. Main thread only. */
    val ready = mutableIntStateOf(0)

    private val loading = HashSet<String>()

    fun cached(sha: String): Bitmap? = bitmaps.get(sha)

    /** Makes the picture [sha] ready to draw, if it is not already. */
    suspend fun load(session: NoteSession, sha: String) {
        if (bitmaps.get(sha) != null) return
        synchronized(loading) { if (!loading.add(sha)) return }
        try {
            val file = session.imageFile(sha) ?: return
            val bitmap = withContext(Dispatchers.IO) {
                try {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                        val sw = info.size.width
                        val sh = info.size.height
                        val k = min(1f, 2048f / max(sw, sh))
                        if (k < 1f) decoder.setTargetSize(max(1, (sw * k).roundToInt()), max(1, (sh * k).roundToInt()))
                    }
                } catch (e: Exception) {
                    Log.w("SliverNotes", "A picture could not be drawn", e)
                    null
                }
            } ?: return
            bitmaps.put(sha, bitmap)
            ready.intValue++
        } finally {
            synchronized(loading) { loading.remove(sha) }
        }
    }

    /**
     * Draws a picture on a page drawn [scale] pixels to the point: its whole picture laid out so
     * only its visible part shows, turned about its middle.
     */
    fun draw(canvas: android.graphics.Canvas, pic: Pic, bitmap: Bitmap, scale: Float, paint: android.graphics.Paint) {
        val fullW = pic.w / pic.cropW
        val fullH = pic.h / pic.cropH
        val left = -pic.w / 2f - pic.cropX * fullW
        val top = -pic.h / 2f - pic.cropY * fullH
        val save = canvas.save()
        canvas.translate(pic.cx * scale, pic.cy * scale)
        canvas.rotate(pic.rot)
        canvas.clipRect(-pic.w / 2f * scale, -pic.h / 2f * scale, pic.w / 2f * scale, pic.h / 2f * scale)
        pic.clip?.let { pts ->
            // Lasso crop (item 97): only the inside of the drawn shape shows.
            val path = android.graphics.Path()
            var k = 0
            while (k + 1 < pts.size) {
                val x = (left + pts[k] * fullW) * scale
                val y = (top + pts[k + 1] * fullH) * scale
                if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                k += 2
            }
            path.close()
            canvas.clipPath(path)
        }
        canvas.drawBitmap(
            bitmap,
            null,
            android.graphics.RectF(left * scale, top * scale, (left + fullW) * scale, (top + fullH) * scale),
            paint,
        )
        canvas.restoreToCount(save)
    }
}
