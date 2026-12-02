// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.data.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.core.net.toUri
import com.rhshourav.dhvon.domain.MediaFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Video thumbnails saved as small JPEGs in `filesDir/video_thumbs`, one per file, named by SHA-256 of "uri_dateModified" — so an
 * edited file gets a fresh thumbnail and an unchanged one is never decoded twice. Folder view shows the saved file the moment it
 * exists; [getOrCreateThumbnail] makes the missing ones in the background.
 */
@Singleton
class ThumbnailCache @Inject constructor(@ApplicationContext private val context: Context) {
    private val dir: File by lazy { File(context.filesDir, "video_thumbs").also { it.mkdirs() } }

    /** At most three thumbnails are decoded at once, so a fast scroll can't pin every CPU core. */
    private val gate = Semaphore(3)

    private fun fileFor(file: MediaFile): File = File(dir, sha256("${file.uri}_${file.dateModifiedSec}") + ".jpg")

    /** The saved thumbnail if it is already on disk (a cheap stat, safe to call while composing), else null. */
    fun getCachedFile(file: MediaFile): File? = fileFor(file).takeIf { it.length() > 0L }

    /** The saved thumbnail, creating it first if needed. Null when the file has no decodable frame. */
    suspend fun getOrCreateThumbnail(file: MediaFile): File? = withContext(Dispatchers.IO) {
        val out = fileFor(file)
        if (out.length() > 0L) return@withContext out
        gate.withPermit {
            if (out.length() > 0L) out else create(file, out)      // someone else may have finished it while we waited for a permit
        }
    }

    /**
     * Saves thumbnails for every video in [files], one after another. Sequential on purpose: it only ever holds one of the three permits,
     * so the thumbnails of rows the user is looking at are never stuck behind the rest of the folder.
     */
    suspend fun precache(files: List<MediaFile>) {
        for (f in files) if (f.isVideo) getOrCreateThumbnail(f)
    }

    private fun create(file: MediaFile, out: File): File? {
        val uri = file.uri.toUri()
        val source = runCatching { loadSystemThumbnail(uri) ?: grabFrame(uri) }.getOrNull() ?: return null
        val scaled = scaleDown(source)
        val tmp = File(out.parentFile, "${out.name}.${System.nanoTime()}.tmp")
        return try {
            val ok = FileOutputStream(tmp).use { scaled.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            if (ok && tmp.length() > 0L && tmp.renameTo(out)) out else null      // rename = atomic: readers never see a half-written file
        } catch (_: Exception) {
            null
        } finally {
            tmp.delete()
            if (scaled !== source) scaled.recycle()
            source.recycle()
        }
    }

    /** Android 10+: the system's own thumbnail (MediaStore or a document provider). */
    private fun loadSystemThumbnail(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val bmp = runCatching { context.contentResolver.loadThumbnail(uri, Size(THUMB_WIDTH, THUMB_HEIGHT), null) }.getOrNull() ?: return null
        return if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false).also { bmp.recycle() } else bmp
    }

    /** Everything else: a frame one second in. */
    private fun grabFrame(uri: Uri): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    private fun scaleDown(src: Bitmap): Bitmap {
        if (src.width <= THUMB_WIDTH) return src
        val h = (src.height * THUMB_WIDTH.toFloat() / src.width).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, THUMB_WIDTH, h, true)
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val THUMB_WIDTH = 320
        const val THUMB_HEIGHT = 180
    }
}
