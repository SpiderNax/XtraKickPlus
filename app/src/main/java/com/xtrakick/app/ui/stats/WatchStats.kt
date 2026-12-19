package com.xtrakick.app.ui.stats

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Local watch statistics store shared by both the TV and Mobile Statistics screens.
 * Modeled after XtraPlus's TvStats: tracks watch time per day, per streamer, per category,
 * hourly distribution, longest continuous session, streams opened, chat messages sent,
 * and daily watch streaks.
 */
object WatchStats {

    private const val PREFS_FILE = "watch_stats_v1"
    private const val KEY_SINCE = "since"
    private const val KEY_WATCH_MS = "watch_ms"
    private const val KEY_STREAMS = "streams"
    private const val KEY_MESSAGES = "messages"
    private const val KEY_DAYS = "days"
    private const val KEY_STREAMS_DAYS = "streams_days"
    private const val KEY_MESSAGES_DAYS = "messages_days"
    private const val KEY_STREAMER_DAYS = "streamer_days"
    private const val KEY_STREAMER_NAMES = "streamer_names"
    private const val KEY_STREAMER_AVATARS = "streamer_avatars"
    private const val KEY_GAME_DAYS = "game_days"
    private const val KEY_HOURS = "hours"
    private const val KEY_LONGEST_MS = "longest_ms"
    private const val KEY_LONGEST_LOGIN = "longest_login"
    private const val KEY_LONGEST_NAME = "longest_name"
    private const val KEY_LONGEST_AT = "longest_at"

    private const val KEEP_DAYS = 400
    private const val WRITE_DEBOUNCE_MS = 4_000L
    private const val SESSION_GAP_MS = 120_000L

    data class DailyWatch(
        val dayKey: String,
        val shortLabel: String,
        val watchMs: Long,
    )

    data class RankedStat(
        val key: String,
        val displayName: String,
        val avatarUrl: String?,
        val watchMs: Long,
    )

    data class Detail(
        val totalWatchMs: Long,
        val streamsCount: Int,
        val messagesCount: Int,
        val activeDays: Int,
        val currentStreakDays: Int,
        val bestStreakDays: Int,
        val since: Long,
        val dailySeries: List<DailyWatch>,
        val topStreamers: List<RankedStat>,
        val topCategories: List<RankedStat>,
        val hourlyWatchMs: LongArray,
        val peakHour: Int,
        val longestSessionMs: Long,
        val longestSessionStreamer: String?,
        val longestSessionAt: Long,
        val mostActiveDayLabel: String?,
        val mostActiveDayMs: Long,
    )

    private sealed class PendingOp {
        class WatchTime(
            val now: Long,
            val channelLogin: String?,
            val channelName: String?,
            val ms: Long,
            val gameName: String?,
            val channelLogo: String?,
        ) : PendingOp()

        class Increment(val totalKey: String, val daysKey: String, val now: Long) : PendingOp()
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingOps = ArrayList<PendingOp>()
    private var pendingFlushJob: Job? = null

    private var sessionLogin: String? = null
    private var sessionName: String? = null
    private var sessionMs: Long = 0L
    private var sessionLastAt: Long = 0L

    val changes = MutableStateFlow(0L)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    fun recordStreamOpened(context: Context) {
        enqueue(context, PendingOp.Increment(KEY_STREAMS, KEY_STREAMS_DAYS, System.currentTimeMillis()))
    }

    fun recordChatMessage(context: Context) {
        enqueue(context, PendingOp.Increment(KEY_MESSAGES, KEY_MESSAGES_DAYS, System.currentTimeMillis()))
    }

