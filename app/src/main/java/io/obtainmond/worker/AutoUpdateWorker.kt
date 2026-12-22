package io.obtainmond.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.obtainmond.data.repo.AppRepository
import io.obtainmond.privilege.PrivilegeManager
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class AutoUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val channelId = "obtainmond_bg_sync"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm != null && nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        channelId,
                        "Background Update Check",
                        NotificationManager.IMPORTANCE_MIN
                    )
                )
            }
        }
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Obtainmond")
            .setContentText("Checking tracked apps for silent updates…")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                9042,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(9042, notification)
        }
    }

    override suspend fun doWork(): Result {
        PrivilegeManager.init(applicationContext)
        AppRepository.init(applicationContext)

        val settings = AppRepository.settings.value
        if (settings.autoWhitelistBatteryDoze) {
            PrivilegeManager.enforceZeroBatteryRestriction(applicationContext, settings)
        }

        if (!settings.zeroTouchBackgroundUpdate) {
            return Result.success()
        }

        if (settings.wifiOnlyBackgroundUpdates && !isUnmeteredNetworkAvailable(applicationContext)) {
            return Result.retry()
        }

        return try {
            setForeground(getForegroundInfo())
            AppRepository.refreshAllAndAutoUpdate(
                autoInstallUpdates = true,
                isBackgroundWorker = true
            )
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        internal fun isUnmeteredNetworkAvailable(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }

        private const val PERIODIC_WORK_NAME = "obtainmond_zero_touch_periodic_updater"
        private const val IMMEDIATE_WORK_NAME = "obtainmond_zero_touch_immediate_updater"

        fun schedulePeriodic(context: Context, intervalMinutes: Int = 30, wifiOnly: Boolean = false, chargingOnly: Boolean = false) {
            val coercedMinutes = intervalMinutes.coerceAtLeast(15).toLong()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresCharging(chargingOnly)
                .build()

            val request = PeriodicWorkRequestBuilder<AutoUpdateWorker>(
                coercedMinutes,
                TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun cancelAutomaticWork(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
            WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE_WORK_NAME)
        }

        fun triggerImmediateBackgroundCheck(context: Context) {
            val settings = AppRepository.settings.value
            if (!settings.zeroTouchBackgroundUpdate) return
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (settings.wifiOnlyBackgroundUpdates) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresCharging(settings.labChargingOnlyUpdates)
                .build()

            val request = OneTimeWorkRequestBuilder<AutoUpdateWorker>()
                .setConstraints(constraints)
                .apply {
                    if (!settings.labChargingOnlyUpdates) {
                        setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    }
                }
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
