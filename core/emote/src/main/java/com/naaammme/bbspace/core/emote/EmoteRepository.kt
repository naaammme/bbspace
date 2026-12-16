package com.naaammme.bbspace.core.emote

import android.content.Context
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.auth.AuthStore
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.common.media.httpsImageUrl
import com.naaammme.bbspace.core.model.EMOTE_TYPE_TEXT
import com.naaammme.bbspace.core.model.EmoteItem
import com.naaammme.bbspace.core.model.EmotePackage
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import com.naaammme.bbspace.infra.network.BiliRestProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Singleton
class EmoteRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val restClient: BiliRestClient,
    private val restParams: BiliRestParamBuilder,
    private val authStore: AuthStore,
    private val authRepository: AuthRepository
) {
    fun imPanelFlow(): Flow<List<EmotePackage>> = panelFlow(BUSINESS_IM)

    fun replyPanelFlow(upMid: Long = 0L, aid: Long = 0L): Flow<List<EmotePackage>> =
        panelFlow(business = BUSINESS_REPLY, upMid = upMid, aid = aid)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun panelFlow(business: String, upMid: Long = 0L, aid: Long = 0L): Flow<List<EmotePackage>> =
        authRepository.currentMidFlow.transformLatest { mid ->
            val file = cacheFile(business = business, mid = mid)
            emit(readCache(file))
            val accessToken = authStore.accessToken
            val raw = try {
                loadPanel(business, upMid, aid, accessToken)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.e(TAG, error) { "Failed to load $business emotes" }
                return@transformLatest
            } ?: return@transformLatest

            val packages = mutableListOf<EmotePackage>()
            val cache = JSONArray()
            var upperIndex = -1
            for (index in 0 until raw.length()) {
                val obj = raw.optJSONObject(index) ?: continue
                val pkg = parsePackage(obj) ?: continue
                if (pkg.emotes.isNotEmpty()) {
                    packages.add(pkg)
                    if (pkg.type !in UPPER_PACKAGE_TYPES) cache.put(obj)
                } else if (pkg.type in UPPER_PACKAGE_TYPES && upperIndex == -1) {
                    upperIndex = packages.size
                }
            }
            if (packages.isNotEmpty()) emit(packages)
            if (cache.length() > 0) writeCache(file, cache.toString())

            if (upperIndex == -1 || upMid <= 0L || accessToken.isBlank()) return@transformLatest
            val upper = try {
                loadUpperPackages(business, upMid, aid, accessToken)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.e(TAG, error) { "Failed to load upper emotes upMid=$upMid" }
                return@transformLatest
            }
            if (upper.isNotEmpty()) emit(packages.toMutableList().apply { addAll(upperIndex, upper) })
        }.flowOn(Dispatchers.Default)

    private suspend fun loadPanel(
        business: String,
        upMid: Long,
        aid: Long,
        accessToken: String
    ): JSONArray? {
        val guest = accessToken.isBlank()
        val baseParams = restParams.app(BiliRestProfile.APP, System.currentTimeMillis() / 1000L, accessToken) +
            ("business" to business)
        val response = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_API}${if (guest) GUEST_EMOTE_PACKAGE_ENDPOINT else USER_EMOTE_PANEL_ENDPOINT}",
            params = if (guest) {
                baseParams + ("ids" to GUEST_PACKAGE_IDS)
            } else {
                baseParams + mapOf("up_mid" to upMid.toString(), "aid" to aid.toString())
            }
        )
        return response.optJSONObject("data")?.optJSONArray("packages")
    }

    private suspend fun loadUpperPackages(
        business: String,
        upMid: Long,
        aid: Long,
        accessToken: String
    ): List<EmotePackage> {
        val params = restParams.app(BiliRestProfile.APP, System.currentTimeMillis() / 1000L, accessToken) +
            mapOf("business" to business, "up_mid" to upMid.toString(), "aid" to aid.toString())
        val response = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_API}$CREATION_PACKAGE_LIST_ENDPOINT",
            params = params
        )
        val list = response.optJSONObject("data")?.optJSONArray("list") ?: return emptyList()
        return parsePackages(list)
    }

    private fun parsePackages(array: JSONArray): List<EmotePackage> = buildList {
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val pkg = parsePackage(obj) ?: continue
            if (pkg.emotes.isNotEmpty()) add(pkg)
        }
    }

    private fun parsePackage(obj: JSONObject): EmotePackage? {
        val flags = obj.optJSONObject("flags")
        if (flags?.optBoolean("recommend") == true || flags?.optBoolean("no_access") == true) return null
        val type = obj.optInt("type")
        if (type == TYPE_COLLECT || type == TYPE_RECENT_USE) return null
        val size = obj.emoteSize() ?: 1
        return EmotePackage(
            id = obj.optLong("id"),
            name = obj.optString("text").ifBlank { obj.optString("title") },
            iconUrl = obj.optString("url").httpsImageUrl(),
            type = type,
            size = size,
            emotes = parseEmotes(obj.optJSONArray("emote"), defaultSize = size)
        )
    }

    private fun JSONObject.emoteSize(): Int? =
        optJSONObject("meta")?.optInt("size")?.takeIf { it in 1..2 }

    private fun parseEmotes(array: JSONArray?, defaultSize: Int): List<EmoteItem> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val flags = obj.optJSONObject("flags")
                val noAccess = flags?.optBoolean("no_access") == true
                val locked = flags != null && !flags.optBoolean("unlocked", true) && obj.optJSONObject("act") != null
                if (noAccess || locked) continue
                val text = obj.optString("text").takeIf(String::isNotBlank) ?: continue
                val isText = obj.optInt("type") == EMOTE_TYPE_TEXT
                val staticUrl = obj.optString("url").httpsImageUrl()
                val richUrl = obj.optString("webp_url").ifBlank { obj.optString("gif_url") }.ifBlank { staticUrl }.httpsImageUrl()
                val displayUrl = staticUrl.ifBlank { richUrl }
                if (!isText && displayUrl.isBlank()) continue
                add(
                    EmoteItem(
                        text = text,
                        url = displayUrl,
                        richUrl = richUrl,
                        isText = isText,
                        size = obj.emoteSize() ?: defaultSize
                    )
                )
            }
        }
    }

    private fun cacheFile(business: String, mid: Long): File =
        File(context.cacheDir, "emote/panel_${business}_${mid.takeIf { it > 0L } ?: "guest"}.json")

    private suspend fun readCache(file: File): List<EmotePackage> = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext emptyList()
        try {
            parsePackages(JSONArray(file.readText()))
        } catch (error: Exception) {
            Logger.e(TAG, error) { "Failed to read emote panel cache" }
            emptyList()
        }
    }

    private suspend fun writeCache(file: File, rawJson: String) = withContext(Dispatchers.IO) {
        try {
            file.parentFile?.mkdirs()
            file.writeText(rawJson)
        } catch (error: Exception) {
            Logger.e(TAG, error) { "Failed to write emote panel cache" }
        }
    }

    private companion object {
        const val TAG = "EmoteRepository"
        const val BUSINESS_REPLY = "reply"
        const val BUSINESS_IM = "im"
        const val GUEST_EMOTE_PACKAGE_ENDPOINT = "/x/emote/package"
        const val USER_EMOTE_PANEL_ENDPOINT = "/x/emote/user/panel"
        const val CREATION_PACKAGE_LIST_ENDPOINT = "/x/emote/creation/package/list"
        const val GUEST_PACKAGE_IDS = "1,2,5,6"
        const val TYPE_RECENT_USE = 7
        const val TYPE_UPPER = 9
        const val TYPE_UPPER_2 = 10
        const val TYPE_CHARGE = 11
        const val TYPE_COLLECT = 13
        val UPPER_PACKAGE_TYPES = setOf(TYPE_UPPER, TYPE_UPPER_2, TYPE_CHARGE)
    }
}
