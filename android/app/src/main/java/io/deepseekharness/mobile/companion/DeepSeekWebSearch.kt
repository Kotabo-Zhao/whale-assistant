package io.deepseekharness.mobile.companion

import io.deepseekharness.mobile.runtime.ModelProvider
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * DeepSeek 官方 Search API（给本机 Agent 自己执行的 `whale_web_search` 用）。
 *
 * 对话里的服务端工具 `deepseek_web_search` 不在这里调用：本应用自己跑工具循环，
 * 因此走原始 Search API，而不是让模型在服务端搜完再回传。
 *
 * 文档：https://api-docs.deepseek.com/zh-cn/guides/search/
 */
internal object DeepSeekWebSearch {
    const val ENDPOINT = "https://api.deepseek.com/v1/tools/search"
    const val PROVIDER = "deepseek_search"
    const val MAX_QUERY_CHARS = 128
    const val MAX_CHUNKS = 3

    /**
     * 与 [WhaleNativeAgentEngine] 选择聊天端点的顺序一致。
     * 只有排在第一位且带密钥的端点才是「当前对话正在用的供应商」。
     */
    val builtinChatHosts: List<Pair<ModelProvider, String>> = listOf(
        ModelProvider.DEEPSEEK to "api.deepseek.com",
        ModelProvider.OPENAI to "api.openai.com",
        ModelProvider.OPENROUTER to "openrouter.ai",
        ModelProvider.XAI to "api.x.ai",
        ModelProvider.GROQ to "api.groq.com",
        ModelProvider.MISTRAL to "api.mistral.ai",
    )

    fun isHeaderSafeKey(key: String): Boolean {
        val trimmed = key.trim()
        if (trimmed.isEmpty() || trimmed.length > 200) return false
        return trimmed.all { it.code in 0x21..0x7E }
    }

    fun isDeepSeekApiHost(host: String?): Boolean {
        val normalized = host?.trim()?.trimEnd('.')?.lowercase().orEmpty()
        return normalized == "api.deepseek.com"
    }

    /**
     * 决定这次搜索该不该打 DeepSeek。
     *
     * - 官方 DeepSeek 密钥可用，且当前聊天端点不是「非 DeepSeek 的自定义供应商」→ 用官方密钥；
     * - 没有官方密钥，但当前自定义供应商的主机就是 api.deepseek.com → 用那把正在跑对话的密钥；
     * - 当前是非 DeepSeek 自定义供应商 → 不要把对方的密钥拿去打 DeepSeek；
     * - 其余没有可用密钥的情况（含只配置了 OpenAI 等内置供应商）→ 走 HTML 备用检索。
     */
    fun chooseAuth(deepseekApiKey: String, endpoints: List<ChatEndpointFact>): SearchAuth {
        val active = endpoints.firstOrNull { isHeaderSafeKey(it.apiKey) }
        val official = deepseekApiKey.trim()
        if (isHeaderSafeKey(official)) {
            if (active != null && active.isCustom && !isDeepSeekApiHost(active.host)) {
                return SearchAuth.customProvider()
            }
            return SearchAuth.deepseek(official)
        }
        if (active != null && active.isCustom && isDeepSeekApiHost(active.host)) {
            return SearchAuth.deepseek(active.apiKey.trim())
        }
        if (active != null && active.isCustom) return SearchAuth.customProvider()
        return SearchAuth.noKey()
    }

    fun isValidQuery(query: String): Boolean {
        if (query.isBlank()) return false
        val points = query.codePointCount(0, query.length)
        return points in 1..MAX_QUERY_CHARS
    }

