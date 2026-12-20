package com.xtrakick.app.ui.tv

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.xtrakick.app.repository.FollowedLiveStreamsRepository
import com.xtrakick.app.util.isTvDevice
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Periodic WorkManager job (every 15 min when network is connected) that keeps the Android TV / Google TV
 * "Followed Live" launcher channel and "Watch Next" VOD row up-to-date even while XtraKickPlus is closed.
 */
@HiltWorker
class TvLauncherSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    @Inject
    lateinit var followedLiveStreamsRepository: FollowedLiveStreamsRepository

    override suspend fun doWork(): Result {
        if (!applicationContext.isTvDevice()) return Result.success()
        if (!TvLauncherChannels.isEnabled(applicationContext)) {
            TvLauncherChannels.runSafely { TvLauncherChannels.deleteAll(applicationContext) }
            return Result.success()
        }

        val forceRefresh = inputData.getBoolean(KEY_FORCE_REFRESH, false)
        val forceBrowsable = inputData.getBoolean(KEY_FORCE_BROWSABLE, false)

        val loadResult = runCatching {
            withTimeoutOrNull(20_000L) {
                followedLiveStreamsRepository.loadLiveFollowed(forceRefresh = forceRefresh)
            }
        }.getOrNull()

        TvLauncherChannels.runSafely { TvLauncherChannels.writeWatchNext(applicationContext) }

        if (loadResult == null || !loadResult.networkSucceeded) {
            return if (runAttemptCount >= 2) Result.success() else Result.retry()
        }

        TvLauncherChannels.runSafely {
            TvLauncherChannels.writeFollowedChannel(
                context = applicationContext,
                streams = loadResult.items,
                forceRequestBrowsable = forceBrowsable,
            )
        }
        return Result.success()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "tv_launcher_followed_sync"
        private const val ONE_TIME_WORK_NAME = "tv_launcher_followed_sync_now"
        private const val KEY_FORCE_REFRESH = "force_refresh"
        private const val KEY_FORCE_BROWSABLE = "force_browsable"

        fun schedule(context: Context) {
            if (!TvLauncherChannels.isEnabled(context)) return
            val request = PeriodicWorkRequestBuilder<TvLauncherSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        fun requestImmediateSync(
            context: Context,
            forceRefresh: Boolean = false,
            forceRequestBrowsable: Boolean = false,
        ) {
            if (!TvLauncherChannels.isEnabled(context)) return
            val request = OneTimeWorkRequestBuilder<TvLauncherSyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .setInputData(
                    Data.Builder()
                        .putBoolean(KEY_FORCE_REFRESH, forceRefresh)
                        .putBoolean(KEY_FORCE_BROWSABLE, forceRequestBrowsable)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            wm.cancelUniqueWork(ONE_TIME_WORK_NAME)
        }
    }
}
