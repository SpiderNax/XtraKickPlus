package com.xtrakick.app.ui.tv

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.tv.TvContract
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.edit
import androidx.core.net.toUri
import com.xtrakick.app.R
import com.xtrakick.app.model.ui.Stream
import com.xtrakick.app.ui.main.MainActivity
import com.xtrakick.app.util.AppConstants
import com.xtrakick.app.util.isTvDevice
import com.xtrakick.app.util.prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale

/**
 * Android TV / Google TV Home Launcher integration:
 * Preview Channel "Followed Live" showing currently live followed Kick streamers.
 */
object TvLauncherChannels {

    private const val PREFS_FILE = "tv_launcher_channels"
    private const val KEY_FOLLOWED_CHANNEL_ID = "followed_channel_id"
    private const val KEY_BROWSABLE_REQUESTED = "followed_browsable_requested"
    internal const val PROVIDER_FOLLOWED = "xtrakick_followed_live"
    internal const val MAX_LIVE_PROGRAMS = 12
    private const val THUMBNAIL_BUCKET_MS = 5 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var liveSyncJob: Job? = null

    fun isEnabled(context: Context): Boolean {
        return context.isTvDevice() &&
            context.prefs().getBoolean(AppConstants.TV_HOME_CHANNEL_ENABLED, true)
    }

    fun syncFollowedLive(context: Context, streams: List<Stream>) {
        if (!isEnabled(context)) return
        val appContext = context.applicationContext
        val snapshot = streams.filter { !it.channelLogin.isNullOrBlank() }.take(MAX_LIVE_PROGRAMS)
        liveSyncJob?.cancel()
        liveSyncJob = scope.launch {
            runSafely { writeFollowedChannel(appContext, snapshot) }
        }
    }

    fun deleteAllAsync(context: Context) {
        val appContext = context.applicationContext
        liveSyncJob?.cancel()
        scope.launch {
            runSafely { deleteAll(appContext) }
        }
    }

    internal suspend fun writeFollowedChannel(
        context: Context,
        streams: List<Stream>,
        forceRequestBrowsable: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val resolver = context.contentResolver
        val prefs = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        val channelId = getOrCreateFollowedChannel(context, prefs, forceRequestBrowsable) ?: return

        val capped = streams.filter { !it.channelLogin.isNullOrBlank() }.take(MAX_LIVE_PROGRAMS)
        val stampBucket = nowMs / THUMBNAIL_BUCKET_MS
        val posterSemaphore = Semaphore(4)
        val cachedPosters = coroutineScope {
            capped.map { stream ->
                async {
                    posterSemaphore.withPermit {
                        cacheStreamPoster(context, stream, stampBucket)
                    }
                }
            }.awaitAll()
        }

        val keptFiles = cachedPosters.mapNotNull { it?.first }.toSet()
        runSafely { TvPosterContentProvider.pruneUnused(context, "live_", keptFiles) }

        runSafely {
            resolver.delete(
                TvContract.buildPreviewProgramsUriForChannel(channelId),
                null,
                null,
            )
        }

        val total = capped.size
        capped.forEachIndexed { index, stream ->
            val values = buildLiveProgramValues(
                context = context,
                channelId = channelId,
                stream = stream,
                weight = (total - index) * 10,
                stampBucket = stampBucket,
                posterUriOverride = cachedPosters[index]?.second,
            ) ?: return@forEachIndexed
            runSafely {
                resolver.insert(TvContract.PreviewPrograms.CONTENT_URI, values)
            }
        }
    }

    private suspend fun cacheStreamPoster(
        context: Context,
        stream: Stream,
        stampBucket: Long,
    ): Pair<String, String>? {
        val login = stream.channelLogin?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        val key = "live_${login}_$stampBucket"
        val rawThumb = stream.thumbnail?.takeIf { it.isNotBlank() }
        if (rawThumb != null) {
            TvPosterContentProvider.cachePoster(context, rawThumb, key)?.let { return it }
        }
        val rawLogo = stream.channelLogo?.takeIf { it.isNotBlank() }
        if (rawLogo != null) {
            TvPosterContentProvider.cachePoster(context, rawLogo, "${key}_logo")?.let { return it }
        }
        return null
    }

