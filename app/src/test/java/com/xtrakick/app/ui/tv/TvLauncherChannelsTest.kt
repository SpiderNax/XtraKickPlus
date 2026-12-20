package com.xtrakick.app.ui.tv

import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import com.xtrakick.app.model.ui.Stream
import com.xtrakick.app.ui.main.MainActivity
import com.xtrakick.app.util.AppConstants
import com.xtrakick.app.util.KickLink
import com.xtrakick.app.util.KickLinkRouter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TvLauncherChannelsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        TvResumeHistory.clear(context)
    }

    @After
    fun tearDown() {
        TvResumeHistory.clear(context)
    }

    @Test
    fun buildLiveProgramValues_formatsTitlePosterAndIntent() {
        val stream = Stream(
            id = "stream-42",
            source = AppConstants.KICK,
            channelId = "1001",
            channelLogin = "xqc",
            channelName = "xQc",
            gameName = "Just Chatting",
            title = "Late night stream",
            thumbnailUrl = "https://images.kick.com/video_thumbnails/abc/1280x720.webp",
        )

        val values = TvLauncherChannels.buildLiveProgramValues(
            context = context,
            channelId = 7L,
            stream = stream,
            weight = 120,
            stampBucket = 999L,
        )

        assertNotNull(values)
        val cv = requireNotNull(values)
        assertEquals(7L, cv.getAsLong(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID))
        assertEquals(TvContract.PreviewPrograms.TYPE_EVENT, cv.getAsInteger(TvContract.PreviewPrograms.COLUMN_TYPE))
        assertEquals(1, cv.getAsInteger(TvContract.PreviewPrograms.COLUMN_LIVE))
        assertEquals("xQc · Just Chatting", cv.getAsString(TvContract.PreviewPrograms.COLUMN_TITLE))
        assertEquals("Late night stream", cv.getAsString(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION))
        assertEquals(120, cv.getAsInteger(TvContract.PreviewPrograms.COLUMN_WEIGHT))
        assertEquals("live_xqc_stream-42", cv.getAsString(TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID))

        val poster = cv.getAsString(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI)
        assertTrue(poster.contains("t=999"))
        assertTrue(poster.contains("s=stream-42"))

        val intentUri = cv.getAsString(TvContract.PreviewPrograms.COLUMN_INTENT_URI)
        val parsed = Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME)
        assertEquals(MainActivity.INTENT_LIVE_NOTIFICATION, parsed.action)
        assertEquals("xqc", parsed.getStringExtra(MainActivity.KEY_CHANNEL_LOGIN))
        assertEquals("1001", parsed.getStringExtra(MainActivity.KEY_CHANNEL_ID))
        assertEquals("xQc", parsed.getStringExtra(MainActivity.KEY_CHANNEL_NAME))
        assertEquals(AppConstants.KICK, parsed.getStringExtra(MainActivity.KEY_STREAM_SOURCE))
    }

    @Test
    fun buildWatchNextValues_roundTripsVodLinkAndPosition() {
        val item = TvResumeHistory.ResumeItem(
            id = "98765",
            uuid = "vod-uuid-123",
            channelLogin = "streamer1",
            channelName = "Streamer One",
            title = "Ranked Grind",
            thumbnail = "https://images.kick.com/video_thumbnails/vod/thumb.webp",
            positionMs = 125_000L,
            durationSeconds = 3600L,
            updatedAt = 1_700_000_000_000L,
        )

        val cv = TvLauncherChannels.buildWatchNextValues(
            context = context,
            item = item,
            engagementTimeMs = 1_700_000_000_000L,
        )

        assertEquals(
            TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE,
            cv.getAsInteger(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE),
        )
        assertEquals("Ranked Grind", cv.getAsString(TvContract.WatchNextPrograms.COLUMN_TITLE))
        assertEquals("Streamer One", cv.getAsString(TvContract.WatchNextPrograms.COLUMN_SHORT_DESCRIPTION))
        assertEquals(125_000, cv.getAsInteger(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS))
        assertEquals(3_600_000, cv.getAsInteger(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS))
        assertEquals("vod_98765", cv.getAsString(TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID))

        val intentUri = cv.getAsString(TvContract.WatchNextPrograms.COLUMN_INTENT_URI)
        val parsed = Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME)
        assertEquals(Intent.ACTION_VIEW, parsed.action)
        assertEquals(context.packageName, parsed.`package`)
        val kickLink = KickLinkRouter.parse(parsed.dataString)
        assertTrue(kickLink is KickLink.Video)
        val videoLink = kickLink as KickLink.Video
        assertEquals("vod-uuid-123", videoLink.videoId)
        assertEquals("streamer1", videoLink.channelLogin)
        assertEquals(125_000L, videoLink.offsetMs)
    }

    @Test
    fun resumeHistory_recordsDedupesAndRemovesFinishedVods() {
        // Below 15s threshold is ignored
        TvResumeHistory.record(
            context = context,
            id = "v1",
            channelLogin = "alice",
            title = "Vod 1",
            positionMs = 5_000L,
            durationSeconds = 600L,
        )
        assertTrue(TvResumeHistory.list(context).isEmpty())

        // Valid mid-VOD position is recorded
        TvResumeHistory.record(
            context = context,
            id = "v1",
            uuid = "u1",
            channelLogin = "alice",
            title = "Vod 1",
            positionMs = 120_000L,
            durationSeconds = 600L,
            nowMs = 1000L,
        )
        assertEquals(1, TvResumeHistory.list(context).size)
        assertEquals(120_000L, TvResumeHistory.list(context).first().positionMs)

        // Finishing the VOD (>= 95% or within 30s of end) removes it from Watch Next
        TvResumeHistory.record(
            context = context,
            id = "v1",
            uuid = "u1",
            channelLogin = "alice",
            title = "Vod 1",
            positionMs = 580_000L,
            durationSeconds = 600L,
            nowMs = 2000L,
        )
        assertTrue(TvResumeHistory.list(context).isEmpty())
    }

    @Test
    fun parseDurationToSeconds_handlesCommonFormats() {
        assertEquals(5025L, TvResumeHistory.parseDurationToSeconds("1h23m45s"))
        assertEquals(5025L, TvResumeHistory.parseDurationToSeconds("01:23:45"))
        assertEquals(1425L, TvResumeHistory.parseDurationToSeconds("23:45"))
        assertEquals(3600L, TvResumeHistory.parseDurationToSeconds("3600"))
        assertEquals(0L, TvResumeHistory.parseDurationToSeconds(""))
        assertEquals(0L, TvResumeHistory.parseDurationToSeconds(null))
    }

    @Test
    fun buildLiveProgramValues_returnsNullWhenLoginMissing() {
        val stream = Stream(id = "1", channelLogin = "  ")
        assertNull(
            TvLauncherChannels.buildLiveProgramValues(
                context = context,
                channelId = 1L,
                stream = stream,
                weight = 10,
                stampBucket = 1L,
            ),
        )
    }

    @Test
    fun posterProvider_sanitizesKeysAndValidatesFileNames() {
        assertEquals("live_xqc_123.jpg", TvPosterContentProvider.fileNameForKey("live_xqc_123"))
        assertEquals("live_foo_bar.jpg", TvPosterContentProvider.fileNameForKey("live/foo..bar"))
        assertTrue(TvPosterContentProvider.SAFE_FILE_NAME.matches("live_xqc_123.jpg"))
        assertTrue(!TvPosterContentProvider.SAFE_FILE_NAME.matches("../secret.jpg"))
        assertTrue(!TvPosterContentProvider.SAFE_FILE_NAME.matches("foo/bar.jpg"))
    }
}
