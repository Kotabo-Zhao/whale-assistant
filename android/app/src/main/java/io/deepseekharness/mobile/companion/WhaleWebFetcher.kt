package io.deepseekharness.mobile.companion

import android.content.Context
import io.deepseekharness.mobile.runtime.ModelProvider
import io.deepseekharness.mobile.runtime.RuntimeStore
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

/**
 * 原生安全网页抓取与多源社区搜索工具（基于内置 Jsoup，零外部运行时依赖）。
 *
 * - SSRF 防护：复用 [WhaleCustomToolEngine.isHostBlocked] 并校验 DNS 解析结果，
 *   手动追踪最多 4 跳重定向且每跳均重新校验；
 * - 体积上限：单次最多读取 256 KiB 原始响应体；
 * - `whale_web_search` 的网页检索优先走 DeepSeek 官方 Search API（见 [DeepSeekWebSearch]）：
 *   1. B 站仍走 api.bilibili.com 原生直搜；原生调用失败时，再用 `site:bilibili.com/video` 做网页检索；
 *   2. 小红书 / 知乎 / GitHub 用 Search API 的 `site:` 定向，并提示可配合 `whale_web_render` 读取动态正文；
 *   3. 没有可用的 DeepSeek 密钥、当前对话走非 DeepSeek 自定义供应商，或 Search API 失败时，
 *      回退到 Bing 中文 / 搜狗 / DuckDuckGo HTML，并在结果的 `provider` 里标明实际来源。
 * - 搜图仍走 Bing / 百度图片，不走 Search API（该接口暂不支持图片搜索）。
 */
internal object WhaleWebFetcher {
    private const val MAX_REDIRECTS = 4
    private const val MAX_RESPONSE_BYTES = 256 * 1024
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    data class FetchResult(
        val ok: Boolean,
        val status: Int,
        val finalUrl: String,
        val title: String,
        val content: String,
        val truncatedBytes: Boolean = false,
    )

    /** 校验 URL 协议与目标主机（静态规则 + DNS 私有地址拦截）。 */
    fun validatePublicUrl(rawUrl: String): URI {
        val trimmed = rawUrl.trim()
        require(trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
            "仅支持 http:// 或 https:// 网址"
        }
        val uri = runCatching { URI(trimmed) }.getOrElse {
            throw IllegalArgumentException("URL 格式无效：$trimmed")
        }
        val host = uri.host?.trim().orEmpty()
        require(host.isNotEmpty()) { "URL 缺少合法主机名" }
        require(!WhaleCustomToolEngine.isHostBlocked(host)) { "禁止访问本机或内网地址：$host" }
        val resolved = runCatching { InetAddress.getAllByName(host) }.getOrNull().orEmpty()
        for (addr in resolved) {
            if (isPrivateAddress(addr)) {
                throw IllegalArgumentException("目标域名解析到内网或受保护地址，已拒绝访问：$host")
            }
        }
        return uri
    }

    internal fun isPrivateAddress(addr: InetAddress): Boolean =
        addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress ||
            WhaleCustomToolEngine.isHostBlocked(addr.hostAddress.orEmpty())