    /** 把超长搜索词切成若干段，每段不超过 [maxCodePoints] 个 Unicode 码位，尽量在空白处断开。 */
    fun splitToCodePointBudget(text: String, maxCodePoints: Int, maxPieces: Int = MAX_CHUNKS): List<String> {
        require(maxCodePoints in 1..MAX_QUERY_CHARS)
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.codePointCount(0, trimmed.length) <= maxCodePoints) return listOf(trimmed)
        val pieces = ArrayList<String>(maxPieces)
        var rest = trimmed
        var guard = 0
        while (rest.isNotEmpty() && pieces.size < maxPieces && guard++ < maxPieces + 2) {
            if (rest.codePointCount(0, rest.length) <= maxCodePoints) {
                pieces.add(rest)
                break
            }
            val windowEnd = rest.offsetByCodePoints(0, maxCodePoints)
            val window = rest.substring(0, windowEnd)
            val breakAt = maxOf(window.lastIndexOf(' '), window.lastIndexOf('\n'), window.lastIndexOf('\t'))
            val cut = if (breakAt > 0) breakAt else windowEnd
            val chunk = rest.substring(0, cut).trim()
            val nextStart = if (cut < rest.length && rest[cut].isWhitespace()) cut + 1 else cut
            if (nextStart <= 0) break
            rest = rest.substring(nextStart).trimStart()
            if (chunk.isNotEmpty() && chunk.codePointCount(0, chunk.length) <= maxCodePoints) pieces.add(chunk)
        }
        return pieces
    }

    fun truncateCodePoints(text: String, maxCodePoints: Int): String {
        if (text.codePointCount(0, text.length) <= maxCodePoints) return text
        return text.substring(0, text.offsetByCodePoints(0, maxCodePoints))
    }

    /**
     * 生成实际发给 Search API 的 query。
     * [site] 非空时每段都带上 `site:`，避免把操作符从关键词中间切断。
     */
    fun queriesFor(keyword: String, site: String?): List<String> {
        val body = keyword.trim()
        if (body.isEmpty()) return emptyList()
        val prefix = site?.trim()?.takeIf { it.isNotEmpty() }?.let { "site:$it " }.orEmpty()
        val prefixPoints = prefix.codePointCount(0, prefix.length)
        if (prefixPoints >= MAX_QUERY_CHARS) {
            return splitToCodePointBudget((prefix + body).trim(), MAX_QUERY_CHARS).filter(::isValidQuery)
        }
        val budget = MAX_QUERY_CHARS - prefixPoints
        return splitToCodePointBudget(body, budget).map { (prefix + it).trim() }.filter(::isValidQuery)
    }

    /** 改写或拆分之后，把工具收到的原始搜索词（截到 128 码位）作为 ori_question。 */
    fun oriQuestion(original: String, sentQuery: String): String? {
        val trimmed = original.trim()
        if (trimmed.isEmpty() || trimmed == sentQuery) return null
        val clipped = truncateCodePoints(trimmed, MAX_QUERY_CHARS).trim()
        if (!isValidQuery(clipped) || clipped == sentQuery) return null
        return clipped
    }

    fun requestBody(query: String, count: Int, ori: String?): String {
        require(isValidQuery(query)) { "搜索词长度不合法" }
        val safeCount = count.coerceIn(1, 50)
        val json = JSONObject().put("query", query).put("count", safeCount)
        if (ori != null && isValidQuery(ori)) json.put("ori_question", ori)
        return json.toString()
    }

    fun parseResults(body: String, limit: Int): JSONArray {
        val results = JSONObject(body).optJSONArray("results") ?: throw IllegalStateException("missing results")
        val out = JSONArray()
        val cap = limit.coerceIn(1, 50)
        for (i in 0 until results.length()) {
            if (out.length() >= cap) break
            val row = results.optJSONObject(i) ?: continue
            mapResult(row)?.let { out.put(it) }
        }
        return out
    }

    private fun mapResult(row: JSONObject): JSONObject? {
        val url = jsonText(row, "url")
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val title = jsonText(row, "title").ifBlank { jsonText(row, "site_name") }.ifBlank { url }
        val snippetRaw = jsonText(row, "snippet")
        val summaryRaw = jsonText(row, "summary")
        val snippet = (snippetRaw.ifBlank { summaryRaw }).take(260)
        val item = JSONObject().put("title", title).put("url", url)
        if (snippet.isNotEmpty()) item.put("snippet", snippet)
        if (summaryRaw.isNotEmpty()) item.put("summary", summaryRaw.take(800))
        val siteName = jsonText(row, "site_name")
        if (siteName.isNotEmpty()) item.put("site_name", siteName)
        val date = jsonText(row, "date")
        if (date.isNotEmpty()) item.put("date", date)
        if (row.has("authority") && !row.isNull("authority")) {
            val authority = row.optInt("authority", -1)
            if (authority >= 0) item.put("authority", authority)
        }
        if (row.has("rerank_score") && !row.isNull("rerank_score")) {
            item.put("rerank_score", row.optDouble("rerank_score"))
        }
        return item
    }

    private fun jsonText(row: JSONObject, key: String): String {
        if (!row.has(key) || row.isNull(key)) return ""
        return row.optString(key).trim()
    }
}

/** 一次搜索该用哪把密钥。toString 不包含密钥。 */
internal class SearchAuth internal constructor(
    val apiKey: String,
    val mode: Mode,
) {
    enum class Mode { DEEPSEEK, NO_KEY, CUSTOM_PROVIDER }

    val fallbackReason: String
        get() = when (mode) {
            Mode.NO_KEY -> "no_api_key"
            Mode.CUSTOM_PROVIDER -> "custom_provider"
            Mode.DEEPSEEK -> "api_error"
        }

    override fun toString(): String = "SearchAuth(mode=$mode)"

    companion object {
        fun deepseek(apiKey: String): SearchAuth = SearchAuth(apiKey, Mode.DEEPSEEK)
        fun noKey(): SearchAuth = SearchAuth("", Mode.NO_KEY)
        fun customProvider(): SearchAuth = SearchAuth("", Mode.CUSTOM_PROVIDER)
    }
}

/** 聊天端点的主机与密钥。toString 不包含密钥。 */
internal class ChatEndpointFact(
    val host: String,
    val isCustom: Boolean,
    val apiKey: String,
) {
    override fun toString(): String = "ChatEndpointFact(host=$host,isCustom=$isCustom,hasKey=${apiKey.isNotBlank()})"
}

internal fun interface DeepSeekSearchTransport {
    fun exchange(apiKey: String, body: String): DeepSeekSearchResponse
}

internal class DeepSeekSearchResponse(val status: Int, val body: String)

internal class DeepSeekSearchClient(
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : DeepSeekSearchTransport {
    override fun exchange(apiKey: String, body: String): DeepSeekSearchResponse {
        require(DeepSeekWebSearch.isHeaderSafeKey(apiKey))
        val url = URL(DeepSeekWebSearch.ENDPOINT)
        val connection = openConnection(url)
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("Authorization", "Bearer $apiKey")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status != 200) return DeepSeekSearchResponse(status, "")
            val text = connection.inputStream.use { input ->
                val (bytes, _) = readBounded(input, MAX_RESPONSE_BYTES)
                String(bytes, Charsets.UTF_8)
            }
            return DeepSeekSearchResponse(status, text)
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): Pair<ByteArray, Boolean> {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        var truncated = false
        while (true) {
            val read = input.read(buf)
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
        return out.toByteArray() to truncated
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 15_000
        const val MAX_RESPONSE_BYTES = 256 * 1024
    }
}
