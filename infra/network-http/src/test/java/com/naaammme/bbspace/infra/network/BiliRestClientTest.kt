package com.naaammme.bbspace.infra.network

import com.naaammme.bbspace.core.common.BiliConstants
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BiliRestClientTest {
    @get:Rule
    val server = MockWebServer()

    private val signKey = BiliSignKey.APP
    private val params = mapOf("keyword" to "猫 +%&", "empty" to "")
    private val signedParams = Regex(
        "appkey=${Regex.escape(signKey.appKey)}&empty=&keyword=%E7%8C%AB%20%2B%25%26&sign=[0-9a-f]{32}"
    )
    private val httpClient = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
    private val headerBuilder = mockk<BiliHeaderBuilder> {
        every { build() } returns mapOf("app-key" to BiliConstants.APP_KEY_NAME)
    }
    private val client = BiliRestClient(httpClient, headerBuilder)

    @Test
    fun signedGetSendsEncodedQuery() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"code":0,"data":"ok"}"""))

        val response = client.getSigned(server.url("/get").toString(), params, signKey)
        val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        val url = checkNotNull(request.requestUrl)

        assertEquals("ok", response.getString("data"))
        assertEquals("GET", request.method)
        assertEquals("/get", url.encodedPath)
        assertEquals(BiliConstants.APP_KEY_NAME, request.getHeader("app-key"))
        assertTrue(signedParams.matches(url.encodedQuery.orEmpty()))
    }

    @Test
    fun signedPostSendsEncodedBody() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"code":0}"""))

        client.postSigned(server.url("/post").toString(), params, signKey)
        val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))

        assertEquals("POST", request.method)
        assertEquals("/post", request.path)
        assertTrue(signedParams.matches(request.body.readUtf8()))
    }

    @Test
    fun businessErrorPreservesCodeAndMessage() {
        server.enqueue(MockResponse().setBody("""{"code":-400,"message":"invalid parameter"}"""))

        val error = assertThrows(BiliApiException::class.java) {
            runBlocking { client.postSigned(server.url("/post").toString(), params, signKey) }
        }

        assertEquals(-400, error.code)
        assertEquals("invalid parameter", error.message)
    }
}