    /** 安全抓取网页并提取正文与标题（防 SSRF、防大文件 OOM、Jsoup 清洗）。 */
    fun fetch(rawUrl: String, maxChars: Int = 6_000, context: Context? = null): FetchResult {
        val safeMaxChars = maxChars.coerceIn(500, 12_000)
        var currentUri = validatePublicUrl(rawUrl)
        var statusCode = 0
        var rawHtml = ""
        var truncated = false
        var contentType = ""

        for (hop in 0..MAX_REDIRECTS) {
            val conn = (URL(currentUri.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,text/plain,application/json;q=0.9,*/*;q=0.8")
                if (context != null) {
                    WhaleSiteVault.cookieForUrl(context, currentUri.toString())?.let { cookie ->
                        setRequestProperty("Cookie", cookie)
                    }
                }
            }
            try {
                statusCode = conn.responseCode
                if (statusCode in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty() || hop >= MAX_REDIRECTS) break
                    val nextUrl = currentUri.resolve(location).toString()
                    currentUri = validatePublicUrl(nextUrl)
                    continue
                }
                contentType = conn.contentType.orEmpty().lowercase()
                val stream = if (statusCode in 200..299) conn.inputStream else conn.errorStream
                if (stream != null) {
                    val (bytes, hitCap) = readBoundedBytes(stream, MAX_RESPONSE_BYTES)
                    rawHtml = String(bytes, Charsets.UTF_8)
                    truncated = hitCap
                }
                break
            } finally {
                conn.disconnect()
            }
        }

        val (title, cleaned) = if (contentType.contains("json") || contentType.contains("text/plain")) {
            "" to rawHtml.replace(Regex("\\s+"), " ").trim().take(safeMaxChars)
        } else {
            extractReadableText(rawHtml, safeMaxChars)
        }

        return FetchResult(
            ok = statusCode in 200..299,
            status = statusCode,
            finalUrl = currentUri.toString(),
            title = title,
            content = cleaned,
            truncatedBytes = truncated,
        )
    }

    /**
     * 多源联网搜索。
     *
     * 通用网页与小红书 / 知乎 / GitHub 定向检索优先调用 DeepSeek Search API。
     * B 站先走原生接口；原生没有结果时，再用 `site:bilibili.com/video` 走同一套网页检索。
     * [auth]、[transport]、[htmlSearch]、[bilibiliNative] 仅供测试注入；生产调用沿用原来的四个参数。
     */
    fun search(
        query: String,
        limit: Int = 5,
        platform: String = "auto",
        context: Context? = null,
        auth: SearchAuth? = null,
        transport: DeepSeekSearchTransport? = null,
        htmlSearch: ((query: String, limit: Int, platform: String) -> Pair<String, JSONArray>)? = null,
        bilibiliNative: ((keyword: String, limit: Int, context: Context?) -> JSONArray)? = null,
    ): JSONObject {
        val q = query.trim()
        require(q.isNotEmpty()) { "缺少搜索关键词 query" }
        val safeLimit = limit.coerceIn(1, 8)
        val normPlatform = detectPlatform(q, platform)
        val resolvedAuth = auth ?: loadSearchAuth(context)
        val client = transport ?: DeepSeekSearchClient()
        val html = htmlSearch ?: ::defaultHtmlSearch
        val nativeBili = bilibiliNative ?: ::searchBilibiliNative

        if (normPlatform == "bilibili") {
            val keyword = platformKeyword(q, "bilibili")
            val biliItems = runCatching { nativeBili(keyword, safeLimit, context) }.getOrDefault(JSONArray())
            if (biliItems.length() > 0) {
                return baseResult(q, "bilibili", "bilibili_api", biliItems)
            }
            return searchOpenWeb(
                originalQuery = q,
                keyword = keyword,
                site = "bilibili.com/video",
                limit = safeLimit,
                platform = "bilibili",
                auth = resolvedAuth,
                transport = client,
                html = html,
            )
        }

        if (normPlatform == "xiaohongshu") {
            val keyword = platformKeyword(q, "xiaohongshu")
            val web = searchOpenWeb(
                originalQuery = q,
                keyword = keyword,
                site = "xiaohongshu.com",
                limit = safeLimit,
                platform = "xiaohongshu",
                auth = resolvedAuth,
                transport = client,
                html = html,
            )
            val xhsSearchUrl = "https://www.xiaohongshu.com/search_result?keyword=${URLEncoder.encode(keyword, "UTF-8")}"
            return web
                .put("xhsSearchUrl", xhsSearchUrl)
                .put("hint", "如需查看小红书笔记正文或站内实时结果，请调用 whale_web_render 渲染上述链接或 xhsSearchUrl。")
        }

        val site = when (normPlatform) {
            "zhihu" -> "zhihu.com"
            "github" -> "github.com"
            else -> null
        }
        val keyword = if (site != null) platformKeyword(q, normPlatform) else q
        return searchOpenWeb(
            originalQuery = q,
            keyword = keyword,
            site = site,
            limit = safeLimit,
            platform = normPlatform,
            auth = resolvedAuth,
            transport = client,
            html = html,
        )
    }

    private fun searchOpenWeb(
        originalQuery: String,
        keyword: String,
        site: String?,
        limit: Int,
        platform: String,
        auth: SearchAuth,
        transport: DeepSeekSearchTransport,
        html: (query: String, limit: Int, platform: String) -> Pair<String, JSONArray>,
    ): JSONObject {
        val effectiveQuery = if (site != null) "site:$site $keyword" else keyword
        val deepSeekItems = if (auth.mode == SearchAuth.Mode.DEEPSEEK) {
            queryDeepSeek(auth.apiKey, originalQuery, keyword, site, limit, transport)
        } else {
            null
        }
        if (deepSeekItems != null) {
            return baseResult(originalQuery, platform, DeepSeekWebSearch.PROVIDER, deepSeekItems)
        }
        val (provider, items) = runCatching { html(effectiveQuery, limit, platform) }.getOrDefault("none" to JSONArray())
        val reason = if (auth.mode == SearchAuth.Mode.DEEPSEEK) "api_error" else auth.fallbackReason
        val shown = provider.ifBlank { "none" }
        return baseResult(originalQuery, platform, shown, items)
            .put("fallbackFrom", DeepSeekWebSearch.PROVIDER)
            .put("fallbackReason", reason)
            .put("note", fallbackNote(reason, shown))
    }

    /**
     * 成功（含空结果）返回条目数组；全部请求失败或没有合法 query 时返回 null，调用方改走 HTML。
     * 空的 `results` 是合法成功，不再刮网页。
     */
    private fun queryDeepSeek(
        apiKey: String,
        originalQuery: String,
        keyword: String,
        site: String?,
        limit: Int,
        transport: DeepSeekSearchTransport,
    ): JSONArray? {
        if (!DeepSeekWebSearch.isHeaderSafeKey(apiKey)) return null
        val queries = DeepSeekWebSearch.queriesFor(keyword, site)
        if (queries.isEmpty()) return null
        val merged = JSONArray()
        val seen = HashSet<String>()
        var anySuccess = false
        for (sent in queries) {
            val remaining = limit - merged.length()
            if (remaining <= 0) break
            val body = runCatching {
                DeepSeekWebSearch.requestBody(sent, remaining, DeepSeekWebSearch.oriQuestion(originalQuery, sent))
            }.getOrNull() ?: continue
            val response = runCatching { transport.exchange(apiKey, body) }.getOrNull() ?: continue
            if (response.status != 200) continue
            val page = runCatching { DeepSeekWebSearch.parseResults(response.body, remaining) }.getOrNull() ?: continue
            anySuccess = true
            for (i in 0 until page.length()) {
                if (merged.length() >= limit) break
                val item = page.optJSONObject(i) ?: continue
                val url = item.optString("url")
                if (seen.add(url)) merged.put(item)
            }
        }
        return if (anySuccess) merged else null
    }

    private fun loadSearchAuth(context: Context?): SearchAuth {
        if (context == null) return SearchAuth.noKey()
        return runCatching {
            val store = RuntimeStore(context)
            val settings = store.settings()
            val deepseekKey = store.readModelCredential(ModelProvider.DEEPSEEK.wireValue).orEmpty()
            val endpoints = ArrayList<ChatEndpointFact>()
            for ((provider, host) in DeepSeekWebSearch.builtinChatHosts) {
                endpoints.add(ChatEndpointFact(host, isCustom = false, apiKey = store.readModelCredential(provider.wireValue).orEmpty()))
            }
            for (custom in settings.customModelProviders) {
                val host = runCatching { URI(custom.baseUrl).host }.getOrNull().orEmpty()
                endpoints.add(ChatEndpointFact(host, isCustom = true, apiKey = store.readModelCredential(custom.id).orEmpty()))
            }
            DeepSeekWebSearch.chooseAuth(deepseekKey, endpoints)
        }.getOrDefault(SearchAuth.noKey())
    }

    private fun platformKeyword(query: String, platform: String): String {
        val stripped = when (platform) {
            "bilibili" -> query.replace(Regex("(?i)(b站|bilibili|哔哩哔哩|site:bilibili\\.com\\S*)"), "")
            "xiaohongshu" -> query.replace(Regex("(?i)(小红书|xhs|site:xiaohongshu\\.com\\S*)"), "")
            "zhihu" -> query.replace(Regex("(?i)(知乎|site:zhihu\\.com\\S*)"), "")
            "github" -> query.replace(Regex("(?i)(github|site:github\\.com\\S*)"), "")
            else -> query
        }
        return stripped.trim().ifBlank { query.trim() }
    }

    private fun baseResult(query: String, platform: String, provider: String, items: JSONArray): JSONObject =
        JSONObject()
            .put("query", query)
            .put("platform", platform)
            .put("provider", provider)
            .put("count", items.length())
            .put("items", items)

    private fun fallbackNote(reason: String, provider: String): String {
        val via = if (provider == "none") "备用网页检索没有结果" else "已改用 $provider"
        return when (reason) {
            "custom_provider" -> "当前模型供应商不是 DeepSeek，未调用 DeepSeek 搜索，$via。"
            "no_api_key" -> "没有可用的 DeepSeek 密钥，未调用 DeepSeek 搜索，$via。"
            else -> "DeepSeek 搜索没有成功，$via。"
        }
    }

    /** HTML 备用检索。B 站 / 小红书只走中文引擎；其余查询保持原来的中文优先、再 DuckDuckGo、再 Bing 国际。 */
    private fun defaultHtmlSearch(query: String, limit: Int, platform: String): Pair<String, JSONArray> {
        if (platform == "bilibili" || platform == "xiaohongshu") return searchChineseWeb(query, limit)
        return searchHtmlCascade(query, limit, platform)
    }

    private fun searchHtmlCascade(query: String, limit: Int, platform: String): Pair<String, JSONArray> {
        val hasCjk = Regex("[\\u4e00-\\u9fa5]").containsMatchIn(query)
        if (hasCjk || platform == "zhihu") {
            val chinese = searchChineseWeb(query, limit)
            if (chinese.second.length() > 0) return chinese
        }
        val ddgItems = runCatching { searchDuckDuckGo(query, limit) }.getOrDefault(JSONArray())
        if (ddgItems.length() > 0) return "duckduckgo" to ddgItems
        val bingItems = runCatching { searchBing(query, limit, cn = false) }.getOrDefault(JSONArray())
        return (if (bingItems.length() > 0) "bing" else "none") to bingItems
    }

    private fun detectPlatform(query: String, requested: String): String {
        val p = requested.trim().lowercase()
        if (p in setOf("bilibili", "xiaohongshu", "zhihu", "github")) return p
        val low = query.lowercase()
        return when {
            low.contains("小红书") || low.contains("xiaohongshu") || low.contains("xhs") -> "xiaohongshu"
            low.contains("b站") || low.contains("bilibili") || low.contains("哔哩哔哩") -> "bilibili"
            low.contains("知乎") || low.contains("zhihu") -> "zhihu"
            else -> "auto"
        }
    }

    /** DeepSeek Search 不可用时的中文 HTML 备用：Bing 中国优先，不够再补搜狗。 */
    private fun searchChineseWeb(query: String, limit: Int): Pair<String, JSONArray> {
        val cnBing = runCatching { searchBing(query, limit, cn = true) }.getOrDefault(JSONArray())
        if (cnBing.length() >= minOf(2, limit)) return "bing_cn" to cnBing
        val sogou = runCatching { searchSogou(query, limit) }.getOrDefault(JSONArray())
        if (cnBing.length() == 0 && sogou.length() > 0) return "sogou" to sogou
        if (cnBing.length() > 0 && sogou.length() > 0) {
            val merged = JSONArray()
            val seen = mutableSetOf<String>()
            for (arr in listOf(cnBing, sogou)) {
                for (i in 0 until arr.length()) {
                    if (merged.length() >= limit) break
                    val obj = arr.optJSONObject(i) ?: continue
                    val u = obj.optString("url")
                    if (seen.add(u)) merged.put(obj)
                }
            }
            return "bing_cn+sogou" to merged
        }
        return (if (cnBing.length() > 0) "bing_cn" else "none") to cnBing
    }

    private fun searchBilibiliNative(keyword: String, limit: Int, context: Context?): JSONArray {
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        val apiUrl = "https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=$encoded&page=1&page_size=$limit"
        val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", DESKTOP_UA)
            setRequestProperty("Referer", "https://search.bilibili.com/")
            setRequestProperty("Accept", "application/json, text/plain, */*")
            val savedCookie = context?.let { WhaleSiteVault.cookieForUrl(it, apiUrl) }.orEmpty()
            val buvid = "buvid3=${UUID.randomUUID().toString().uppercase()}infoc"
            setRequestProperty("Cookie", if (savedCookie.isNotBlank()) "$savedCookie; $buvid" else buvid)
        }
        val raw = try {
            if (conn.responseCode !in 200..299) return JSONArray()
            val (bytes, _) = readBoundedBytes(conn.inputStream, MAX_RESPONSE_BYTES)
            String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
        val root = JSONObject(raw)
        if (root.optInt("code", -1) != 0) return JSONArray()
        val list = root.optJSONObject("data")?.optJSONArray("result") ?: return JSONArray()
        val out = JSONArray()
        for (i in 0 until minOf(limit, list.length())) {
            val row = list.optJSONObject(i) ?: continue
            val bvid = row.optString("bvid").trim()
            val title = row.optString("title").replace(Regex("<[^>]+>"), "").trim()
            val author = row.optString("author").trim()
            val play = row.optLong("play", 0L)
            val duration = row.optString("duration").trim()
            val desc = row.optString("description").replace(Regex("\\s+"), " ").trim().take(120)
            if (bvid.isNotEmpty() && title.isNotEmpty()) {
                val url = "https://www.bilibili.com/video/$bvid"
                val snippet = "UP主：$author · 播放：$play · 时长：$duration${if (desc.isNotEmpty()) " · $desc" else ""}"
                out.put(
                    JSONObject()
                        .put("title", title)
                        .put("url", url)
                        .put("bvid", bvid)
                        .put("author", author)
                        .put("play", play)
                        .put("duration", duration)
                        .put("snippet", snippet.take(260)),
                )
            }
        }
        return out
    }

    private fun searchSogou(query: String, limit: Int): JSONArray {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val html = fetchRawHtml("https://www.sogou.com/web?query=$encoded")
        if (html.isBlank()) return JSONArray()
        val doc = Jsoup.parse(html)
        val results = doc.select("div.vrwrap, div.rb")
        val items = JSONArray()
        for (el in results) {
            if (items.length() >= limit) break
            val a = el.selectFirst("h3 a") ?: continue
            var href = a.attr("href").trim()
            if (href.startsWith("/")) href = "https://www.sogou.com$href"
            val title = a.text().trim()
            val snippet = el.selectFirst(".str-text-info, .text-layout, p")?.text()?.trim().orEmpty()
            if (title.isNotEmpty() && href.startsWith("http")) {
                items.put(JSONObject().put("title", title).put("url", href).put("snippet", snippet.take(260)))
            }
        }
        return items
    }

    private fun searchDuckDuckGo(query: String, limit: Int): JSONArray {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val html = fetchRawHtml("https://html.duckduckgo.com/html/?q=$encoded")
        if (html.isBlank()) return JSONArray()
        val doc = Jsoup.parse(html)
        val links = doc.select("a.result__a")
        val snips = doc.select(".result__snippet")
        val items = JSONArray()
        for (i in 0 until minOf(limit, links.size)) {
            val link = links[i]
            val rawHref = link.attr("href").trim()
            val uddg = Regex("""[?&]uddg=([^&]+)""").find(rawHref)?.groupValues?.get(1)
            val href = when {
                uddg != null -> runCatching { URLDecoder.decode(uddg, "UTF-8") }.getOrDefault(rawHref)
                rawHref.startsWith("//") -> "https:$rawHref"
                else -> rawHref
            }
            val title = link.text().trim()
            val snippet = snips.getOrNull(i)?.text()?.trim().orEmpty()
            if (title.isNotEmpty() && href.startsWith("http")) {
                items.put(JSONObject().put("title", title).put("url", href).put("snippet", snippet.take(260)))
            }
        }
        return items
    }

    private fun searchBing(query: String, limit: Int, cn: Boolean = true): JSONArray {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val host = if (cn) "https://cn.bing.com" else "https://www.bing.com"
        val html = fetchRawHtml("$host/search?q=$encoded&setlang=zh-Hans&mkt=zh-CN")
        if (html.isBlank()) return JSONArray()
        val doc = Jsoup.parse(html)
        val results = doc.select("li.b_algo")
        val items = JSONArray()
        for (el in results) {
            if (items.length() >= limit) break
            val a = el.selectFirst("h2 a") ?: continue
            val href = a.attr("href").trim()
            val title = a.text().trim()
            val snippet = el.selectFirst(".b_caption p, p")?.text()?.trim().orEmpty()
            if (title.isNotEmpty() && href.startsWith("http")) {
                items.put(JSONObject().put("title", title).put("url", href).put("snippet", snippet.take(260)))
            }
        }
        return items
    }

    private fun fetchRawHtml(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", DESKTOP_UA)
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        }
        return try {
            if (conn.responseCode !in 200..299) return ""
            val (bytes, _) = readBoundedBytes(conn.inputStream, MAX_RESPONSE_BYTES)
            String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun extractReadableText(rawHtml: String, maxChars: Int): Pair<String, String> {
        if (rawHtml.isBlank()) return "" to ""
        return runCatching {
            val article = WhaleReadabilityExtractor.extractToMarkdown(rawHtml, maxChars)
            article.title to article.markdown
        }.getOrElse {
            "" to rawHtml.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(maxChars)
        }
    }

    private fun readBoundedBytes(input: java.io.InputStream, maxBytes: Int): Pair<ByteArray, Boolean> {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        var truncated = false
        input.use { stream ->
            while (true) {
                val read = stream.read(buf)
                if (read <= 0) break
                val allowed = (maxBytes - total).coerceAtLeast(0)
                if (read > allowed) {
                    if (allowed > 0) out.write(buf, 0, allowed)
                    truncated = true
                    break
                }
                out.write(buf, 0, read)
                total += read
            }
        }
        return out.toByteArray() to truncated
    }

    /**
     * 搜图与以图搜图：
     * 1. 若传入本地图片路径 imagePath，尝试上传至百度识图接口获取以图搜图结果页；
     * 2. 同时基于关键词通过 Bing / 百度图片接口抓取高清图片直链、标题与来源页，支持搜图、找同款、找配图。
     */
    fun searchImages(query: String = "", imagePath: String = "", limit: Int = 6): JSONObject {
        val cleanQ = query.trim()
        val cap = limit.coerceIn(1, 10)
        val out = JSONObject().put("query", cleanQ)
        var reverseUrl = ""
        if (imagePath.isNotBlank()) {
            val f = java.io.File(imagePath)
            if (f.isFile && f.length() in 1L..(8L * 1024 * 1024)) {
                reverseUrl = runCatching { uploadBaiduReverseImage(f) }.getOrDefault("")
                if (reverseUrl.isNotBlank()) out.put("reverseSearchUrl", reverseUrl)
            }
        }
        val items = JSONArray()
        val seen = HashSet<String>()
        if (cleanQ.isNotEmpty()) {
            // Engine 1: Bing Images async HTML (clean murl/purl/t JSON attributes)
            runCatching {
                val enc = java.net.URLEncoder.encode(cleanQ, "UTF-8")
                val html = fetchRawHtml("https://cn.bing.com/images/async?q=$enc&first=1&count=${cap + 4}&mmasync=1")
                if (html.isNotBlank()) {
                    val doc = Jsoup.parse(html)
                    for (a in doc.select("a.iusc")) {
                        val mJson = a.attr("m").takeIf(String::isNotBlank) ?: continue
                        val mObj = runCatching { JSONObject(mJson) }.getOrNull() ?: continue
                        val imgUrl = mObj.optString("murl").trim()
                        if (imgUrl.startsWith("http") && seen.add(imgUrl)) {
                            items.put(
                                JSONObject()
                                    .put("title", mObj.optString("t").trim().take(80))
                                    .put("imageUrl", imgUrl)
                                    .put("sourceUrl", mObj.optString("purl").trim())
                                    .put("engine", "bing_images"),
                            )
                            if (items.length() >= cap) break
                        }
                    }
                }
            }
            // Engine 2: Baidu Images JSON fallback if Bing returned fewer than requested
            if (items.length() < cap) {
                runCatching {
                    val enc = java.net.URLEncoder.encode(cleanQ, "UTF-8")
                    val raw = fetchRawHtml("https://image.baidu.com/search/acjson?tn=resultjson_com&ipn=rj&word=$enc&pn=0&rn=${cap + 4}")
                    if (raw.isNotBlank()) {
                        val data = JSONObject(raw).optJSONArray("data")
                        if (data != null) {
                            for (i in 0 until data.length()) {
                                val row = data.optJSONObject(i) ?: continue
                                val imgUrl = row.optString("hoverURL").ifBlank { row.optString("thumbURL") }.trim()
                                if (imgUrl.startsWith("http") && seen.add(imgUrl)) {
                                    val title = Jsoup.parse(row.optString("fromPageTitleEnc").ifBlank { row.optString("fromPageTitle") }).text().take(80)
                                    items.put(
                                        JSONObject()
                                            .put("title", title)
                                            .put("imageUrl", imgUrl)
                                            .put("sourceUrl", row.optString("replaceUrl").trim())
                                            .put("engine", "baidu_images"),
                                    )
                                    if (items.length() >= cap) break
                                }
                            }
                        }
                    }
                }
            }
        }
        out.put("ok", items.length() > 0 || reverseUrl.isNotBlank())
        out.put("count", items.length())
        out.put("images", items)
        return out
    }

    private fun uploadBaiduReverseImage(file: java.io.File): String {
        val boundary = "----WhaleBoundary${System.currentTimeMillis()}"
        val conn = (URL("https://graph.baidu.com/upload?from=pc").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", DESKTOP_UA)
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        return try {
            conn.outputStream.use { os ->
                os.write("--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"query.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray())
                file.inputStream().use { it.copyTo(os) }
                os.write("\r\n--$boundary--\r\n".toByteArray())
                os.flush()
            }
            if (conn.responseCode !in 200..299) return ""
            val (bytes, _) = readBoundedBytes(conn.inputStream, 128 * 1024)
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            json.optJSONObject("data")?.optString("url").orEmpty()
        } finally {
            conn.disconnect()
        }
    }
}
