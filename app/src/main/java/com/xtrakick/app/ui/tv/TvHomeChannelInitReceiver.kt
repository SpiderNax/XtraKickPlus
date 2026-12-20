package com.xtrakick.app.ui.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract

/**
 * Receives Android TV's [TvContract.ACTION_INITIALIZE_PROGRAMS] broadcast on app install/boot
 * to schedule and run the initial Home Screen Channel sync.
 */
class TvHomeChannelInitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != TvContract.ACTION_INITIALIZE_PROGRAMS) return
        if (!TvLauncherChannels.isEnabled(context)) return
        TvLauncherSyncWorker.schedule(context)
        TvLauncherSyncWorker.requestImmediateSync(context)
    }
}
