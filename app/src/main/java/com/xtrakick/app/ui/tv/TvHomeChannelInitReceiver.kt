package com.xtrakick.app.ui.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract

/**
 * Receives Android TV's [TvContract.ACTION_INITIALIZE_PROGRAMS] broadcast on app install/boot
 * and [TvContract.ACTION_WATCH_NEXT_PROGRAM_BROWSABLE_DISABLED] when the user removes a VOD
 * card from the launcher's Watch Next row.
 */
class TvHomeChannelInitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            TvContract.ACTION_INITIALIZE_PROGRAMS -> {
                if (!TvLauncherChannels.isEnabled(context)) return
                TvLauncherSyncWorker.schedule(context)
                TvLauncherSyncWorker.requestImmediateSync(context)
            }
            TvContract.ACTION_WATCH_NEXT_PROGRAM_BROWSABLE_DISABLED -> {
                val programId = intent.getLongExtra(TvContract.EXTRA_WATCH_NEXT_PROGRAM_ID, -1L)
                if (programId > 0L) {
                    TvLauncherChannels.handleWatchNextDismissed(context, programId)
                }
            }
        }
    }
}
