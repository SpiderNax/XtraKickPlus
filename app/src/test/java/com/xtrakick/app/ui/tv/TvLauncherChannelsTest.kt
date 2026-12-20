package com.xtrakick.app.ui.tv

import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import com.xtrakick.app.model.ui.Stream
import com.xtrakick.app.ui.main.MainActivity
import com.xtrakick.app.util.AppConstants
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
