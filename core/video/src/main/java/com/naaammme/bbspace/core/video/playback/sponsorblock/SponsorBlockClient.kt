package com.naaammme.bbspace.core.video.playback.sponsorblock

import android.util.LruCache
import com.naaammme.bbspace.core.settings.SponsorBlockCategory
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal data class SponsorBlockSegment(
    val cid: Long,
    val range: SponsorBlockRange,
    val videoDurationMs: Long?,
)

internal class SponsorBlockClient(
    okHttpClient: OkHttpClient,
) {
    private data class CachedSegments(
        val segments: List<SponsorBlockSegment>,
        val fetchedAt: TimeMark,
    )

    private val httpClient = okHttpClient.newBuilder()
        .callTimeout(8, TimeUnit.SECONDS)
        .build()
    private val cache = LruCache<String, CachedSegments>(32)

    suspend fun fetch(bvid: String): List<SponsorBlockSegment> {
        cache.get(bvid)?.takeIf { it.fetchedAt.elapsedNow() < CACHE_TTL }?.let {
            return it.segments
        }
        val segments = suspendCancellableCoroutine<List<SponsorBlockSegment>> { continuation ->
            val prefix = MessageDigest.getInstance("SHA-256")
                .digest(bvid.toByteArray())
                .take(2)
                .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            val url = SEGMENTS_URL.toHttpUrl()
                .newBuilder()
                .addPathSegment(prefix)
                .addQueryParameter("categories", CATEGORIES)
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Origin", ORIGIN)
                .header("X-Ext-Version", "bbspace")
                .build()
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            when {
                                it.code == 404 -> emptyList()
                                !it.isSuccessful -> throw IOException("SponsorBlock HTTP ${it.code}")
                                else -> parseSegments(bvid, checkNotNull(it.body).string())
                            }
                        }
                    })
                }
            })
        }
        cache.put(bvid, CachedSegments(segments, TimeSource.Monotonic.markNow()))
        return segments
    }

    private fun parseSegments(bvid: String, json: String): List<SponsorBlockSegment> {
        val videos = JSONArray(json)
        return buildList {
            for (index in 0 until videos.length()) {
                val video = videos.getJSONObject(index)
                if (video.optString("videoID") != bvid) continue
                val segments = video.getJSONArray("segments")
                for (segmentIndex in 0 until segments.length()) {
                    val segment = segments.optJSONObject(segmentIndex) ?: continue
                    if (segment.optString("actionType") != "skip") continue
                    val category = CATEGORIES_BY_CODE[segment.optString("category")] ?: continue
                    val cid =
                        segment.optString("cid").toLongOrNull()?.takeIf { it > 0L } ?: continue
                    val times = segment.optJSONArray("segment") ?: continue
                    val startMs = times.optDouble(0).toPositionMs() ?: continue
                    val endMs =
                        times.optDouble(1).toPositionMs()?.takeIf { it > startMs } ?: continue
                    val durationMs =
                        segment.optDouble("videoDuration").toPositionMs()?.takeIf { it > 0L }
                    add(
                        SponsorBlockSegment(
                            cid,
                            SponsorBlockRange(startMs, endMs, category),
                            durationMs
                        )
                    )
                }
            }
        }
    }

    private fun Double.toPositionMs(): Long? =
        takeIf { it.isFinite() && it >= 0.0 && it < Long.MAX_VALUE / 1000.0 }
            ?.let { (it * 1000).roundToLong() }

    private companion object {
        const val SEGMENTS_URL = "https://bsb.prts.cc/api/skipSegments"
        const val ORIGIN = "android-app://com.naaammme.bbspace"
        val CATEGORIES_BY_CODE = SponsorBlockCategory.entries.associateBy { it.code }
        val CATEGORIES = JSONArray(CATEGORIES_BY_CODE.keys.toList()).toString()
        val CACHE_TTL = 5.minutes
    }
}
