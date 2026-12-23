package io.github.red060324.kirastream.data.offline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import io.github.red060324.kirastream.KiraStreamApp

sealed interface DownloadServiceStartStatus {
    data object Started : DownloadServiceStartStatus
    data object StartedWithoutNotificationPermission : DownloadServiceStartStatus
    data class ForegroundRestricted(val reason: String) : DownloadServiceStartStatus
}

/**
 * Android 15 (`targetSdk = 35`) compliant `dataSync` foreground [DownloadService].
 * Handles `onTimeout` gracefully by pausing active downloads and persisting `PAUSED` state.
 */
@OptIn(UnstableApi::class)
class KiraAnimeDownloadService : DownloadService(
    FOREGROUND_NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    CHANNEL_ID,
    android.R.string.untitled,
    0,
) {
    override fun onCreate() {
        ensureNotificationChannel(this)
        super.onCreate()
    }

    override fun getDownloadManager(): DownloadManager =
        (application as KiraStreamApp).animeDownloadManager

    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int,
    ): Notification {
        ensureNotificationChannel(this)
        val active = downloads.count { it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED }
        val text = if (active > 0) "正在离线缓存 $active 集番剧" else "番剧离线缓存队列已更新"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("KiraStream 离线下载")
            .setContentText(text)
            .setOngoing(active > 0)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleDataSyncTimeout(application as? KiraStreamApp)
        stopSelf()
    }

    companion object {
        const val CHANNEL_ID = "kira_anime_downloads"
        const val FOREGROUND_NOTIFICATION_ID = 4201

        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        "番剧离线下载",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "番剧离线缓存进度通知"
                    }
                    nm.createNotificationChannel(channel)
                }
            }
        }

        fun hasNotificationPermission(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
            return ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        }

        fun handleDataSyncTimeout(app: KiraStreamApp?) {
            app?.animeOfflineManager?.onForegroundDataSyncTimeout()
        }

        fun startSafely(
            context: Context,
            starter: () -> Unit = {
                sendPauseDownloads(context, KiraAnimeDownloadService::class.java, false)
            },
        ): DownloadServiceStartStatus {
            val hasPerm = hasNotificationPermission(context)
            return try {
                starter()
                if (hasPerm) {
                    DownloadServiceStartStatus.Started
                } else {
                    DownloadServiceStartStatus.StartedWithoutNotificationPermission
                }
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is android.app.ForegroundServiceStartNotAllowedException
                ) {
                    DownloadServiceStartStatus.ForegroundRestricted(
                        "后台启动下载服务受系统限制，请回到应用前台继续下载",
                    )
                } else if (e.javaClass.simpleName == "ForegroundServiceStartNotAllowedException") {
                    DownloadServiceStartStatus.ForegroundRestricted(
                        "后台启动下载服务受系统限制，请回到应用前台继续下载",
                    )
                } else {
                    DownloadServiceStartStatus.ForegroundRestricted(
                        e.message ?: "下载服务启动受限，已保留前台队列",
                    )
                }
            }
        }
    }
}
