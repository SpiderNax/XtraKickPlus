package com.xtrakick.app.ui.tv

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream

/**
 * Read-only ContentProvider serving cached 16:9 JPEG posters for Android TV / Google TV
 * Home Screen Channels and Watch Next cards.
 *
 * Google TV / Android TV launchers fetch poster URIs with a plain HTTP client that lacks
 * Kick's browser/CDN headers and sometimes fails on WebP thumbnails (showing a grey card
 * with 3 dots). Downloading through the app's Coil ImageLoader and exposing a local JPEG
 * `content://` URI avoids CDN 403s and WebP decoding issues across all TV launchers.
 */
class TvPosterContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("TvPosterContentProvider is read-only")
        }
        val fileName = uri.lastPathSegment
        if (fileName == null || !SAFE_FILE_NAME.matches(fileName)) {
            throw FileNotFoundException("Invalid poster file name")
        }
        val ctx = context ?: throw FileNotFoundException("Provider context unavailable")
        val file = File(posterDir(ctx), fileName)
        if (!file.isFile) {
            throw FileNotFoundException("Poster not found: $fileName")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        private const val DIR_NAME = "tv_posters"
        private const val POSTER_WIDTH = 640
        private const val POSTER_HEIGHT = 360
        private const val JPEG_QUALITY = 85
        private const val FETCH_TIMEOUT_MS = 6_000L
        internal val SAFE_FILE_NAME = Regex("^[A-Za-z0-9_-]{1,80}\\.jpg$")
        private val NON_SAFE_CHARS = Regex("[^A-Za-z0-9_-]")

        internal fun authority(context: Context): String = "${context.packageName}.tv-posters"

        internal fun posterDir(context: Context): File =
            File(context.applicationContext.cacheDir, DIR_NAME).apply { mkdirs() }

        internal fun sanitizeKey(rawKey: String): String {
            val cleaned = rawKey.replace(NON_SAFE_CHARS, "_").trim('_').take(70)
            return if (cleaned.isNotEmpty()) cleaned else "poster"
        }

        internal fun fileNameForKey(rawKey: String): String = "${sanitizeKey(rawKey)}.jpg"

        internal fun contentUriForFile(context: Context, fileName: String): String =
            "content://${authority(context)}/$fileName".toUri().toString()

        suspend fun cachePoster(
            context: Context,
            imageUrl: String?,
            cacheKey: String,
        ): Pair<String, String>? = withContext(Dispatchers.IO) {
            val url = imageUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
            val appContext = context.applicationContext
            val fileName = fileNameForKey(cacheKey)
            val target = File(posterDir(appContext), fileName)

            if (target.isFile && target.length() > 0L) {
                return@withContext fileName to contentUriForFile(appContext, fileName)
            }

            val bitmap = try {
                val result = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                    appContext.imageLoader.execute(
                        ImageRequest.Builder(appContext)
                            .data(url)
                            .size(POSTER_WIDTH, POSTER_HEIGHT)
                            .allowHardware(false)
                            .build(),
                    )
                }
                (result as? SuccessResult)?.image?.toBitmap()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            } ?: return@withContext null

            val temp = File(posterDir(appContext), "$fileName.tmp")
            val written = try {
                FileOutputStream(temp).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                } && temp.length() > 0L
            } catch (_: Throwable) {
                false
            }
            if (!written) {
                temp.delete()
                return@withContext null
            }
            if (!temp.renameTo(target)) {
                val _ = temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            fileName to contentUriForFile(appContext, fileName)
        }

        fun pruneUnused(context: Context, prefix: String, keepFileNames: Set<String>) {
            val dir = posterDir(context)
            dir.listFiles()?.forEach { file ->
                if (file.name.startsWith(prefix) && file.name !in keepFileNames) {
                    file.delete()
                }
            }
        }

        fun clearAll(context: Context) {
            val dir = posterDir(context)
            dir.listFiles()?.forEach { it.delete() }
        }
    }
}
