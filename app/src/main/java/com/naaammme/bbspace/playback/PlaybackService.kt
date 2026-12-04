package com.naaammme.bbspace.playback

import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.ui.PlayerNotificationManager
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.toBitmap
import com.naaammme.bbspace.MainActivity
import com.naaammme.bbspace.R
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.common.media.coverThumbnailUrl
import com.naaammme.bbspace.core.settings.PlaybackPrefs
import com.naaammme.bbspace.infra.player.EngineSource
import com.naaammme.bbspace.infra.player.PlaybackOwnership
import com.naaammme.bbspace.infra.player.PlayerEngine
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@AndroidEntryPoint
@OptIn(UnstableApi::class)
class PlaybackService : Service() {
    @Inject
    lateinit var playerEngine: PlayerEngine

    @Inject
    lateinit var playbackOwnership: PlaybackOwnership

    @Inject
    lateinit var playbackPrefs: PlaybackPrefs

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val contentIntent by lazy(LazyThreadSafetyMode.NONE) {
        PendingIntent.getActivity(
            this,
            CONTENT_REQ_OPEN,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
    private var mediaSession: MediaSession? = null
    private lateinit var notificationManager: PlayerNotificationManager
    private var isForeground = false

    override fun onCreate() {
        super.onCreate()
        notificationManager = buildNotificationManager()
        scope.launch {
            playerEngine.player.collect(::bindPlayer)
        }
        scope.launch {
            playerEngine.currentSource
                .map { it is EngineSource.LiveFlv }
                .distinctUntilChanged()
                .collect { isLive ->
                    notificationManager.setUseFastForwardAction(!isLive)
                    notificationManager.setUseRewindAction(!isLive)
                    notificationManager.setUseChronometer(!isLive)
                }
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        if (isForeground) return START_NOT_STICKY

        // 媒体通知管理器异步发布正式通知，启动时先用同一个通知 ID 升前台
        val notification = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(notificationTitle(playerEngine.player.value))
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                mediaSession?.let { setStyle(MediaStyleNotificationHelper.MediaStyle(it)) }
            }
            .build()
        // 始终保持前台服务状态防止在失去音频焦点时退居后台而被系统直接杀死
        // Android 11+ 的媒体控制中心依然允许用户手取消划掉暂停状态的媒体卡片，不会影响体验
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        )
        isForeground = true
        notificationManager.invalidate()

        // 启动期间等服务完成升前台，再处理停服请求
        scope.launch {
            combine(
                playbackPrefs.backgroundPlayback.flow,
                playbackOwnership.hasOwner,
                playerEngine.currentSource,
                playerEngine.playbackState.map { it.errorMessage != null }.distinctUntilChanged()
            ) { enabled, hasOwner, source, hasError ->
                enabled && (source != null || (hasOwner && !hasError))
            }
                .first { !it }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        playbackOwnership.releaseCurrent()
        if (isForeground) stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        notificationManager.setPlayer(null)
        mediaSession?.release()
        mediaSession = null
        if (isForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        super.onDestroy()
        _startRequested.value = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun bindPlayer(player: Player?) {
        if (player == null) {
            notificationManager.setPlayer(null)
            mediaSession?.release()
            mediaSession = null
            return
        }
        val session = mediaSession?.also { it.setPlayer(player) }
            ?: MediaSession.Builder(this, player)
                .setSessionActivity(contentIntent)
                .build()
                .also { mediaSession = it }
        notificationManager.setMediaSessionToken(session.platformToken)
        notificationManager.setPlayer(player)
    }

    private fun buildNotificationManager(): PlayerNotificationManager {
        return PlayerNotificationManager.Builder(
            this,
            NOTIFICATION_ID,
            NOTIFICATION_CHANNEL_ID
        )
            .setChannelNameResourceId(R.string.playback_notification_channel_name)
            .setChannelDescriptionResourceId(R.string.playback_notification_channel_desc)
            .setMediaDescriptionAdapter(NotificationTextAdapter())
            .setNotificationListener(NotificationListener())
            .setSmallIconResourceId(R.drawable.ic_launcher_monochrome)
            .build()
            .apply {
                setUseNextAction(false)
                setUsePreviousAction(false)
                setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                setPriority(NotificationCompat.PRIORITY_LOW)
            }
    }

    private inner class NotificationTextAdapter : PlayerNotificationManager.MediaDescriptionAdapter {
        override fun getCurrentContentTitle(player: Player) = notificationTitle(player)

        override fun createCurrentContentIntent(player: Player) = contentIntent

        override fun getCurrentContentText(player: Player): CharSequence? {
            return player.currentMediaItem
                ?.mediaMetadata
                ?.artist
                ?.toString()
                ?.takeIf(String::isNotBlank)
        }

        override fun getCurrentSubText(player: Player) = when {
            !player.isPlaying -> "后台待播"
            playerEngine.currentSource.value is EngineSource.LiveFlv -> "后台直播中"
            else -> "后台播放中"
        }

        override fun getCurrentLargeIcon(
            player: Player,
            callback: PlayerNotificationManager.BitmapCallback
        ): Bitmap? {
            val coverUrl = coverThumbnailUrl(
                player.currentMediaItem?.mediaMetadata?.artworkUri?.toString()
            ) ?: return null
            SingletonImageLoader.get(this@PlaybackService).enqueue(
                ImageRequest.Builder(this@PlaybackService)
                    .data(coverUrl)
                    .listener(
                        onSuccess = { _, result ->
                            callback.onBitmap(result.image.toBitmap())
                        },
                    )
                    .build()
            )
            return null
        }
    }

    private inner class NotificationListener : PlayerNotificationManager.NotificationListener {
        override fun onNotificationCancelled(
            notificationId: Int,
            dismissedByUser: Boolean
        ) {
            // 系统会保留仍绑定到前台服务的通知，服务销毁时再移除
            if (dismissedByUser) {
                playbackOwnership.releaseCurrent()
            }
        }
    }

    private fun notificationTitle(player: Player?): String =
        player?.currentMediaItem?.mediaMetadata?.title?.toString()
            ?.takeIf(String::isNotBlank) ?: "视频播放"

    companion object {
        private const val TAG = "PlaybackService"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_CHANNEL_ID = "video_playback"
        private const val CONTENT_REQ_OPEN = 1001
        private val _startRequested = MutableStateFlow(false)
        internal val startRequested = _startRequested.asStateFlow()

        @MainThread
        internal fun start(context: Context) {
            if (_startRequested.value) return
            try {
                val intent = Intent(context, PlaybackService::class.java)
                ContextCompat.startForegroundService(context, intent)
                _startRequested.value = true
            } catch (error: IllegalStateException) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    error !is ForegroundServiceStartNotAllowedException
                ) throw error
                Logger.w(TAG) { "系统限制后台启动播放服务，等待应用回到前台" }
            }
        }
    }
}
