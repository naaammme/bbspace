package com.naaammme.bbspace.core.search

import android.content.Context
import androidx.room.Room
import com.bapis.bilibili.app.interfaces.v1.SuggestionResult3Reply
import com.bapis.bilibili.app.interfaces.v1.SuggestionResult3Req
import com.bapis.bilibili.pagination.Pagination
import com.bapis.bilibili.polymer.app.search.v1.FilterEntries
import com.bapis.bilibili.polymer.app.search.v1.FeedbackItem
import com.bapis.bilibili.polymer.app.search.v1.FeedbackSection
import com.bapis.bilibili.polymer.app.search.v1.FilterValue
import com.bapis.bilibili.polymer.app.search.v1.Item
import com.bapis.bilibili.polymer.app.search.v1.SearchAllRequest
import com.bapis.bilibili.polymer.app.search.v1.SearchAllResponse
import com.bapis.bilibili.polymer.app.search.v1.SearchByTypeRequest
import com.bapis.bilibili.polymer.app.search.v1.SearchByTypeResponse
import com.bapis.bilibili.polymer.app.search.v1.Sort
import com.naaammme.bbspace.core.common.media.httpsImageUrl
import com.naaammme.bbspace.core.model.LiveRoute
import com.naaammme.bbspace.core.model.SearchArticle
import com.naaammme.bbspace.core.model.SearchAuthor
import com.naaammme.bbspace.core.model.SearchBangumi
import com.naaammme.bbspace.core.model.SearchContent
import com.naaammme.bbspace.core.model.SearchFeedbackItem as SearchFdItem
import com.naaammme.bbspace.core.model.SearchFeedbackSec
import com.naaammme.bbspace.core.model.SearchFilter
import com.naaammme.bbspace.core.model.SearchHistoryOrder
import com.naaammme.bbspace.core.model.SearchItem
import com.naaammme.bbspace.core.model.SearchLive
import com.naaammme.bbspace.core.model.SearchNav
import com.naaammme.bbspace.core.model.SearchOp
import com.naaammme.bbspace.core.model.SearchOrder
import com.naaammme.bbspace.core.model.SearchPage
import com.naaammme.bbspace.core.model.SearchReq
import com.naaammme.bbspace.core.model.SearchSuggest
import com.naaammme.bbspace.core.model.SearchType
import com.naaammme.bbspace.core.model.SearchVideo
import com.naaammme.bbspace.core.model.VideoTarget
import com.naaammme.bbspace.core.model.VideoTargetTool
import com.naaammme.bbspace.infra.grpc.BiliGrpcClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Singleton
class SearchRepository @Inject constructor(
    private val grpcClient: BiliGrpcClient,
    private val searchHistoryDao: SearchHistoryDao
) {
    suspend fun fetchSuggestions(keyword: String): List<SearchSuggest> {
        val query = keyword.trim()
        if (query.isEmpty()) return emptyList()

        val reqBody = SuggestionResult3Req.newBuilder()
            .setKeyword(query)
            .setHighlight(1)
            .setTeenagersMode(0)
            .setUserAct(USER_ACT)
            .build()

        val resp = grpcClient.call(
            endpoint = SUGGEST_ENDPOINT,
            requestBytes = reqBody.toByteArray(),
            parser = SuggestionResult3Reply.parser()
        )
        return resp.listList.mapNotNull { item ->
            val word = item.keyword.ifBlank {
                item.title.replace("<em class=\"keyword\">", "").replace("</em>", "")
            }.trim()
            if (word.isEmpty()) {
                null
            } else {
                SearchSuggest(
                    title = item.title.ifBlank { word },
                    keyword = word
                )
            }
        }.distinctBy { it.keyword }
    }

    suspend fun search(req: SearchReq): SearchPage {
        return if (req.type == SearchType.ALL) {
            searchAll(req)
        } else {
            searchByType(req)
        }
    }

    private suspend fun searchAll(req: SearchReq): SearchPage {
        val reqBody = SearchAllRequest.newBuilder()
            .setKeyword(req.keyword)
            .setOrder(req.order.toProto())
            .setTidList(req.filterMap[CATEGORY_KEY].orEmpty())
            .setDurationList(req.filterMap[DURATION_KEY].orEmpty())
            .setFromSource(FROM_SOURCE)
            .setLocalTime(localTime())
            .setPagination(
                Pagination.newBuilder()
                    .setPageSize(PAGE_SIZE)
                    .setNext(req.next)
                    .build()
            )
            .setUserAct(USER_ACT)
            .setPubTimeBeginS(req.time.beginS)
            .setPubTimeEndS(req.time.endS)

        if (req.filterMap.isNotEmpty()) {
            reqBody.putAllFilterMap(req.filterMap)
        }

        val resp = grpcClient.call(
            endpoint = ENDPOINT,
            requestBytes = reqBody.build().toByteArray(),
            parser = SearchAllResponse.parser()
        )

        val serverNavs = resp.navList
            .filter { it.type != SearchType.ALL && it.type in SUPPORTED_TYPES && it.name.isNotBlank() }
            .map { SearchNav(type = it.type, name = it.name) }
        return SearchPage(
            keyword = resp.keyword.ifBlank { req.keyword },
            items = resp.itemList.mapNotNull { mapItem(it, resp.trackid) },
            next = resp.pagination.next,
            filters = resp.searchFilter.filterEntriesList.mapNotNull(::mapFilter),
            navs = if (serverNavs.isEmpty()) {
                emptyList()
            } else {
                listOf(SearchNav(type = SearchType.ALL, name = "综合")) + serverNavs
            }
        )
    }

    private suspend fun searchByType(req: SearchReq): SearchPage {
        val reqBody = SearchByTypeRequest.newBuilder()
            .setType(req.type)
            .setKeyword(req.keyword)
            .setFromSource(FROM_SOURCE)
            .setPagination(
                Pagination.newBuilder()
                    .setPageSize(PAGE_SIZE)
                    .setNext(req.next)
                    .build()
            )
            .setUserAct(USER_ACT)

        if (req.filterMap.isNotEmpty()) {
            reqBody.putAllFilterMap(req.filterMap)
        }

        val resp = grpcClient.call(
            endpoint = TYPE_ENDPOINT,
            requestBytes = reqBody.build().toByteArray(),
            parser = SearchByTypeResponse.parser()
        )

        return SearchPage(
            keyword = resp.keyword.ifBlank { req.keyword },
            items = resp.itemsList.mapNotNull { mapItem(it, resp.trackid) },
            next = resp.pagination.next,
            filters = resp.searchFilter.filterEntriesList.mapNotNull(::mapFilter)
        )
    }

    suspend fun recordHistory(keyword: String) {
        val query = keyword.trim()
        if (query.isBlank()) return
        searchHistoryDao.record(
            keyword = query,
            updatedAt = System.currentTimeMillis()
        )
    }

    suspend fun deleteHistory(keyword: String) {
        val query = keyword.trim()
        if (query.isBlank()) return
        searchHistoryDao.deleteByKeyword(query)
    }

    fun observeHistory(
        order: SearchHistoryOrder
    ): Flow<List<String>> {
        val source = when (order) {
            SearchHistoryOrder.TIME -> searchHistoryDao.observeTopKeywordsByTime()
            SearchHistoryOrder.HOT -> searchHistoryDao.observeTopKeywordsByHot()
        }
        return source.map { list -> list.filter { it.isNotBlank() } }
    }

    private fun mapItem(item: Item, pageTrackId: String): SearchItem? {
        val cardType = item.cardItemCase.name
        return when (item.cardItemCase) {
            Item.CardItemCase.AV -> mapVideo(item, pageTrackId)
            Item.CardItemCase.AUTHOR_NEW -> mapAuthor(item)
            Item.CardItemCase.AUTHOR -> mapUpper(item)
            Item.CardItemCase.LIVE_ROOM -> mapLiveRoom(item)
            Item.CardItemCase.LIVE_MASTER -> mapLiveMaster(item)
            Item.CardItemCase.BANGUMI -> mapBangumi(item, pageTrackId)
            Item.CardItemCase.ARTICLE_NEW -> mapArticle(item, cardType)
            Item.CardItemCase.DYNAMIC_NEW -> mapDynamicArticle(item, cardType)
            Item.CardItemCase.ALIENATION_CARD -> item.alienationCard
                .takeIf { it.coverType == 2 }
                ?.let {
                    SearchContent(
                        cardType = cardType, cover = it.cover.httpsImageUrl(),
                        jumpUrl = it.jumpUrl, heightDp = it.coverPicHeight.toInt()
                    )
                }
            Item.CardItemCase.SPECIAL_GUIDE -> item.specialGuide.let {
                SearchContent(
                    cardType = cardType, cover = it.cover.httpsImageUrl(),
                    title = it.title, description = it.desc, phone = it.phone
                )
            }
            Item.CardItemCase.SPECIAL -> item.special.let {
                SearchContent(
                    cardType = cardType, cover = it.cover.httpsImageUrl(),
                    title = it.title, description = it.desc, jumpUrl = item.uri
                )
            }
            Item.CardItemCase.BANNER -> item.banner.let {
                SearchContent(
                    cardType = cardType, cover = it.cover.httpsImageUrl(),
                    title = it.title, jumpUrl = item.uri
                )
            }
            Item.CardItemCase.ACTIVITY_CARD -> item.activityCard.let {
                SearchContent(
                    cardType = cardType, cover = it.cover.httpsImageUrl(),
                    title = it.title, description = it.desc, jumpUrl = item.uri
                )
            }
            Item.CardItemCase.STAR_BANNER -> item.starBanner.let {
                SearchContent(
                    cardType = cardType, cover = it.cover.httpsImageUrl(),
                    title = it.title, description = it.cardDesc, jumpUrl = item.uri
                )
            }
            Item.CardItemCase.HOT_BANNER -> item.hotBanner.let {
                SearchContent(
                    cardType = cardType, cover = it.icon.httpsImageUrl(),
                    title = it.title, description = it.description, jumpUrl = it.moreUrl
                )
            }
            else -> null
        }
    }

    private fun mapVideo(
        item: Item,
        pageTrackId: String
    ): SearchVideo? {
        val av = item.av
        val aid = item.param.toLongOrNull() ?: VideoTargetTool.aid(item.uri) ?: return null
        val cid = VideoTargetTool.cid(item.uri)
            ?: av.share.video.cid.takeIf { it > 0L }
            ?: return null
        val target = VideoTarget.Ugc(
            aid = aid,
            cid = cid,
            bvid = VideoTargetTool.bvid(item.uri),
            src = VideoTargetTool.search(
                uri = item.uri,
                fallbackTrackId = pageTrackId
            )
        )
        return SearchVideo(
            aid = aid,
            cid = cid,
            target = target,
            title = av.title,
            cover = av.cover.httpsImageUrl(),
            author = av.author,
            duration = av.duration,
            viewText = av.viewContent.ifBlank { av.play.toString() },
            danmakuText = av.danmaku.toString(),
            publishTimeText = av.showCardDesc2.removePrefix("· ").takeIf(String::isNotBlank),
            reason = av.takeIf { it.hasRcmdReason() }?.rcmdReason?.content?.takeIf(String::isNotBlank),
            feedbacks = av.feedback.sectionsList.mapNotNull(::mapFeedbackSec)
        )
    }

    private fun mapAuthor(item: Item): SearchAuthor? {
        val author = item.authorNew
        val mid = author.mid.takeIf { it > 0L } ?: item.param.toLongOrNull() ?: return null
        val name = author.title.replace("<em class=\"keyword\">", "").replace("</em>", "").ifBlank { return null }
        return SearchAuthor(
            mid = mid,
            name = name,
            avatar = author.cover.httpsImageUrl().takeIf(String::isNotBlank),
            sign = author.sign.takeIf(String::isNotBlank),
            fansText = author.fans.toString(),
            archivesText = author.archives.toString(),
            level = author.level
        )
    }

    private fun mapUpper(item: Item): SearchAuthor? {
        val upper = item.author
        val mid = item.param.toLongOrNull()?.takeIf { it > 0L } ?: return null
        val name = upper.title.replace("<em class=\"keyword\">", "").replace("</em>", "").ifBlank { return null }
        return SearchAuthor(
            mid = mid,
            name = name,
            avatar = upper.cover.httpsImageUrl().takeIf(String::isNotBlank),
            sign = upper.sign.takeIf(String::isNotBlank),
            fansText = upper.fans.toString(),
            archivesText = upper.archives.toString(),
            level = upper.level
        )
    }

    private fun mapLiveRoom(item: Item): SearchLive? {
        val live = item.liveRoom
        val roomId = live.roomid.takeIf { it > 0L }
            ?: item.param.toLongOrNull()?.takeIf { it > 0L }
            ?: return null
        val ownerName = live.name.replace("<em class=\"keyword\">", "").replace("</em>", "")
        val cover = live.cover.httpsImageUrl()
        val onlineText = live.watchedShow.textSmall.ifBlank { live.online.toString() }
        return SearchLive(
            roomId = roomId,
            title = live.title,
            ownerName = ownerName,
            cover = cover,
            areaName = live.areaV2Name.takeIf(String::isNotBlank),
            onlineText = onlineText,
            isLiving = live.liveStatus == 1,
            route = LiveRoute(
                roomId = roomId,
                title = live.title.replace("<em class=\"keyword\">", "").replace("</em>", "").takeIf(String::isNotBlank),
                cover = cover.takeIf(String::isNotBlank),
                ownerName = ownerName.takeIf(String::isNotBlank),
                onlineText = onlineText
            )
        )
    }

    private fun mapLiveMaster(item: Item): SearchLive? {
        val live = item.liveMaster
        val roomId = live.roomid.takeIf { it > 0L } ?: return null
        val rawTitle = live.title.ifBlank { live.name }
        val ownerName = live.name.replace("<em class=\"keyword\">", "").replace("</em>", "")
        val cover = live.ucover.ifBlank { live.cover }.httpsImageUrl()
        val onlineText = live.watchedShow.textSmall.ifBlank { live.online.toString() }
        return SearchLive(
            roomId = roomId,
            title = rawTitle,
            ownerName = ownerName,
            cover = cover,
            areaName = live.cateName.ifBlank { live.cateParentName }.takeIf(String::isNotBlank),
            onlineText = onlineText,
            isLiving = live.liveStatus == 1,
            route = LiveRoute(
                roomId = roomId,
                title = rawTitle.replace("<em class=\"keyword\">", "").replace("</em>", "").takeIf(String::isNotBlank),
                cover = cover.takeIf(String::isNotBlank),
                ownerName = ownerName.takeIf(String::isNotBlank),
                onlineText = onlineText
            )
        )
    }

    private fun mapBangumi(item: Item, pageTrackId: String): SearchBangumi? {
        val b = item.bangumi
        val title = b.title.ifBlank { return null }
        val seasonId = b.seasonId.takeIf { it > 0L } ?: item.param.toLongOrNull() ?: 0L
        val epId = VideoTargetTool.epId(item.uri) ?: 0L
        val target = if (b.isOut == 0 && (epId > 0L || seasonId > 0L)) {
            VideoTarget.Pgc(
                epId = epId,
                seasonId = seasonId.takeIf { it > 0L },
                src = VideoTargetTool.search(
                    uri = item.uri,
                    fallbackTrackId = pageTrackId
                )
            )
        } else {
            null
        }
        val metaText = b.stylesV2
            .ifBlank { b.styles }
            .ifBlank {
                listOfNotNull(
                    b.area.takeIf(String::isNotBlank),
                    b.label.takeIf(String::isNotBlank)
                ).joinToString(" · ")
            }
            .takeIf(String::isNotBlank)
        val badge = b.badgesV2List.firstOrNull()?.text?.takeIf(String::isNotBlank)
            ?: b.badgesList.firstOrNull()?.text?.takeIf(String::isNotBlank)
        return SearchBangumi(
            seasonId = seasonId,
            target = target,
            title = title,
            cover = b.cover.httpsImageUrl(),
            typeName = b.seasonTypeName.takeIf(String::isNotBlank),
            metaText = metaText,
            ratingText = b.rating.takeIf { it > 0.0 }?.let { String.format(Locale.US, "%.1f分", it) },
            viewText = b.viewContent.takeIf(String::isNotBlank),
            badge = badge,
            fallbackUrl = b.outUrl.ifBlank { item.uri }
        )
    }

    private fun mapArticle(item: Item, cardType: String): SearchArticle? {
        val article = item.articleNew
        val title = article.title.ifBlank { return null }
        val id = article.id.takeIf { it > 0L } ?: item.param.toLongOrNull() ?: 0L
        val opusId = ARTICLE_URI_REGEX.find(item.uri)?.groupValues?.getOrNull(1)
            ?: OPUS_DETAIL_URI_REGEX.find(item.uri)?.groupValues?.getOrNull(1)
            ?: id.takeIf { it > 0L }?.toString()
        val readCount = article.view.takeIf { it > 0 } ?: article.play
        val statText = listOfNotNull(
            readCount.takeIf { it > 0 }?.let { "$it 阅读" },
            article.like.takeIf { it > 0 }?.let { "$it 赞" },
            article.reply.takeIf { it > 0 }?.let { "$it 评论" }
        ).joinToString(" · ").takeIf(String::isNotBlank)
        return SearchArticle(
            cardType = cardType,
            id = id,
            opusId = opusId,
            opusType = 1,
            title = title,
            desc = article.desc.takeIf(String::isNotBlank),
            cover = article.cover.ifBlank { article.imageUrlsList.firstOrNull().orEmpty() }
                .httpsImageUrl()
                .takeIf(String::isNotBlank),
            author = article.name.ifBlank { article.author }.replace("<em class=\"keyword\">", "").replace("</em>", ""),
            statText = statText,
            publishTimeText = article.pubTime.takeIf(String::isNotBlank),
            badge = article.badge.takeIf(String::isNotBlank),
            uri = item.uri
        )
    }

    private fun mapDynamicArticle(item: Item, cardType: String): SearchArticle? {
        val dynamic = item.dynamicNew
        val title = dynamic.title.ifBlank { return null }
        val id = item.param.toLongOrNull() ?: 0L
        val articleId = ARTICLE_URI_REGEX.find(item.uri)?.groupValues?.getOrNull(1)
        val opusId = articleId
            ?: OPUS_DETAIL_URI_REGEX.find(item.uri)?.groupValues?.getOrNull(1)
            ?: DYNAMIC_DETAIL_URI_REGEX.find(item.uri)?.groupValues?.getOrNull(1)
            ?: id.takeIf { it > 0L }?.toString()
        val statText = listOfNotNull(
            dynamic.stat.like.takeIf { it > 0 }?.let { "$it 赞" },
            dynamic.stat.reply.takeIf { it > 0 }?.let { "$it 评论" }
        ).joinToString(" · ").takeIf(String::isNotBlank)
        return SearchArticle(
            cardType = cardType,
            id = id,
            opusId = opusId,
            opusType = if (articleId != null) 1 else 0,
            title = title,
            desc = null,
            cover = dynamic.cover.ifBlank { dynamic.coversList.firstOrNull().orEmpty() }
                .httpsImageUrl()
                .takeIf(String::isNotBlank),
            author = dynamic.upper.title.replace("<em class=\"keyword\">", "").replace("</em>", ""),
            statText = statText,
            publishTimeText = dynamic.upper.ptimeText.takeIf(String::isNotBlank),
            badge = dynamic.badge.takeIf(String::isNotBlank),
            uri = item.uri
        )
    }

    private fun mapFeedbackSec(sec: FeedbackSection): SearchFeedbackSec? {
        val items = sec.itemsList.mapNotNull(::mapFeedbackItem)
        if (items.isEmpty()) return null
        return SearchFeedbackSec(
            title = sec.title,
            type = sec.type,
            items = items
        )
    }

    private fun mapFeedbackItem(item: FeedbackItem): SearchFdItem? {
        val text = item.text.ifBlank { return null }
        return SearchFdItem(
            id = item.id,
            text = text
        )
    }

    private fun mapFilter(entry: FilterEntries): SearchFilter? {
        val key = entry.filterType.ifBlank { return null }
        val ops = entry.valuesList.mapNotNull(::mapOp)
        if (ops.isEmpty()) return null
        return SearchFilter(
            key = key,
            title = entry.title.ifBlank { key },
            ops = ops,
            single = entry.singleSelect
        )
    }

    private fun mapOp(value: FilterValue): SearchOp? {
        val param = when (value.filterParamCase) {
            FilterValue.FilterParamCase.PARAM -> value.param
            FilterValue.FilterParamCase.SORT -> value.sort.toString()
            FilterValue.FilterParamCase.USER_SORT -> value.userSort.toString()
            FilterValue.FilterParamCase.CATEGORY_SORT -> value.categorySort.toString()
            FilterValue.FilterParamCase.USER_TYPE -> value.userType.toString()
            else -> ""
        }
        if (param.isBlank()) return null
        return SearchOp(
            label = value.value.ifBlank { param },
            param = param,
            isDefault = value.subModuleForNeuron.equals(DEFAULT_SUB, ignoreCase = true)
        )
    }

    private fun SearchOrder.toProto(): Sort {
        return when (this) {
            SearchOrder.DEFAULT -> Sort.SORT_DEFAULT
            SearchOrder.VIEW -> Sort.SORT_VIEW_COUNT
            SearchOrder.PUBDATE -> Sort.SORT_PUBLISH_TIME
            SearchOrder.DANMAKU -> Sort.SORT_DANMAKU_COUNT
        }
    }

    private fun localTime(): Int {
        return TimeZone.getDefault().rawOffset / 3_600_000
    }

    private companion object {
        const val ENDPOINT = "bilibili.polymer.app.search.v1.Search/SearchAll"
        const val TYPE_ENDPOINT = "bilibili.polymer.app.search.v1.Search/SearchByType"
        const val SUGGEST_ENDPOINT = "bilibili.app.interface.v1.Search/Suggest3"
        const val FROM_SOURCE = "app_search"
        const val PAGE_SIZE = 20
        const val USER_ACT = "{\"act_seq\":[]}"
        const val DEFAULT_SUB = "default"
        const val CATEGORY_KEY = "category"
        const val DURATION_KEY = "duration"
        val SUPPORTED_TYPES = setOf(
            SearchType.ALL,
            SearchType.USER,
            SearchType.LIVE,
            SearchType.COLUMN,
            SearchType.BANGUMI,
            SearchType.MOVIE
        )
        val ARTICLE_URI_REGEX = Regex("bilibili://article/(\\d+)")
        val OPUS_DETAIL_URI_REGEX = Regex("bilibili://opus/detail/(\\d+)")
        val DYNAMIC_DETAIL_URI_REGEX = Regex("bilibili://following/detail/(\\d+)")
    }
}

@Module
@InstallIn(SingletonComponent::class)
object SearchModule {
    @Provides
    @Singleton
    fun provideSearchHistoryDb(
        @ApplicationContext context: Context
    ): SearchHistoryDb {
        return Room.databaseBuilder(
            context,
            SearchHistoryDb::class.java,
            "search_history.db"
        ).build()
    }

    @Provides
    fun provideSearchHistoryDao(db: SearchHistoryDb): SearchHistoryDao {
        return db.dao()
    }
}
