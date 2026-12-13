package com.naaammme.bbspace.core.emote

import android.content.Context
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.auth.AuthStore
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.common.media.httpsImageUrl
import com.naaammme.bbspace.core.model.RichTextContent
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import com.naaammme.bbspace.infra.network.BiliRestProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Singleton
class EmoteRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val restClient: BiliRestClient,
    private val restParams: BiliRestParamBuilder,
    private val authStore: AuthStore,
    authRepository: AuthRepository
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    val replyEmotes = authRepository.currentMidFlow.transformLatest { mid ->
        val file = File(context.filesDir, "emote/reply_${mid.takeIf { it > 0L } ?: "guest"}.json")
        emit(readCache(file))
        val emotes = try {
            loadReplyEmotes()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.e(TAG, error) { "Failed to load reply emotes" }
            return@transformLatest
        }
        if (emotes.isEmpty()) return@transformLatest
        writeCache(file, emotes)
        emit(emotes)
    }.stateIn(CoroutineScope(SupervisorJob() + Dispatchers.Default), SharingStarted.Lazily, emptyMap())

    private suspend fun loadReplyEmotes(): Map<String, RichTextContent.Emote> {
        val accessToken = authStore.accessToken
        val guest = accessToken.isBlank()
        val params = restParams.app(
            BiliRestProfile.APP, System.currentTimeMillis() / 1000L, accessToken
        ) + ("business" to "reply")
        val response = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_API}${if (guest) GUEST_EMOTE_PACKAGE_ENDPOINT else USER_EMOTE_PANEL_ENDPOINT}",
            params = if (guest) params + ("ids" to GUEST_PACKAGE_IDS) else params
        )
        val packages = response.optJSONObject("data")?.optJSONArray("packages")
            ?: return emptyMap()
        return buildMap {
            for (index in 0 until packages.length()) {
                val emotes = packages.optJSONObject(index)?.optJSONArray("emote") ?: continue
                for (item in 0 until emotes.length()) {
                    val emote = emotes.optJSONObject(item) ?: continue
                    val token = emote.optString("text")
                    val url = emote.optString("webp_url")
                        .ifBlank { emote.optString("gif_url") }
                        .ifBlank { emote.optString("url") }
                        .httpsImageUrl()
                    if (token.isBlank() || url.isBlank() || emote.optInt("type") == 4) continue
                    val scale = if (emote.optJSONObject("meta")?.optInt("size") == 2) 1.5f else 1f
                    put(token, RichTextContent.Emote(url, scale))
                }
            }
        }
    }

    private suspend fun readCache(file: File): Map<String, RichTextContent.Emote> = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext emptyMap()
        try {
            val root = JSONObject(file.readText())
            buildMap {
                val keys = root.keys()
                while (keys.hasNext()) {
                    val token = keys.next()
                    val entry = root.optJSONObject(token) ?: continue
                    val url = entry.optString("u").takeIf(String::isNotBlank) ?: continue
                    put(token, RichTextContent.Emote(url, entry.optDouble("s", 1.0).toFloat()))
                }
            }
        } catch (error: Exception) {
            Logger.e(TAG, error) { "Failed to read reply emotes cache" }
            emptyMap()
        }
    }

    private suspend fun writeCache(file: File, emotes: Map<String, RichTextContent.Emote>) = withContext(Dispatchers.IO) {
        try {
            file.parentFile?.mkdirs()
            val root = JSONObject()
            emotes.forEach { (token, emote) ->
                root.put(token, JSONObject().put("u", emote.url).put("s", emote.scale.toDouble()))
            }
            file.writeText(root.toString())
        } catch (error: Exception) {
            Logger.e(TAG, error) { "Failed to write reply emotes cache" }
        }
    }

    private companion object {
        const val TAG = "EmoteRepository"
        const val GUEST_EMOTE_PACKAGE_ENDPOINT = "/x/emote/package"
        const val USER_EMOTE_PANEL_ENDPOINT = "/x/emote/user/panel"
        const val GUEST_PACKAGE_IDS = "1,2,5,6"
    }
}