    internal fun deleteAll(context: Context) {
        val resolver = context.contentResolver
        val prefs = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        val savedId = prefs.getLong(KEY_FOLLOWED_CHANNEL_ID, -1L)
        if (savedId > 0L) {
            runSafely { resolver.delete(TvContract.buildChannelUri(savedId), null, null) }
        }
        runSafely {
            resolver.query(
                TvContract.Channels.CONTENT_URI,
                arrayOf(TvContract.Channels._ID, TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == PROVIDER_FOLLOWED) {
                        val rowId = cursor.getLong(0)
                        runSafely { resolver.delete(TvContract.buildChannelUri(rowId), null, null) }
                    }
                }
            }
        }
        prefs.edit {
            remove(KEY_FOLLOWED_CHANNEL_ID)
            remove(KEY_BROWSABLE_REQUESTED)
        }
        runSafely { TvPosterContentProvider.clearAll(context) }
    }

    internal fun buildLiveProgramValues(
        context: Context,
        channelId: Long,
        stream: Stream,
        weight: Int,
        stampBucket: Long,
        posterUriOverride: String? = null,
    ): ContentValues? {
        val login = stream.channelLogin?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = stream.channelName?.trim()?.takeIf { it.isNotEmpty() } ?: login
        val game = stream.gameName?.trim()?.takeIf { it.isNotEmpty() }
        val cardTitle = if (game != null) "$name · $game" else name
        val poster = posterUriOverride?.takeIf { it.isNotBlank() } ?: resolvePosterUri(stream, stampBucket)
        val providerId = buildLiveProviderId(login, stream.id)
        val intentUri = buildLiveIntentUri(context, stream) ?: return null

        return ContentValues().apply {
            put(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID, channelId)
            put(TvContract.PreviewPrograms.COLUMN_TYPE, TvContract.PreviewPrograms.TYPE_EVENT)
            put(TvContract.PreviewPrograms.COLUMN_LIVE, 1)
            put(TvContract.PreviewPrograms.COLUMN_TITLE, cardTitle)
            put(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION, stream.title.orEmpty())
            poster?.let { put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI, it) }
            put(
                TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
                TvContract.PreviewPrograms.ASPECT_RATIO_16_9,
            )
            put(TvContract.PreviewPrograms.COLUMN_INTENT_URI, intentUri)
            put(TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, providerId)
            put(TvContract.PreviewPrograms.COLUMN_WEIGHT, weight)
        }
    }

    internal fun buildLiveIntentUri(context: Context, stream: Stream): String? {
        val login = stream.channelLogin?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return Intent(context, MainActivity::class.java).apply {
            action = MainActivity.INTENT_LIVE_NOTIFICATION
            putExtra(MainActivity.KEY_CHANNEL_LOGIN, login)
            stream.channelId?.takeIf { it.isNotBlank() }?.let { putExtra(MainActivity.KEY_CHANNEL_ID, it) }
            stream.channelName?.takeIf { it.isNotBlank() }?.let { putExtra(MainActivity.KEY_CHANNEL_NAME, it) }
            putExtra(MainActivity.KEY_STREAM_SOURCE, stream.source ?: AppConstants.KICK)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }.toUri(Intent.URI_INTENT_SCHEME)
    }

    internal fun resolvePosterUri(stream: Stream, stampBucket: Long): String? {
        val rawThumb = stream.thumbnail?.takeIf { it.isNotBlank() }
        if (rawThumb != null) {
            return appendCacheBuster(rawThumb, stampBucket, stream.id)
        }
        return stream.channelLogo?.takeIf { it.isNotBlank() }
    }

    internal fun appendCacheBuster(url: String, stampBucket: Long, streamId: String? = null): String {
        val uri = runCatching { url.toUri() }.getOrNull() ?: return url
        val builder = uri.buildUpon()
            .appendQueryParameter("t", stampBucket.toString())
        streamId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            builder.appendQueryParameter("s", it)
        }
        return builder.build().toString()
    }

    internal fun buildLiveProviderId(login: String, streamId: String?): String {
        val normalized = login.lowercase(Locale.ROOT)
        val cleanStreamId = streamId?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanStreamId != null) "live_${normalized}_$cleanStreamId" else "live_$normalized"
    }

    private fun getOrCreateFollowedChannel(
        context: Context,
        prefs: SharedPreferences,
        forceRequestBrowsable: Boolean,
    ): Long? {
        val resolver = context.contentResolver
        val savedId = prefs.getLong(KEY_FOLLOWED_CHANNEL_ID, -1L)
        if (savedId > 0L) {
            val exists = runCatching {
                resolver.query(
                    TvContract.buildChannelUri(savedId),
                    arrayOf(TvContract.Channels._ID),
                    null,
                    null,
                    null,
                )?.use { it.moveToFirst() } == true
            }.getOrDefault(false)
            if (exists) {
                if (forceRequestBrowsable) {
                    runSafely { TvContract.requestChannelBrowsable(context, savedId) }
                }
                return savedId
            }
        }

        val existingByProvider = runCatching {
            resolver.query(
                TvContract.Channels.CONTENT_URI,
                arrayOf(TvContract.Channels._ID, TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == PROVIDER_FOLLOWED) {
                        return@use cursor.getLong(0)
                    }
                }
                null
            }
        }.getOrNull()

        if (existingByProvider != null && existingByProvider > 0L) {
            prefs.edit { putLong(KEY_FOLLOWED_CHANNEL_ID, existingByProvider) }
            if (forceRequestBrowsable) {
                runSafely { TvContract.requestChannelBrowsable(context, existingByProvider) }
            }
            return existingByProvider
        }

        val appIntentUri = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .toUri(Intent.URI_INTENT_SCHEME)
        val channelValues = ContentValues().apply {
            put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_PREVIEW)
            put(TvContract.Channels.COLUMN_DISPLAY_NAME, context.getString(R.string.tv_home_channel_live_followed))
            put(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI, appIntentUri)
            put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID, PROVIDER_FOLLOWED)
        }
        val uri = runCatching { resolver.insert(TvContract.Channels.CONTENT_URI, channelValues) }.getOrNull()
            ?: return null
        val channelId = ContentUris.parseId(uri).takeIf { it > 0L } ?: return null
        prefs.edit { putLong(KEY_FOLLOWED_CHANNEL_ID, channelId) }

        writeChannelLogo(context, channelId)
        if (forceRequestBrowsable || !prefs.getBoolean(KEY_BROWSABLE_REQUESTED, false)) {
            prefs.edit { putBoolean(KEY_BROWSABLE_REQUESTED, true) }
            runSafely { TvContract.requestChannelBrowsable(context, channelId) }
        }
        return channelId
    }

    private fun writeChannelLogo(context: Context, channelId: Long) {
        runSafely {
            val drawable = AppCompatResources.getDrawable(context, R.mipmap.ic_launcher) ?: return
            val size = 96
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            context.contentResolver.openOutputStream(TvContract.buildChannelLogoUri(channelId))?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }

    internal inline fun runSafely(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // TV provider may be unavailable or deny writes on non-standard launchers.
        }
    }
}