    fun recordWatchTime(
        context: Context,
        channelLogin: String?,
        channelName: String?,
        deltaMs: Long,
        gameName: String?,
        channelLogo: String?,
    ) {
        if (deltaMs <= 0L) return
        val clampedMs = deltaMs.coerceAtMost(300_000L)
        enqueue(
            context,
            PendingOp.WatchTime(
                now = System.currentTimeMillis(),
                channelLogin = channelLogin?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() },
                channelName = channelName?.trim()?.takeIf { it.isNotEmpty() },
                ms = clampedMs,
                gameName = gameName?.trim()?.takeIf { it.isNotEmpty() },
                channelLogo = channelLogo?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )
    }

    @Synchronized
    private fun enqueue(context: Context, op: PendingOp) {
        val appCtx = context.applicationContext
        pendingOps.add(op)
        pendingFlushJob?.cancel()
        pendingFlushJob = ioScope.launch {
            delay(WRITE_DEBOUNCE_MS)
            flushPending(appCtx)
        }
    }

    @Synchronized
    fun flushPending(context: Context) {
        pendingFlushJob?.cancel()
        pendingFlushJob = null
        if (pendingOps.isEmpty()) return

        val ops: List<PendingOp> = pendingOps.toList()
        pendingOps.clear()

        val p = prefs(context)
        var since = p.getLong(KEY_SINCE, 0L)
        var totalWatchMs = p.getLong(KEY_WATCH_MS, 0L)
        var totalStreams = p.getInt(KEY_STREAMS, 0)
        var totalMessages = p.getInt(KEY_MESSAGES, 0)
        val days = parseJsonObject(p.getString(KEY_DAYS, null))
        val streamsDays = parseJsonObject(p.getString(KEY_STREAMS_DAYS, null))
        val messagesDays = parseJsonObject(p.getString(KEY_MESSAGES_DAYS, null))
        val streamerDays = parseJsonObject(p.getString(KEY_STREAMER_DAYS, null))
        val streamerNames = parseJsonObject(p.getString(KEY_STREAMER_NAMES, null))
        val streamerAvatars = parseJsonObject(p.getString(KEY_STREAMER_AVATARS, null))
        val gameDays = parseJsonObject(p.getString(KEY_GAME_DAYS, null))
        val hours = parseLongArray24(p.getString(KEY_HOURS, null))
        var longestMs = p.getLong(KEY_LONGEST_MS, 0L)
        var longestLogin = p.getString(KEY_LONGEST_LOGIN, null)
        var longestName = p.getString(KEY_LONGEST_NAME, null)
        var longestAt = p.getLong(KEY_LONGEST_AT, 0L)

        for (op in ops) {
            when (op) {
                is PendingOp.Increment -> {
                    if (since == 0L) since = op.now
                    val dayKey = formatDayKey(op.now)
                    if (op.totalKey == KEY_STREAMS) {
                        totalStreams += 1
                        streamsDays.put(dayKey, streamsDays.optInt(dayKey, 0) + 1)
                    } else if (op.totalKey == KEY_MESSAGES) {
                        totalMessages += 1
                        messagesDays.put(dayKey, messagesDays.optInt(dayKey, 0) + 1)
                    }
                }

                is PendingOp.WatchTime -> {
                    if (since == 0L) since = op.now
                    val dayKey = formatDayKey(op.now)
                    totalWatchMs += op.ms
                    days.put(dayKey, days.optLong(dayKey, 0L) + op.ms)

                    val cal = Calendar.getInstance().apply { timeInMillis = op.now }
                    val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
                    hours[hour] = hours[hour] + op.ms

                    val login = op.channelLogin
                    if (login != null) {
                        val dayObj = streamerDays.optJSONObject(dayKey) ?: JSONObject().also {
                            streamerDays.put(dayKey, it)
                        }
                        dayObj.put(login, dayObj.optLong(login, 0L) + op.ms)
                        if (op.channelName != null) {
                            streamerNames.put(login, op.channelName)
                        }
                        if (op.channelLogo != null) {
                            streamerAvatars.put(login, op.channelLogo)
                        }

                        if (sessionLogin == login && (op.now - sessionLastAt) <= SESSION_GAP_MS) {
                            sessionMs += op.ms
                        } else {
                            sessionLogin = login
                            sessionName = op.channelName ?: login
                            sessionMs = op.ms
                        }
                        if (op.channelName != null) {
                            sessionName = op.channelName
                        }
                        sessionLastAt = op.now

                        if (sessionMs > longestMs) {
                            longestMs = sessionMs
                            longestLogin = login
                            longestName = sessionName ?: login
                            longestAt = op.now
                        }
                    }

                    val game = op.gameName
                    if (game != null) {
                        val dayObj = gameDays.optJSONObject(dayKey) ?: JSONObject().also {
                            gameDays.put(dayKey, it)
                        }
                        dayObj.put(game, dayObj.optLong(game, 0L) + op.ms)
                    }
                }
            }
        }

        val cutoffKey = dayKeyOffset(-KEEP_DAYS)
        pruneOldDays(days, cutoffKey)
        pruneOldDays(streamsDays, cutoffKey)
        pruneOldDays(messagesDays, cutoffKey)
        pruneOldDays(streamerDays, cutoffKey)
        pruneOldDays(gameDays, cutoffKey)

        p.edit {
            putLong(KEY_SINCE, since)
            putLong(KEY_WATCH_MS, totalWatchMs)
            putInt(KEY_STREAMS, totalStreams)
            putInt(KEY_MESSAGES, totalMessages)
            putString(KEY_DAYS, days.toString())
            putString(KEY_STREAMS_DAYS, streamsDays.toString())
            putString(KEY_MESSAGES_DAYS, messagesDays.toString())
            putString(KEY_STREAMER_DAYS, streamerDays.toString())
            putString(KEY_STREAMER_NAMES, streamerNames.toString())
            putString(KEY_STREAMER_AVATARS, streamerAvatars.toString())
            putString(KEY_GAME_DAYS, gameDays.toString())
            putString(KEY_HOURS, JSONArray().apply { hours.forEach { put(it) } }.toString())
            putLong(KEY_LONGEST_MS, longestMs)
            putString(KEY_LONGEST_LOGIN, longestLogin)
            putString(KEY_LONGEST_NAME, longestName)
            putLong(KEY_LONGEST_AT, longestAt)
        }
        changes.value = System.nanoTime()
    }

