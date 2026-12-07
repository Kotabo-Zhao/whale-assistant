package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class WhaleWebSearchTest {
    private val key = "sk-unit-search-key"

    @Test fun successfulSearchUsesDeepSeekAndKeepsResultFields() {
        val bodies = mutableListOf<String>()
        var htmlCalled = false
        val result = WhaleWebFetcher.search(
            query = "DeepSeek V4 发布",
            limit = 5,
            auth = SearchAuth.deepseek(key),
            transport = { apiKey, body ->
                assertEquals(key, apiKey)
                assertFalse(body.contains(key))
                bodies.add(body)
                DeepSeekSearchResponse(200, successPayload())
            },
            htmlSearch = { _, _, _ ->
                htmlCalled = true
                error("successful DeepSeek search must not scrape")
            },
        )
        assertFalse(htmlCalled)
        assertEquals(1, bodies.size)
        val request = JSONObject(bodies.single())
        assertEquals("DeepSeek V4 发布", request.getString("query"))
        assertEquals(5, request.getInt("count"))
        assertFalse(request.has("ori_question"))
        assertFalse(request.has("need_content"))
        assertEquals("deepseek_search", result.getString("provider"))
        assertEquals("auto", result.getString("platform"))
        assertEquals(1, result.getInt("count"))
        assertFalse(result.has("fallbackReason"))
        assertFalse(result.toString().contains(key))
        val item = result.getJSONArray("items").getJSONObject(0)
        assertEquals("DeepSeek V4 模型发布", item.getString("title"))
        assertEquals("https://example.com/deepseek-v4", item.getString("url"))
        assertEquals("短摘要", item.getString("snippet"))
        assertEquals("长摘要", item.getString("summary"))
        assertEquals("Example News", item.getString("site_name"))
        assertEquals("2026-06-01T00:00:00+00:00", item.getString("date"))
        assertEquals(3, item.getInt("authority"))
        assertEquals(2.4, item.getDouble("rerank_score"), 0.001)
        assertFalse(item.has("content"))
        assertFalse(item.has("site_icon"))
    }

    @Test fun emptyResultsStayOnDeepSeek() {
        var htmlCalled = false
        val result = WhaleWebFetcher.search(
            query = "没有任何匹配的冷门词",
            auth = SearchAuth.deepseek(key),
            transport = { _, _ -> DeepSeekSearchResponse(200, """{"results":[]}""") },
            htmlSearch = { _, _, _ ->
                htmlCalled = true
                error("empty results are valid")
            },
        )
        assertFalse(htmlCalled)
        assertEquals("deepseek_search", result.getString("provider"))
        assertEquals(0, result.getInt("count"))
        assertEquals(0, result.getJSONArray("items").length())
        assertFalse(result.has("fallbackReason"))
    }

    @Test fun missingKeyFallsBackWithoutCallingDeepSeek() {
        var transportCalled = false
        val result = WhaleWebFetcher.search(
            query = "今天天气",
            context = null,
            transport = { _, _ ->
                transportCalled = true
                error("missing key must not call DeepSeek")
            },
            htmlSearch = { query, limit, platform ->
                assertEquals("今天天气", query)
                assertEquals(5, limit)
                assertEquals("auto", platform)
                "bing_cn" to item("备用标题", "https://example.com/weather")
            },
        )
        assertFalse(transportCalled)
        assertEquals("bing_cn", result.getString("provider"))
        assertEquals("deepseek_search", result.getString("fallbackFrom"))
        assertEquals("no_api_key", result.getString("fallbackReason"))
        assertTrue(result.getString("note").contains("bing_cn"))
        assertEquals(1, result.getInt("count"))
    }

    @Test fun nonDeepSeekCustomProviderFallsBackWithoutSendingItsKey() {
        val official = "sk-official-unit"
        val custom = "sk-custom-unit"
        val auth = DeepSeekWebSearch.chooseAuth(
            official,
            listOf(ChatEndpointFact("proxy.example", isCustom = true, apiKey = custom)),
        )
        assertEquals(SearchAuth.Mode.CUSTOM_PROVIDER, auth.mode)
        assertFalse(auth.toString().contains(official))
        assertFalse(auth.toString().contains(custom))
        var transportCalled = false
        val result = WhaleWebFetcher.search(
            query = "开源模型",
            auth = auth,
            transport = { _, _ ->
                transportCalled = true
                error("custom provider must not call DeepSeek")
            },
            htmlSearch = { _, _, _ -> "sogou" to item("搜狗结果", "https://example.com/sogou") },
        )
        assertFalse(transportCalled)
        assertEquals("sogou", result.getString("provider"))
        assertEquals("custom_provider", result.getString("fallbackReason"))
        assertFalse(result.toString().contains(official))
        assertFalse(result.toString().contains(custom))
    }

    @Test fun apiFailureAndMalformedSuccessFallBack() {
        val failures = listOf(
            DeepSeekSearchResponse(401, ""),
            DeepSeekSearchResponse(500, ""),
            DeepSeekSearchResponse(200, "not-json"),
            DeepSeekSearchResponse(200, """{"results":null}"""),
        )
        for (failure in failures) {
            var htmlCalled = false
            val result = WhaleWebFetcher.search(
                query = "fallback please",
                auth = SearchAuth.deepseek(key),
                transport = { _, _ ->
                    if (failure.status == 500) throw java.io.IOException("down")
                    failure
                },
                htmlSearch = { query, _, platform ->
                    htmlCalled = true
                    assertEquals("fallback please", query)
                    assertEquals("auto", platform)
                    "duckduckgo" to item("DDG", "https://example.com/ddg")
                },
            )
            assertTrue(failure.toString(), htmlCalled)
            assertEquals("duckduckgo", result.getString("provider"))
            assertEquals("api_error", result.getString("fallbackReason"))
            assertEquals("deepseek_search", result.getString("fallbackFrom"))
            assertFalse(result.toString().contains(key))
        }
    }

    @Test fun queryLongerThan128CodePointsIsSplitInsteadOfRejected() {
        val bodies = mutableListOf<String>()
        val words = (1..80).joinToString(" ") { "alpha$it" }
        WhaleWebFetcher.search(
            query = words,
            auth = SearchAuth.deepseek(key),
            transport = { _, body ->
                bodies.add(body)
                DeepSeekSearchResponse(200, """{"results":[]}""")
            },
            htmlSearch = { _, _, _ -> error("split query still succeeded") },
        )
        assertEquals(DeepSeekWebSearch.MAX_CHUNKS, bodies.size)
        val sent = bodies.map { JSONObject(it) }
        val covered = mutableListOf<String>()
        val clippedOriginal = DeepSeekWebSearch.truncateCodePoints(words, 128).trim()
        sent.forEach { request ->
            val query = request.getString("query")
            assertTrue(query.codePointCount(0, query.length) in 1..128)
            assertFalse(query.isBlank())
            assertFalse(query.contains(key))
            query.split(' ').forEach { token -> assertTrue(token, token.matches(Regex("alpha\\d+"))) }
            covered.addAll(query.split(' '))
            if (request.has("ori_question")) {
                val ori = request.getString("ori_question")
                assertTrue(ori.codePointCount(0, ori.length) in 1..128)
                assertFalse(ori.isBlank())
                assertFalse(ori.contains(key))
            } else {
                assertEquals(clippedOriginal, query)
            }
        }
        assertEquals(words.split(' ').take(covered.size), covered)
        assertTrue(covered.size < words.split(' ').size)
    }

    @Test fun exactLimitStaysOneRequestAndOverflowIsCutOnCodePoints() {
        val exact = "测".repeat(128)
        val exactBodies = mutableListOf<String>()
        WhaleWebFetcher.search(
            query = exact,
            limit = 20,
            auth = SearchAuth.deepseek(key),
            transport = { _, body ->
                exactBodies.add(body)
                DeepSeekSearchResponse(200, """{"results":[]}""")
            },
            htmlSearch = { _, _, _ -> error("exact query should succeed") },
        )
        assertEquals(1, exactBodies.size)
        val exactRequest = JSONObject(exactBodies.single())
        assertEquals(exact, exactRequest.getString("query"))
        assertEquals(128, exactRequest.getString("query").codePointCount(0, exact.length))
        assertEquals(8, exactRequest.getInt("count"))
        assertFalse(exactRequest.has("ori_question"))

        val emoji = "😀".repeat(129)
        assertEquals(129, emoji.codePointCount(0, emoji.length))
        val emojiBodies = mutableListOf<String>()
        WhaleWebFetcher.search(
            query = emoji,
            auth = SearchAuth.deepseek(key),
            transport = { _, body ->
                emojiBodies.add(body)
                DeepSeekSearchResponse(200, """{"results":[]}""")
            },
            htmlSearch = { _, _, _ -> error("emoji query should succeed") },
        )
        assertEquals(2, emojiBodies.size)
        val first = JSONObject(emojiBodies[0]).getString("query")
        val second = JSONObject(emojiBodies[1]).getString("query")
        assertEquals(128, first.codePointCount(0, first.length))
        assertEquals(1, second.codePointCount(0, second.length))
        assertEquals(emoji, first + second)
    }

    @Test fun siteScopedSearchKeepsOperatorInsideTheLimit() {
        val bodies = mutableListOf<String>()
        val keyword = "hook ".repeat(40).trim()
        val result = WhaleWebFetcher.search(
            query = keyword,
            platform = "github",
            auth = SearchAuth.deepseek(key),
            transport = { _, body ->
                bodies.add(body)
                DeepSeekSearchResponse(
                    200,
                    """{"results":[{"title":"hooks","url":"https://github.com/example/hooks","snippet":"docs"}]}""",
                )
            },
            htmlSearch = { _, _, _ -> error("site search should stay on DeepSeek") },
        )
        assertEquals("github", result.getString("platform"))
        assertEquals("deepseek_search", result.getString("provider"))
        assertTrue(bodies.size in 2..DeepSeekWebSearch.MAX_CHUNKS)
        bodies.forEach { raw ->
            val request = JSONObject(raw)
            val query = request.getString("query")
            assertTrue(query.startsWith("site:github.com "))
            assertTrue(query.codePointCount(0, query.length) in 1..128)
            val ori = request.getString("ori_question")
            assertTrue(ori.codePointCount(0, ori.length) in 1..128)
            assertFalse(query.contains(key))
        }
    }

    @Test fun bilibiliNativeSearchDoesNotCallDeepSeek() {
        var transportCalled = false
        val result = WhaleWebFetcher.search(
            query = "b站 猫咪",
            platform = "bilibili",
            auth = SearchAuth.deepseek(key),
            transport = { _, _ ->
                transportCalled = true
                error("native bilibili must win")
            },
            bilibiliNative = { keyword, limit, _ ->
                assertEquals("猫咪", keyword)
                assertEquals(5, limit)
                JSONArray().put(
                    JSONObject()
                        .put("title", "猫咪")
                        .put("url", "https://www.bilibili.com/video/BV1xx")
                        .put("bvid", "BV1xx"),
                )
            },
        )
        assertFalse(transportCalled)
        assertEquals("bilibili_api", result.getString("provider"))
        assertEquals("bilibili", result.getString("platform"))
        assertEquals("BV1xx", result.getJSONArray("items").getJSONObject(0).getString("bvid"))
        assertFalse(result.has("fallbackReason"))
    }

    @Test fun bilibiliNativeMissFallsBackToSiteScopedSearch() {
        val bodies = mutableListOf<String>()
        val result = WhaleWebFetcher.search(
            query = "哔哩哔哩 纪录片",
            platform = "bilibili",
            auth = SearchAuth.deepseek(key),
            transport = { _, body ->
                bodies.add(body)
                DeepSeekSearchResponse(200, """{"results":[]}""")
            },
            htmlSearch = { _, _, _ -> error("empty site search is still DeepSeek") },
            bilibiliNative = { _, _, _ -> JSONArray() },
        )
        assertEquals("deepseek_search", result.getString("provider"))
        assertEquals("bilibili", result.getString("platform"))
        assertTrue(JSONObject(bodies.single()).getString("query").startsWith("site:bilibili.com/video "))
    }

    @Test fun bilibiliNativeFailureCanStillUseHtmlEngines() {
        var htmlQuery = ""
        val result = WhaleWebFetcher.search(
            query = "猫咪",
            platform = "bilibili",
            auth = SearchAuth.deepseek(key),
            transport = { _, _ -> DeepSeekSearchResponse(503, "") },
            htmlSearch = { query, _, platform ->
                htmlQuery = query
                assertEquals("bilibili", platform)
                "bing_cn" to item("网页上的视频", "https://www.bilibili.com/video/BV1yy")
            },
            bilibiliNative = { _, _, _ -> JSONArray() },
        )
        assertTrue(htmlQuery.startsWith("site:bilibili.com/video 猫咪"))
        assertEquals("bing_cn", result.getString("provider"))
        assertEquals("api_error", result.getString("fallbackReason"))
    }

    @Test fun xiaohongshuSearchKeepsRenderHint() {
        val result = WhaleWebFetcher.search(
            query = "小红书 咖啡店",
            auth = SearchAuth.deepseek(key),
            transport = { _, body ->
                val query = JSONObject(body).getString("query")
                assertTrue(query.startsWith("site:xiaohongshu.com "))
                assertFalse(query.contains("小红书"))
                DeepSeekSearchResponse(200, """{"results":[]}""")
            },
            htmlSearch = { _, _, _ -> error("xhs deepseek success") },
        )
        assertEquals("xiaohongshu", result.getString("platform"))
        assertEquals("deepseek_search", result.getString("provider"))
        assertTrue(result.getString("xhsSearchUrl").startsWith("https://www.xiaohongshu.com/search_result?keyword="))
        assertTrue(result.getString("hint").contains("whale_web_render"))
    }

    @Test fun blankQueryIsRejectedBeforeAnySearch() {
        assertThrows(IllegalArgumentException::class.java) {
            WhaleWebFetcher.search(
                query = "   ",
                auth = SearchAuth.deepseek(key),
                transport = { _, _ -> error("no request") },
                htmlSearch = { _, _, _ -> error("no html") },
                bilibiliNative = { _, _, _ -> error("no bili") },
            )
        }
    }

    @Test fun chooseAuthPrefersOfficialKeyAndDeepSeekHostedCustomKeys() {
        val official = DeepSeekWebSearch.chooseAuth(
            key,
            listOf(
                ChatEndpointFact("api.deepseek.com", isCustom = false, apiKey = key),
                ChatEndpointFact("api.openai.com", isCustom = false, apiKey = "sk-openai"),
            ),
        )
        assertEquals(SearchAuth.Mode.DEEPSEEK, official.mode)
        assertEquals(key, official.apiKey)

        val hosted = DeepSeekWebSearch.chooseAuth(
            "",
            listOf(ChatEndpointFact("api.deepseek.com", isCustom = true, apiKey = "sk-hosted")),
        )
        assertEquals(SearchAuth.Mode.DEEPSEEK, hosted.mode)
        assertEquals("sk-hosted", hosted.apiKey)
        assertFalse(hosted.toString().contains("sk-hosted"))

        val openaiOnly = DeepSeekWebSearch.chooseAuth(
            "",
            listOf(ChatEndpointFact("api.openai.com", isCustom = false, apiKey = "sk-openai")),
        )
        assertEquals(SearchAuth.Mode.NO_KEY, openaiOnly.mode)

        val unsafe = DeepSeekWebSearch.chooseAuth("sk-bad\nkey", emptyList())
        assertEquals(SearchAuth.Mode.NO_KEY, unsafe.mode)
        assertFalse(ChatEndpointFact("api.deepseek.com", false, key).toString().contains(key))
    }

    @Test fun clientPostsBearerTokenToTheSearchEndpointAndIgnoresErrorBodies() {
        val fake = FakeConnection(200, """{"results":[]}""")
        var opened: String? = null
        val response = DeepSeekSearchClient { url ->
            opened = url.toString()
            fake
        }.exchange(key, """{"query":"天气","count":5}""")
        assertEquals(DeepSeekWebSearch.ENDPOINT, opened)
        assertEquals(200, response.status)
        assertEquals("""{"results":[]}""", response.body)
        assertEquals("POST", fake.requestMethod)
        assertFalse(fake.instanceFollowRedirects)
        assertEquals("Bearer $key", fake.getRequestProperty("Authorization"))
        assertEquals("application/json", fake.getRequestProperty("Content-Type"))
        assertEquals("""{"query":"天气","count":5}""", fake.requestBody.toString(Charsets.UTF_8.name()))
        assertFalse(fake.requestBody.toString(Charsets.UTF_8.name()).contains(key))
        assertTrue(fake.closed)

        var openedOnError = false
        val denied = FakeConnection(401, "should not be read")
        val deniedResponse = DeepSeekSearchClient { url ->
            openedOnError = true
            assertEquals(DeepSeekWebSearch.ENDPOINT, url.toString())
            denied
        }.exchange(key, """{"query":"天气","count":1}""")
        assertTrue(openedOnError)
        assertEquals(401, deniedResponse.status)
        assertEquals("", deniedResponse.body)
        assertTrue(denied.closed)
        assertFalse(denied.readInput)

        var openedUnsafe = false
        assertThrows(IllegalArgumentException::class.java) {
            DeepSeekSearchClient {
                openedUnsafe = true
                error("unsafe key must not open a connection")
            }.exchange("bad\nkey", "{}")
        }
        assertFalse(openedUnsafe)
    }

    private fun successPayload(): String = """
        {
          "results": [
            {
              "rerank_score": 2.4,
              "title": "DeepSeek V4 模型发布",
              "url": "https://example.com/deepseek-v4",
              "snippet": "短摘要",
              "summary": "长摘要",
              "content": "正文不该进入工具结果",
              "site_name": "Example News",
              "site_icon": "https://example.com/favicon.ico",
              "date": "2026-06-01T00:00:00+00:00",
              "authority": 3
            },
            {"title": "丢掉", "url": "not-a-url", "snippet": "无协议"}
          ]
        }
    """.trimIndent()

    private fun item(title: String, url: String): JSONArray =
        JSONArray().put(JSONObject().put("title", title).put("url", url).put("snippet", "摘要"))

    private class FakeConnection(private val status: Int, private val response: String) : HttpURLConnection(URL(DeepSeekWebSearch.ENDPOINT)) {
        val requestBody = java.io.ByteArrayOutputStream()
        var closed = false
        var readInput = false
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getOutputStream(): java.io.OutputStream = requestBody
        override fun getResponseCode() = status
        override fun getInputStream(): java.io.InputStream {
            readInput = true
            check(status == 200) { "error body must not be read" }
            return response.byteInputStream()
        }
    }
}
