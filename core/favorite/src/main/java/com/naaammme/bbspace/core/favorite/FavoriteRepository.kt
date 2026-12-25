package com.naaammme.bbspace.core.favorite

import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.media.httpsImageUrlOrNull
import com.naaammme.bbspace.core.auth.AuthStore
import com.naaammme.bbspace.core.model.FavoriteContentCursor
import com.naaammme.bbspace.core.model.FavoriteContentItem
import com.naaammme.bbspace.core.model.FavoriteContentPage
import com.naaammme.bbspace.core.model.FavoriteContentTarget
import com.naaammme.bbspace.core.model.FavoriteFolder
import com.naaammme.bbspace.core.model.FavoriteFolderContentPage
import com.naaammme.bbspace.core.model.FavoriteFolderSelection
import com.naaammme.bbspace.core.model.FavoritePage
import com.naaammme.bbspace.core.model.VideoTarget
import com.naaammme.bbspace.core.model.VideoTargetTool
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import com.naaammme.bbspace.infra.network.BiliRestProfile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class FavoriteResourceType(val id: Int) {
    UGC(2),
    PGC(42),
    OPUS(302)
}

data class FavoriteRequestContext(
    val from: String,
    val fromSpmid: String,
    val spmid: String,
    val actionId: String
)

@Singleton
class FavoriteRepository @Inject constructor(
    private val restClient: BiliRestClient,
    private val restParamBuilder: BiliRestParamBuilder,
    private val authStore: AuthStore
) {

    suspend fun fetchResourceFolders(
        resourceId: Long,
        type: FavoriteResourceType,
        context: FavoriteRequestContext
    ): List<FavoriteFolderSelection> {
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_API}$FAVORITE_FOLDER_LIST_ENDPOINT",
            params = favoriteParams(context) + mapOf(
                "up_mid" to authStore.mid.toString(),
                "rid" to resourceId.toString(),
                "type" to type.id.toString(),
                "show_season" to "false"
            ),
            profile = BiliRestProfile.APP
        )
        return withContext(Dispatchers.Default) {
            buildList {
                val list = json.getJSONObject("data").optJSONArray("list") ?: return@buildList
                for (i in 0 until list.length()) {
                    val folder = list.getJSONObject(i)
                    add(
                        FavoriteFolderSelection(
                            id = folder.getLong("id"),
                            title = folder.getString("title"),
                            isSelected = folder.getInt("fav_state") == 1
                        )
                    )
                }
            }
        }
    }

    suspend fun saveResourceFolders(
        resourceId: Long,
        type: FavoriteResourceType,
        context: FavoriteRequestContext,
        folders: List<FavoriteFolderSelection>,
        toggledIds: Set<Long>
    ): Boolean {
        val (removed, added) = folders.filter { it.id in toggledIds }.partition { it.isSelected }
        if (added.isNotEmpty() || removed.isNotEmpty()) {
            restClient.postSigned(
                url = "${BiliConstants.BASE_URL_API}$FAVORITE_BATCH_DEAL_ENDPOINT",
                params = favoriteParams(context) + mapOf(
                    "resources" to "$resourceId:${type.id}",
                    "add_media_ids" to added.joinToString(",") { it.id.toString() },
                    "del_media_ids" to removed.joinToString(",") { it.id.toString() },
                    "from" to context.from,
                    "from_spmid" to context.fromSpmid,
                    "spmid" to context.spmid,
                    "action_id" to context.actionId
                ),
                profile = BiliRestProfile.APP
            )
        }
        return folders.any { it.isSelected != (it.id in toggledIds) }
    }

    private fun favoriteParams(context: FavoriteRequestContext): Map<String, String> {
        val base = appParams()
        val extra = JSONObject().apply {
            put("from", context.from)
            put("spmid", context.spmid)
            put("from_spmid", context.fromSpmid)
        }
        return base + ("extra" to extra.toString())
    }

    private fun appParams(): Map<String, String> {
        val accessToken = authStore.accessToken
        check(accessToken.isNotBlank()) { "请先登录" }
        val ts = System.currentTimeMillis() / 1000
        return restParamBuilder.app(BiliRestProfile.APP, ts, accessToken)
    }

    suspend fun fetchMyFavorites(): FavoritePage {
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_API}$MY_FAV_ENDPOINT",
            params = appParams(),
            profile = BiliRestProfile.APP
        )
        return withContext(Dispatchers.Default) {
            val data = json.getJSONObject("data")
            FavoritePage(
                folders = buildList {
                    val list = data.optJSONArray("list") ?: return@buildList
                    for (i in 0 until list.length()) {
                        mapFolder(list.optJSONObject(i))?.let(::add)
                    }
                }
            )
        }
    }

    suspend fun fetchFavoriteContents(cursor: FavoriteContentCursor): FavoriteContentPage {
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_API}$FAV_CONTENT_ENDPOINT",
            params = appParams() + mapOf(
                "start_oid" to cursor.startOid.toString(),
                "start_otype" to cursor.startOtype.toString(),
                "tab_id" to ALL_FAVORITE_TAB_ID.toString(),
                "start_score" to cursor.startScore.toString(),
                "page_type" to PAGE_TYPE.toString()
            ),
            profile = BiliRestProfile.APP
        )
        return withContext(Dispatchers.Default) {
            val data = json.getJSONObject("data")
            FavoriteContentPage(
                items = mapContentItems(
                    data = data,
                    pageKey = cursor.startScore.toString()
                ),
                cursor = FavoriteContentCursor(
                    startOid = data.optLong("next_oid"),
                    startOtype = data.optInt("next_otype"),
                    startScore = data.optLong("next_score")
                ),
                hasMore = data.optBoolean("has_more")
            )
        }
    }

    suspend fun fetchFavoriteFolderContents(
        fid: Long,
        page: Int
    ): FavoriteFolderContentPage {
        check(fid > 0L) { "收藏夹不存在" }
        check(page > 0) { "分页参数无效" }
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_API}$FAV_FOLDER_RESOURCES_ENDPOINT",
            params = appParams() + mapOf(
                "media_id" to fid.toString(),
                "pn" to page.toString()
            ),
            profile = BiliRestProfile.APP
        )
        return withContext(Dispatchers.Default) {
            val data = json.getJSONObject("data")
            FavoriteFolderContentPage(
                items = mapContentItems(
                    data = data,
                    pageKey = "$fid:$page"
                ),
                hasMore = data.optBoolean("has_more"),
                totalCount = data.optInt("total"),
                hasInvalid = data.optBoolean("has_invalid")
            )
        }
    }

    suspend fun createFavoriteFolder(
        title: String,
        intro: String = "",
        isPrivate: Boolean = true
    ) {
        val trimmedTitle = title.trim()
        check(trimmedTitle.isNotEmpty()) { "请输入收藏夹名称" }
        restClient.postSigned(
            url = "${BiliConstants.BASE_URL_API}$FAV_FOLDER_ADD_ENDPOINT",
            params = appParams() + mapOf(
                "title" to trimmedTitle,
                "intro" to intro.trim(),
                "cover" to "",
                "privacy" to if (isPrivate) "1" else "0"
            ),
            profile = BiliRestProfile.APP
        )
    }

    suspend fun deleteFavoriteFolder(mediaId: Long) {
        check(mediaId > 0L) { "收藏夹不存在" }
        restClient.postSigned(
            url = "${BiliConstants.BASE_URL_API}$FAV_FOLDER_DELETE_ENDPOINT",
            params = appParams() + mapOf(
                "media_ids" to mediaId.toString()
            ),
            profile = BiliRestProfile.APP
        )
    }

    suspend fun deleteFavoriteItem(
        oid: Long,
        otype: Int,
        mediaId: Long? = null
    ) {
        val params = buildMap {
            putAll(appParams())
            put("resources", "$oid:$otype")
            mediaId?.takeIf { it > 0L }?.let { put("media_id", it.toString()) }
        }
        restClient.postSigned(
            url = "${BiliConstants.BASE_URL_API}$FAV_DELETE_ENDPOINT",
            params = params,
            profile = BiliRestProfile.APP
        )
    }

    private fun mapFolder(item: JSONObject?): FavoriteFolder? {
        item ?: return null
        val fid = item.optLong("fid")
        val title = item.optString("title").blankToNull() ?: return null
        return FavoriteFolder(
            fid = fid,
            title = title,
            cover = item.optString("cover").blankToNull().httpsImageUrlOrNull(),
            attrDesc = item.optString("attr_desc").cleanAttrDesc(),
            mediaCount = item.optInt("media_count"),
            createdAtSec = item.optLong("ctime"),
            isTop = item.optBoolean("is_top"),
            isDefault = !item.isNull("attr") && ((item.optInt("attr") shr 1) and 1) == 0
        )
    }

    private fun mapContentItems(
        data: JSONObject,
        pageKey: String
    ): List<FavoriteContentItem> {
        return buildList {
            val list = data.optJSONArray("list") ?: return@buildList
            for (i in 0 until list.length()) {
                mapContentItem(list.optJSONObject(i), pageKey, i)?.let(::add)
            }
        }
    }

    private fun mapContentItem(
        item: JSONObject?,
        pageKey: String,
        index: Int
    ): FavoriteContentItem? {
        item ?: return null
        val oid = item.optLong("oid")
        val otype = item.optInt("otype")
        val title = item.optString("title").blankToNull()
            ?: item.optString("intro").blankToNull()
            ?: return null
        val upper = item.optJSONObject("upper")
        val cntInfo = item.optJSONObject("cnt_info")
        return FavoriteContentItem(
            key = "$otype:$oid:$pageKey:$index",
            oid = oid,
            otype = otype,
            title = title,
            cover = item.optString("cover").blankToNull().httpsImageUrlOrNull(),
            ownerName = upper?.optString("name").blankToNull(),
            viewText = cntInfo?.optString("view_text_1").blankToNull(),
            danmakuText = item.optString("right_text").blankToNull(),
            playbackDesc = item.optString("playback_desc").blankToNull(),
            typeDesc = item.optString("otype_desc").blankToNull(),
            isInvalid = item.optBoolean("is_invalid"),
            target = buildTarget(item, oid, otype)
        )
    }

    private fun buildTarget(
        item: JSONObject,
        oid: Long,
        otype: Int
    ): FavoriteContentTarget? {
        if (item.optBoolean("is_invalid")) return null
        return when (otype) {
            FavoriteResourceType.UGC.id -> {
                val aid = oid.takeIf { it > 0L } ?: return null
                val cid = item.optJSONObject("ugc")?.optLong("first_cid")?.takeIf { it > 0L }
                    ?: return null
                FavoriteContentTarget.Video(
                    VideoTarget.Ugc(
                        aid = aid,
                        cid = cid,
                        src = VideoTargetTool.favorite()
                    )
                )
            }

            FavoriteResourceType.PGC.id -> {
                val aid = oid.takeIf { it > 0L } ?: 0L
                val ogv = item.optJSONObject("ogv")
                val seasonId = ogv?.optLong("season_id")?.takeIf { it > 0L }
                if (aid <= 0L && seasonId == null) return null
                FavoriteContentTarget.Video(
                    VideoTarget.Pgc(
                        aid = aid,
                        seasonId = seasonId,
                        subType = ogv?.optInt("type_id")?.takeIf { it > 0 },
                        src = VideoTargetTool.favorite()
                    )
                )
            }

            FavoriteResourceType.OPUS.id -> {
                val opusId = oid.takeIf { it > 0L }?.toString() ?: return null
                FavoriteContentTarget.DynamicDetail(opusId = opusId)
            }

            else -> null
        }
    }

    private fun String?.blankToNull(): String? = this?.takeIf { it.isNotBlank() }

    private fun String?.cleanAttrDesc(): String? {
        return this?.trim()
            ?.trim('·')
            ?.trim()
            .blankToNull()
    }

    private companion object {
        const val MY_FAV_ENDPOINT = "/x/v3/fav/tab/my_fav"
        const val FAV_CONTENT_ENDPOINT = "/x/v3/fav/tab/fav"
        const val FAV_FOLDER_RESOURCES_ENDPOINT = "/x/v3/fav/folder/resources"
        const val FAV_FOLDER_ADD_ENDPOINT = "/x/v3/fav/folder/add"
        const val FAV_FOLDER_DELETE_ENDPOINT = "/x/v3/fav/folder/del"
        const val FAV_DELETE_ENDPOINT = "/x/v3/fav/tab/dels"
        const val FAVORITE_FOLDER_LIST_ENDPOINT = "/x/v3/fav/folder/created/list-all"
        const val FAVORITE_BATCH_DEAL_ENDPOINT = "/x/v3/fav/resource/batch-deal"
        const val ALL_FAVORITE_TAB_ID = 101
        const val PAGE_TYPE = 1
    }
}