    @Synchronized
    fun reset(context: Context) {
        pendingFlushJob?.cancel()
        pendingFlushJob = null
        pendingOps.clear()
        sessionLogin = null
        sessionName = null
        sessionMs = 0L
        sessionLastAt = 0L
        prefs(context).edit { clear() }
        changes.value = System.nanoTime()
    }

    fun detail(context: Context, periodDays: Int?): Detail {
        flushPending(context)
        val p = prefs(context)
        val since = p.getLong(KEY_SINCE, 0L)
        val days = parseJsonObject(p.getString(KEY_DAYS, null))
        val streamsDays = parseJsonObject(p.getString(KEY_STREAMS_DAYS, null))
        val messagesDays = parseJsonObject(p.getString(KEY_MESSAGES_DAYS, null))
        val streamerDays = parseJsonObject(p.getString(KEY_STREAMER_DAYS, null))
        val streamerNames = parseJsonObject(p.getString(KEY_STREAMER_NAMES, null))
        val streamerAvatars = parseJsonObject(p.getString(KEY_STREAMER_AVATARS, null))
        val gameDays = parseJsonObject(p.getString(KEY_GAME_DAYS, null))
        val hours = parseLongArray24(p.getString(KEY_HOURS, null))

        val chartDays = periodDays ?: 30
        val allowedKeys: Set<String>? = periodDays?.let { count ->
            (0 until count).map { offset -> dayKeyOffset(-offset) }.toSet()
        }

        var totalWatchMs = 0L
        var activeDays = 0
        var mostActiveDayKey: String? = null
        var mostActiveDayMs = 0L

        if (allowedKeys == null) {
            totalWatchMs = p.getLong(KEY_WATCH_MS, 0L)
            val iter = days.keys()
            while (iter.hasNext()) {
                val key = iter.next()
                val ms = days.optLong(key, 0L)
                if (ms > 0L) {
                    activeDays += 1
                    if (ms > mostActiveDayMs) {
                        mostActiveDayMs = ms
                        mostActiveDayKey = key
                    }
                }
            }
        } else {
            for (key in allowedKeys) {
                val ms = days.optLong(key, 0L)
                totalWatchMs += ms
                if (ms > 0L) {
                    activeDays += 1
                    if (ms > mostActiveDayMs) {
                        mostActiveDayMs = ms
                        mostActiveDayKey = key
                    }
                }
            }
        }

        val streamsCount = if (allowedKeys == null) {
            p.getInt(KEY_STREAMS, 0)
        } else {
            allowedKeys.sumOf { streamsDays.optInt(it, 0) }
        }

        val messagesCount = if (allowedKeys == null) {
            p.getInt(KEY_MESSAGES, 0)
        } else {
            allowedKeys.sumOf { messagesDays.optInt(it, 0) }
        }

        val dailySeries = buildDailySeries(days, chartDays)

        val streamerTotals = HashMap<String, Long>()
        accumulateNested(streamerDays, allowedKeys, streamerTotals)
        val topStreamers = streamerTotals.entries
            .filter { it.value > 0L }
            .sortedByDescending { it.value }
            .take(6)
            .map { (login, ms) ->
                RankedStat(
                    key = login,
                    displayName = streamerNames.optString(login, login).ifBlank { login },
                    avatarUrl = streamerAvatars.optString(login, "").ifBlank { null },
                    watchMs = ms,
                )
            }

        val gameTotals = HashMap<String, Long>()
        accumulateNested(gameDays, allowedKeys, gameTotals)
        val topCategories = gameTotals.entries
            .filter { it.value > 0L }
            .sortedByDescending { it.value }
            .take(6)
            .map { (name, ms) ->
                RankedStat(
                    key = name,
                    displayName = name,
                    avatarUrl = null,
                    watchMs = ms,
                )
            }

        var peakHour = -1
        var peakHourMs = 0L
        for (h in 0 until 24) {
            if (hours[h] > peakHourMs) {
                peakHourMs = hours[h]
                peakHour = h
            }
        }

        val (currentStreak, bestStreak) = computeStreaks(days)

        val longestMs = p.getLong(KEY_LONGEST_MS, 0L)
        val longestStreamer = p.getString(KEY_LONGEST_NAME, null)
            ?.takeIf { it.isNotBlank() }
            ?: p.getString(KEY_LONGEST_LOGIN, null)
        val longestAt = p.getLong(KEY_LONGEST_AT, 0L)

        return Detail(
            totalWatchMs = totalWatchMs,
            streamsCount = streamsCount,
            messagesCount = messagesCount,
            activeDays = activeDays,
            currentStreakDays = currentStreak,
            bestStreakDays = bestStreak,
            since = since,
            dailySeries = dailySeries,
            topStreamers = topStreamers,
            topCategories = topCategories,
            hourlyWatchMs = hours,
            peakHour = peakHour,
            longestSessionMs = longestMs,
            longestSessionStreamer = longestStreamer,
            longestSessionAt = longestAt,
            mostActiveDayLabel = mostActiveDayKey?.let(::formatReadableDay),
            mostActiveDayMs = mostActiveDayMs,
        )
    }

