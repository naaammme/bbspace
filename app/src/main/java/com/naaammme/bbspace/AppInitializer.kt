package com.naaammme.bbspace

import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.settings.PlaybackPrefs
import com.naaammme.bbspace.core.settings.SystemPrefs
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.auth.CacheManager
import com.naaammme.bbspace.core.playback.StreamPlaybackSession
import com.naaammme.bbspace.infra.coldstart.ColdStartClient
import com.naaammme.bbspace.infra.grpc.GaiaReporter
import com.naaammme.bbspace.infra.crypto.BuvidFetcher
import com.naaammme.bbspace.infra.crypto.GuestIdGenerator
import com.naaammme.bbspace.infra.crypto.TicketGenerator
import com.naaammme.bbspace.infra.network.dns.BiliDns
import com.naaammme.bbspace.infra.player.PlayerEngine
import com.naaammme.bbspace.playback.PlaybackService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppInitializer @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val coldStartClient: ColdStartClient,
    private val ticketGenerator: TicketGenerator,
    private val buvidFetcher: BuvidFetcher,
    private val guestIdGenerator: GuestIdGenerator,
    private val biliDns: BiliDns,
    private val okHttpClient: OkHttpClient,
    private val gaiaReporter: GaiaReporter,
    private val systemPrefs: SystemPrefs,
    private val playbackPrefs: PlaybackPrefs,
    private val authRepository: AuthRepository,
    private val cacheManager: CacheManager,
    private val playbackSession: StreamPlaybackSession,
    private val playerEngine: PlayerEngine
) {
    companion object {
        private const val TAG = "AppInitializer"
    }

    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var initialized = false

    fun initialize() {
        observePlaybackService()

        initScope.launch {
            val useSystemDns = systemPrefs.useSystemDns.get()
            biliDns.start(useSystemDns) {
                if (!initialized) return@start
                initScope.launch {
                    cacheManager.clearColdStartCache()
                    coldStartClient.getColdStartData()
                }
            }
            warmupImageConnections()
            launch {
                runCatching {
                    playbackSession.prepare()
                }.onSuccess {
                    Logger.d(TAG) { "Player warmup done" }
                }.onFailure { error ->
                    Logger.w(TAG) { "Player warmup failed: ${error.message}" }
                }
            }
            launch {
                try {
                    Logger.d(TAG) { "开始初始化应用..." }

                    playbackPrefs.needTrial.set(false)

                    val ticket = ticketGenerator.getOrRefresh()
                    Logger.d(TAG) { "Ticket 初始化完成: ${if (ticket.isEmpty()) "空" else "已缓存"}" }

                    val remoteBuvid = buvidFetcher.fetchAndUpdate()
                    Logger.d(TAG) { "远程 buvid: ${remoteBuvid ?: "获取失败，使用本地 buvid"}" }

                    initScope.launch {
                        val removedAccounts = authRepository.refreshSavedAccounts()
                        if (removedAccounts > 0) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, "已移除 $removedAccounts 个登录失效的账号", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    val coldStartData = coldStartClient.getColdStartData()
                    Logger.d(TAG) { "冷启动数据获取完成: IP=${coldStartData.ipInfo?.addr}" }

                    val guestId = guestIdGenerator.getOrGenerateGuestId(ticket)
                    Logger.d(TAG) { "GuestId 初始化完成: $guestId" }

                    if (cacheManager.sessionId.isEmpty()) {
                        val sessionId = cacheManager.generateSessionId()
                        cacheManager.saveSession(guestId, sessionId, "")
                        Logger.d(TAG) { "SessionId 初始化完成: $sessionId" }
                    }

                    if (!systemPrefs.blockGaia.get()) {
                        gaiaReporter.reportIfNeeded()
                    } else {
                        Logger.d(TAG) { "Gaia 上报已被用户禁用，跳过" }
                    }
                    initialized = true
                    Logger.d(TAG) { "应用初始化完成" }
                } catch (e: Exception) {
                    Logger.e(TAG, e) { "应用初始化失败" }
                }
            }
        }
    }

    // 预建 TCP+TLS 连接到图片 CDN，避免首批图片等待握手
    private fun warmupImageConnections() {
        val hosts = listOf("i0.hdslb.com", "i1.hdslb.com", "i2.hdslb.com")
        initScope.launch {
            hosts.map { host ->
                async {
                    val req = Request.Builder()
                        .url("https://$host")
                        .head()
                        .build()
                    runCatching { okHttpClient.newCall(req).execute().close() }
                    Logger.d(TAG) { "连接预热完成: $host" }
                }
            }.forEach { it.await() }
        }
    }

    private fun observePlaybackService() {
        initScope.launch(Dispatchers.Main.immediate) {
            val intent = Intent(context, PlaybackService::class.java)
            val sessionState = playbackSession.sessionState
            val currentSource = playerEngine.currentSource
            var serviceStarted = false
            combine(
                sessionState,
                currentSource,
                playbackPrefs.backgroundPlayback.flow
            ) { _, _, backgroundPlayback ->
                // 会话和播放源分别发出更新，启停判断直接读取主线程上的最新值
                val session = sessionState.value
                backgroundPlayback && session.target != null &&
                    (if (session.isPreparing) serviceStarted else currentSource.value != null)
            }.collect { shouldRun ->
                if (shouldRun != serviceStarted) {
                    if (shouldRun) context.startService(intent) else context.stopService(intent)
                    serviceStarted = shouldRun
                }
            }
        }
    }
}
