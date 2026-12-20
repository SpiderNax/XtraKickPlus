package com.xtrakick.app.ui.tv

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight store of recently watched unfinished Kick VODs for the
 * Android TV / Google TV launcher "Watch Next" row.
 */
object TvResumeHistory {

    private const val PREFS_FILE = "tv_resume_history"
    private const val KEY_ITEMS = "items_v1"
    private const val MAX_ITEMS = 20
    internal const val MIN_RESUME_MS = 15_000L
    internal const val FINISH_THRESHOLD_MS = 30_000L

    data class ResumeItem(
        val id: String,
        val uuid: String? = null,
        val channelLogin: String? = null,
        val channelName: String? = null,
        val title: String? = null,
        val thumbnail: String? = null,
        val positionMs: Long = 0L,
        val durationSeconds: Long = 0L,
        val updatedAt: Long = System.currentTimeMillis(),
    )

    private val lock = Any()

    fun list(context: Context): List<ResumeItem> = synchronized(lock) {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, null)
            ?: return emptyList()
        parseItems(raw)
    }

    fun record(
        context: Context,
        id: String,
        uuid: String? = null,
        channelLogin: String? = null,
        channelName: String? = null,
        title: String? = null,
        thumbnail: String? = null,
        positionMs: Long,
        durationSeconds: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return
        val cleanUuid = uuid?.trim()?.takeIf { it.isNotEmpty() }
        val durationMs = if (durationSeconds > 0L) durationSeconds * 1000L else 0L
        val isFinished = durationMs > 0L && (
            positionMs >= (durationMs * 95L) / 100L ||
                (durationMs - positionMs) <= FINISH_THRESHOLD_MS
            )

        val changed = synchronized(lock) {
            val current = list(context).toMutableList()
            val existingIdx = current.indexOfFirst { item ->
                item.id == cleanId || (cleanUuid != null && item.uuid == cleanUuid)
            }
            if (isFinished) {
                if (existingIdx < 0) return@synchronized false
                current.removeAt(existingIdx)
                persist(context, current)
                return@synchronized true
            }
            if (positionMs < MIN_RESUME_MS) {
                return@synchronized false
            }
            val previous = if (existingIdx >= 0) current.removeAt(existingIdx) else null
            val merged = ResumeItem(
                id = cleanId,
                uuid = cleanUuid ?: previous?.uuid,
                channelLogin = channelLogin?.trim()?.takeIf { it.isNotEmpty() } ?: previous?.channelLogin,
                channelName = channelName?.trim()?.takeIf { it.isNotEmpty() } ?: previous?.channelName,
                title = title?.trim()?.takeIf { it.isNotEmpty() } ?: previous?.title,
                thumbnail = thumbnail?.trim()?.takeIf { it.isNotEmpty() } ?: previous?.thumbnail,
                positionMs = positionMs,
                durationSeconds = if (durationSeconds > 0L) durationSeconds else (previous?.durationSeconds ?: 0L),
                updatedAt = nowMs,
            )
            current.add(0, merged)
            if (current.size > MAX_ITEMS) {
                current.subList(MAX_ITEMS, current.size).clear()
            }
            persist(context, current)
            true
        }

        if (changed) {
            TvLauncherChannels.syncWatchNext(context)
        }
    }

    fun remove(context: Context, id: String, syncLauncher: Boolean = true) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return
        val removed = synchronized(lock) {
            val current = list(context).toMutableList()
            val didRemove = current.removeAll { it.id == cleanId || it.uuid == cleanId }
            if (didRemove) persist(context, current)
            didRemove
        }
        if (removed && syncLauncher) {
            TvLauncherChannels.syncWatchNext(context)
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            context.applicationContext
                .getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                .edit { remove(KEY_ITEMS) }
        }
    }

    /**
     * Parses duration strings in formats like "1h23m45s", "01:23:45", "23:45", or numeric seconds.
     */
    fun parseDurationToSeconds(raw: String?): Long {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return 0L
        value.toLongOrNull()?.let { numeric ->
            return if (numeric > 0L) numeric else 0L
        }
        if (value.contains(':')) {
            val parts = value.split(':').mapNotNull { it.trim().toLongOrNull() }
            return when (parts.size) {
                3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
                2 -> parts[0] * 60L + parts[1]
                else -> 0L
            }.coerceAtLeast(0L)
        }
        var total = 0L
        var matched = false
        val regex = Regex("(\\d+)([hms])", RegexOption.IGNORE_CASE)
        regex.findAll(value).forEach { match ->
            val amount = match.groupValues[1].toLongOrNull() ?: return@forEach
            matched = true
            when (match.groupValues[2].lowercase()) {
                "h" -> total += amount * 3600L
                "m" -> total += amount * 60L
                "s" -> total += amount
            }
        }
        return if (matched) total.coerceAtLeast(0L) else 0L
    }

    private fun persist(context: Context, items: List<ResumeItem>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    item.uuid?.let { put("uuid", it) }
                    item.channelLogin?.let { put("channelLogin", it) }
                    item.channelName?.let { put("channelName", it) }
                    item.title?.let { put("title", it) }
                    item.thumbnail?.let { put("thumbnail", it) }
                    put("positionMs", item.positionMs)
                    put("durationSeconds", item.durationSeconds)
                    put("updatedAt", item.updatedAt)
                },
            )
        }
        context.applicationContext
            .getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .edit { putString(KEY_ITEMS, array.toString()) }
    }

    private fun parseItems(raw: String): List<ResumeItem> = runCatching {
        val array = JSONArray(raw)
        val result = ArrayList<ResumeItem>(array.length())
        for (i in 0 until array.length()) {
            parseResumeItem(array.optJSONObject(i))?.let(result::add)
        }
        result
    }.getOrDefault(emptyList())

    private fun parseResumeItem(obj: JSONObject?): ResumeItem? {
        if (obj == null) return null
        val id = obj.optString("id").trim()
        if (id.isEmpty()) return null
        return ResumeItem(
            id = id,
            uuid = obj.optString("uuid").takeIf { it.isNotBlank() },
            channelLogin = obj.optString("channelLogin").takeIf { it.isNotBlank() },
            channelName = obj.optString("channelName").takeIf { it.isNotBlank() },
            title = obj.optString("title").takeIf { it.isNotBlank() },
            thumbnail = obj.optString("thumbnail").takeIf { it.isNotBlank() },
            positionMs = obj.optLong("positionMs", 0L),
            durationSeconds = obj.optLong("durationSeconds", 0L),
            updatedAt = obj.optLong("updatedAt", 0L),
        )
    }
}