    private fun buildDailySeries(days: JSONObject, count: Int): List<DailyWatch> {
        val result = ArrayList<DailyWatch>(count)
        val cal = Calendar.getInstance()
        val keyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val labelFmt = if (count <= 7) {
            SimpleDateFormat("EEE", Locale.getDefault())
        } else {
            SimpleDateFormat("d", Locale.US)
        }
        cal.add(Calendar.DAY_OF_YEAR, -(count - 1))
        for (i in 0 until count) {
            val date = cal.time
            val key = keyFmt.format(date)
            result.add(
                DailyWatch(
                    dayKey = key,
                    shortLabel = labelFmt.format(date),
                    watchMs = days.optLong(key, 0L),
                ),
            )
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return result
    }

    private fun computeStreaks(days: JSONObject): Pair<Int, Int> {
        val activeSet = HashSet<String>()
        val iter = days.keys()
        while (iter.hasNext()) {
            val key = iter.next()
            if (days.optLong(key, 0L) > 0L) activeSet.add(key)
        }
        if (activeSet.isEmpty()) return 0 to 0

        // Current streak ending today or yesterday
        var current = 0
        var offset = 0
        if (!activeSet.contains(dayKeyOffset(0)) && activeSet.contains(dayKeyOffset(-1))) {
            offset = -1
        }
        while (activeSet.contains(dayKeyOffset(offset))) {
            current += 1
            offset -= 1
        }

        // Best streak across stored history
        val sorted = activeSet.sorted()
        var best = 1
        var run = 1
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        for (i in 1 until sorted.size) {
            val prev = runCatching { fmt.parse(sorted[i - 1])?.time }.getOrNull() ?: continue
            val curr = runCatching { fmt.parse(sorted[i])?.time }.getOrNull() ?: continue
            val diffDays = ((curr - prev) + 43_200_000L) / 86_400_000L
            if (diffDays == 1L) {
                run += 1
                if (run > best) best = run
            } else if (diffDays > 1L) {
                run = 1
            }
        }
        return current to maxOf(best, current)
    }

    private fun accumulateNested(
        source: JSONObject,
        allowedKeys: Set<String>?,
        out: MutableMap<String, Long>,
    ) {
        val iter = source.keys()
        while (iter.hasNext()) {
            val dayKey = iter.next()
            if (allowedKeys != null && dayKey !in allowedKeys) continue
            val dayObj = source.optJSONObject(dayKey) ?: continue
            val inner = dayObj.keys()
            while (inner.hasNext()) {
                val k = inner.next()
                val v = dayObj.optLong(k, 0L)
                if (v > 0L) {
                    out[k] = (out[k] ?: 0L) + v
                }
            }
        }
    }

    private fun pruneOldDays(obj: JSONObject, cutoffKey: String) {
        val toRemove = ArrayList<String>()
        val iter = obj.keys()
        while (iter.hasNext()) {
            val key = iter.next()
            if (key < cutoffKey) toRemove.add(key)
        }
        for (k in toRemove) obj.remove(k)
    }

    private fun parseJsonObject(raw: String?): JSONObject =
        if (raw.isNullOrBlank()) JSONObject() else runCatching { JSONObject(raw) }.getOrElse { JSONObject() }

    private fun parseLongArray24(raw: String?): LongArray {
        val arr = LongArray(24)
        if (raw.isNullOrBlank()) return arr
        try {
            val json = JSONArray(raw)
            for (i in 0 until minOf(24, json.length())) {
                arr[i] = json.optLong(i, 0L)
            }
        } catch (_: Exception) {
        }
        return arr
    }

    private fun formatDayKey(timeMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMs))

    private fun dayKeyOffset(daysOffset: Int): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, daysOffset)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }

    private fun formatReadableDay(dayKey: String): String {
        val parsed = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(dayKey) }.getOrNull()
        return if (parsed != null) {
            SimpleDateFormat("MMM d", Locale.getDefault()).format(parsed)
        } else {
            dayKey
        }
    }

    fun formatDuration(ms: Long): String {
        val totalMinutes = ms / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L -> "${hours}h ${minutes}m"
            minutes > 0L -> "${minutes}m"
            ms >= 1_000L -> "${ms / 1_000L}s"
            else -> "0m"
        }
    }
}
