package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Whale 原生 MCP（Model Context Protocol）客户端与服务器注册表。
 *
 * 完整支持标准 Streamable HTTP / JSON-RPC 2.0 MCP 协议：
 * - initialize 握手 + Mcp-Session-Id 会话保持 + JSON / SSE（text/event-stream）双格式响应解析；
 * - tools/list 自动发现远端工具清单并缓存；
 * - tools/call 直调远端工具并解包 text/image/resource 返回；
 * - 自动将已启用 MCP 服务器的工具动态映射为 mcp__<serverId>__<toolName> 注入 Agent 工具列表。
 */
internal object WhaleMcpManager {
    private const val PREFS_NAME = "whale_mcp_servers_v1"
    private const val KEY_SERVERS = "servers"
    private const val MAX_SERVERS = 16
    private const val MAX_DYNAMIC_TOOLS = 64
    private const val MAX_RPC_BODY_BYTES = 2 * 1024 * 1024
    private val rpcId = AtomicInteger(1)
    private val sessionCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun sanitizeId(raw: String): String = raw.trim().lowercase()
        .replace(Regex("[^a-z0-9_]+"), "_")
        .trim('_')
        .take(28)
        .ifEmpty { "mcp_${System.currentTimeMillis() % 10000}" }

    fun validateUrl(rawUrl: String): String {
        val url = rawUrl.trim()
        val parsed = URL(url)
        val scheme = parsed.protocol.lowercase()
        val host = parsed.host.lowercase()
        val isLocal = host == "127.0.0.1" || host == "localhost" || host.startsWith("192.168.") || host.startsWith("10.")
        require(scheme == "https" || (scheme == "http" && isLocal)) {
            "MCP 地址必须为 https://（本机或局域网 127.0.0.1 / 192.168.x.x 允许 http://）"
        }
        return url
    }

    /** 解析 JSON-RPC 2.0 响应体（兼容 application/json 与 text/event-stream SSE 帧）。 */
    fun parseRpcBody(rawBody: String, expectedId: Int? = null): JSONObject {
        val trimmed = rawBody.trim()
        if (trimmed.startsWith("{")) return JSONObject(trimmed)
        val candidates = ArrayList<JSONObject>()
        val eventData = StringBuilder()
        fun flushEvent() {
            val payload = eventData.toString().trim()
            eventData.setLength(0)
            if (payload.startsWith("{")) {
                runCatching { JSONObject(payload) }.getOrNull()?.let { candidates.add(it) }
            }
        }
        for (line in trimmed.lines()) {
            val clean = line.trimEnd('\r')
            if (clean.isBlank()) {
                flushEvent()
            } else if (clean.startsWith("data:")) {
                if (eventData.isNotEmpty()) eventData.append('\n')
                eventData.append(clean.removePrefix("data:").trimStart())
            }
        }
        flushEvent()
        if (expectedId != null) {
            candidates.lastOrNull { it.has("id") && it.optInt("id", Int.MIN_VALUE) == expectedId }?.let { return it }
        }
        candidates.lastOrNull { it.has("result") || it.has("error") }?.let { return it }
        return candidates.lastOrNull() ?: throw IllegalStateException("MCP 返回了无法解析的响应：${trimmed.take(200)}")
    }

    private fun loadServers(context: Context): JSONArray {
        val raw = prefs(context).getString(KEY_SERVERS, null) ?: return JSONArray()
        return runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
    }

    private fun saveServers(context: Context, arr: JSONArray) {
        prefs(context).edit().putString(KEY_SERVERS, arr.toString()).apply()
    }

    private data class RpcResponse(val json: JSONObject, val sessionId: String?)

    private fun postRpc(
        url: String,
        authHeader: String,
        sessionId: String?,
        method: String,
        params: JSONObject,
        isNotification: Boolean = false,
    ): RpcResponse {
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", method)
            .put("params", params)
        val reqId = if (!isNotification) rpcId.getAndIncrement() else null
        if (reqId != null) body.put("id", reqId)

        val reqBuilder = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", "2024-11-05")
            .header("User-Agent", "WhaleAssistant/0.5 (Android Native MCP OkHttp Client)")
        if (authHeader.isNotBlank()) reqBuilder.header("Authorization", authHeader)
        if (!sessionId.isNullOrBlank()) reqBuilder.header("Mcp-Session-Id", sessionId)

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val code = resp.code
            val newSession = resp.header("Mcp-Session-Id")?.takeIf(String::isNotBlank) ?: sessionId
            val text = resp.body?.let { rb ->
                val raw = rb.byteStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_RPC_BODY_BYTES) {
                            throw IllegalStateException("MCP 响应体超过上限（2MB）")
                        }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                String(raw, Charsets.UTF_8)
            }.orEmpty()
            if (isNotification) return RpcResponse(JSONObject(), newSession)
            if (code !in 200..299) {
                throw IllegalStateException("MCP HTTP $code：${text.take(240)}")
            }
            val parsed = parseRpcBody(text, expectedId = reqId)
            parsed.optJSONObject("error")?.let { err ->
                throw IllegalStateException("MCP 错误 ${err.optInt("code")}: ${err.optString("message")}")
            }
            return RpcResponse(parsed, newSession)
        }
    }

    private fun initializeSession(url: String, authHeader: String): String? {
        val res = postRpc(
            url = url,
            authHeader = authHeader,
            sessionId = null,
            method = "initialize",
            params = JSONObject()
                .put("protocolVersion", "2024-11-05")
                .put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "whale-assistant").put("version", "0.4.0")),
        )
        runCatching {
            postRpc(url, authHeader, res.sessionId, "notifications/initialized", JSONObject(), isNotification = true)
        }
        return res.sessionId
    }

    private fun fetchTools(url: String, authHeader: String): JSONArray {
        val cacheKey = "$url|$authHeader"
        val cachedSession = sessionCache[cacheKey]
        val sessionId = cachedSession ?: runCatching { initializeSession(url, authHeader) }.getOrNull()?.also { sid ->
            sessionCache[cacheKey] = sid
        }
        val res = try {
            postRpc(url, authHeader, sessionId, "tools/list", JSONObject())
        } catch (err: Throwable) {
            if (cachedSession != null) {
                sessionCache.remove(cacheKey)
                val freshSession = runCatching { initializeSession(url, authHeader) }.getOrNull()?.also { sid ->
                    sessionCache[cacheKey] = sid
                }
                postRpc(url, authHeader, freshSession, "tools/list", JSONObject())
            } else {
                throw err
            }
        }
        res.sessionId?.takeIf(String::isNotBlank)?.let { sessionCache[cacheKey] = it }
        return res.json.optJSONObject("result")?.optJSONArray("tools") ?: JSONArray()
    }

    private fun pythonMcpDir(context: Context): java.io.File =
        java.io.File(java.io.File(context.applicationContext.filesDir, "whale-projects"), "mcp-servers").apply { mkdirs() }

    private fun discoverPythonMcpTools(context: Context, serverId: String): JSONArray {
        val dir = pythonMcpDir(context)
        val probe = """
import json, importlib, sys
if ${JSONObject.quote(dir.absolutePath)} not in sys.path:
    sys.path.insert(0, ${JSONObject.quote(dir.absolutePath)})
mod = importlib.import_module(${JSONObject.quote(serverId)})
importlib.reload(mod)
tools = getattr(mod, "TOOLS", [])
print("__WHALE_MCP_TOOLS__" + json.dumps(tools, ensure_ascii=False))
""".trimIndent()
        val res = WhaleCodeRunner.runPython(context = context, projectDir = dir, code = probe, timeoutSec = 15L)
        val stdout = res.optString("stdout", "")
        val marker = "__WHALE_MCP_TOOLS__"
        val idx = stdout.indexOf(marker)
        if (idx >= 0) {
            val line = stdout.substring(idx + marker.length).lineSequence().firstOrNull().orEmpty().trim()
            val parsed = runCatching { JSONArray(line) }.getOrNull()
            if (parsed != null) return parsed
        }
        val err = res.optString("error").ifBlank { res.optString("stderr") }.take(240)
        throw IllegalStateException("本地 Python MCP 工具清单加载失败（请确保脚本定义了 TOOLS 列表与 call_tool(name, args) 函数）：$err")
    }

    private fun callPythonMcpTool(context: Context, serverId: String, toolName: String, arguments: JSONObject): JSONObject {
        val dir = pythonMcpDir(context)
        val runner = """
import json, importlib, sys
if ${JSONObject.quote(dir.absolutePath)} not in sys.path:
    sys.path.insert(0, ${JSONObject.quote(dir.absolutePath)})
mod = importlib.import_module(${JSONObject.quote(serverId)})
importlib.reload(mod)
fn = getattr(mod, "call_tool", None)
if fn is None:
    raise RuntimeError("Python MCP 模块缺少 call_tool(name, args) 函数")
res = fn(${JSONObject.quote(toolName)}, json.loads(${JSONObject.quote(arguments.toString())}))
print("__WHALE_MCP_RES__" + json.dumps(res, ensure_ascii=False, default=str))
""".trimIndent()
        val exec = WhaleCodeRunner.runPython(context = context, projectDir = dir, code = runner, timeoutSec = 45L)
        val ok = exec.optBoolean("ok", false)
        val stdout = exec.optString("stdout", "")
        val marker = "__WHALE_MCP_RES__"
        val idx = stdout.indexOf(marker)
        val output = if (idx >= 0) {
            stdout.substring(idx + marker.length).trim().take(10_000)
        } else {
            exec.optString("error").ifBlank { exec.optString("stderr").ifBlank { stdout } }.take(10_000)
        }
        return JSONObject()
            .put("ok", ok)
            .put("server", serverId)
            .put("transport", "python_inproc")
            .put("tool", toolName)
            .put("output", output)
    }

    fun addOrUpdateServer(
        context: Context,
        id: String,
        name: String,
        rawUrl: String,
        authHeader: String = "",
        pythonCode: String = "",
    ): JSONObject {
        val trimmedUrl = rawUrl.trim()
        if (trimmedUrl.startsWith("python://", ignoreCase = true) || pythonCode.isNotBlank()) {
            val slugSource = id.ifBlank { trimmedUrl.removePrefix("python://").removePrefix("PYTHON://").ifBlank { name } }
            val rawPyId = sanitizeId(slugSource).replace("-", "_").ifBlank { "py_mcp" }
            val cleanId = if (rawPyId.first().isDigit()) "mcp_$rawPyId" else rawPyId
            val cleanName = name.trim().ifEmpty { cleanId }.take(48)
            val scriptFile = java.io.File(pythonMcpDir(context), "$cleanId.py")
            if (pythonCode.isNotBlank()) {
                scriptFile.writeText(pythonCode, Charsets.UTF_8)
            }
            require(scriptFile.isFile) { "未找到本地 Python MCP 脚本 ${scriptFile.name}，请传入 code 参数写入 Python MCP 模块代码。" }
            val discovered = discoverPythonMcpTools(context, cleanId)
            val servers = loadServers(context)
            val next = JSONArray()
            var replaced = false
            val entry = JSONObject()
                .put("id", cleanId)
                .put("name", cleanName)
                .put("url", "python://$cleanId")
                .put("transport", "python_inproc")
                .put("authHeader", "")
                .put("enabled", true)
                .put("tools", discovered)
                .put("updatedAt", System.currentTimeMillis())
            for (i in 0 until servers.length()) {
                val s = servers.optJSONObject(i) ?: continue
                if (s.optString("id") == cleanId) { next.put(entry); replaced = true } else next.put(s)
            }
            if (!replaced) {
                require(next.length() < MAX_SERVERS) { "MCP 服务器数量达到上限（$MAX_SERVERS）" }
                next.put(entry)
            }
            saveServers(context, next)
            val toolNames = JSONArray()
            for (i in 0 until discovered.length()) {
                discovered.optJSONObject(i)?.optString("name")?.takeIf(String::isNotBlank)?.let(toolNames::put)
            }
            return JSONObject()
                .put("ok", true)
                .put("id", cleanId)
                .put("name", cleanName)
                .put("url", "python://$cleanId")
                .put("transport", "python_inproc")
                .put("toolCount", discovered.length())
                .put("tools", toolNames)
        }
        val url = validateUrl(rawUrl)
        val cleanId = sanitizeId(id.ifBlank { name.ifBlank { URL(url).host } })
        val cleanName = name.trim().ifEmpty { cleanId }.take(48)
        val discovered = fetchTools(url, authHeader.trim())
        val servers = loadServers(context)
        val next = JSONArray()
        var replaced = false
        val entry = JSONObject()
            .put("id", cleanId)
            .put("name", cleanName)
            .put("url", url)
            .put("authHeader", authHeader.trim())
            .put("enabled", true)
            .put("tools", discovered)
            .put("updatedAt", System.currentTimeMillis())
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            if (s.optString("id") == cleanId) {
                next.put(entry)
                replaced = true
            } else {
                next.put(s)
            }
        }
        if (!replaced) {
            require(next.length() < MAX_SERVERS) { "MCP 服务器数量达到上限（$MAX_SERVERS）" }
            next.put(entry)
        }
        saveServers(context, next)
        val toolNames = JSONArray()
        for (i in 0 until discovered.length()) {
            discovered.optJSONObject(i)?.optString("name")?.takeIf(String::isNotBlank)?.let(toolNames::put)
        }
        return JSONObject()
            .put("ok", true)
            .put("id", cleanId)
            .put("name", cleanName)
            .put("url", url)
            .put("toolCount", discovered.length())
            .put("tools", toolNames)
    }

    fun refreshServer(context: Context, id: String): JSONObject {
        val servers = loadServers(context)
        val targetId = sanitizeId(id)
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            if (s.optString("id") == targetId || s.optString("name").equals(id.trim(), ignoreCase = true)) {
                val sUrl = s.getString("url")
                val discovered = if (s.optString("transport") == "python_inproc" || sUrl.startsWith("python://")) {
                    discoverPythonMcpTools(context, s.getString("id"))
                } else {
                    fetchTools(sUrl, s.optString("authHeader"))
                }
                s.put("tools", discovered).put("updatedAt", System.currentTimeMillis())
                saveServers(context, servers)
                return JSONObject().put("ok", true).put("id", s.getString("id")).put("toolCount", discovered.length())
            }
        }
        throw IllegalArgumentException("未找到 MCP 服务器：$id")
    }

    fun setEnabled(context: Context, id: String, enabled: Boolean): JSONObject {
        val servers = loadServers(context)
        val targetId = sanitizeId(id)
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            if (s.optString("id") == targetId || s.optString("name").equals(id.trim(), ignoreCase = true)) {
                s.put("enabled", enabled)
                saveServers(context, servers)
                return JSONObject().put("ok", true).put("id", s.getString("id")).put("enabled", enabled)
            }
        }
        throw IllegalArgumentException("未找到 MCP 服务器：$id")
    }

    fun removeServer(context: Context, id: String): JSONObject {
        val servers = loadServers(context)
        val targetId = sanitizeId(id)
        val next = JSONArray()
        var removed = false
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            if (s.optString("id") == targetId || s.optString("name").equals(id.trim(), ignoreCase = true)) {
                removed = true
            } else {
                next.put(s)
            }
        }
        saveServers(context, next)
        return JSONObject().put("removed", removed).put("id", targetId)
    }

    fun listServers(context: Context): JSONArray {
        val servers = loadServers(context)
        val out = JSONArray()
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            val tools = s.optJSONArray("tools") ?: JSONArray()
            val names = JSONArray()
            for (j in 0 until tools.length()) {
                tools.optJSONObject(j)?.optString("name")?.takeIf(String::isNotBlank)?.let(names::put)
            }
            out.put(
                JSONObject()
                    .put("id", s.optString("id"))
                    .put("name", s.optString("name"))
                    .put("url", s.optString("url"))
                    .put("enabled", s.optBoolean("enabled", true))
                    .put("toolCount", tools.length())
                    .put("tools", names),
            )
        }
        return out
    }

    fun listResources(context: Context, serverId: String): JSONObject {
        val target = findServer(context, serverId)
        val url = target.getString("url")
        if (target.optString("transport") == "python_inproc" || url.startsWith("python://")) {
            return JSONObject().put("ok", true).put("server", target.getString("id")).put("resources", JSONArray())
        }
        val auth = target.optString("authHeader")
        val res = postWithSessionRetry(url, auth, "resources/list", JSONObject())
        val resources = res.json.optJSONObject("result")?.optJSONArray("resources") ?: JSONArray()
        return JSONObject()
            .put("ok", true)
            .put("server", target.getString("id"))
            .put("count", resources.length())
            .put("resources", resources)
    }

    fun readResource(context: Context, serverId: String, uri: String): JSONObject {
        val cleanUri = uri.trim()
        require(cleanUri.isNotEmpty()) { "读取 MCP 资源需要提供 uri" }
        val target = findServer(context, serverId)
        val url = target.getString("url")
        if (target.optString("transport") == "python_inproc" || url.startsWith("python://")) {
            throw IllegalArgumentException("本地 Python MCP 暂不支持 resources/read：$cleanUri")
        }
        val auth = target.optString("authHeader")
        val res = postWithSessionRetry(url, auth, "resources/read", JSONObject().put("uri", cleanUri))
        val contents = res.json.optJSONObject("result")?.optJSONArray("contents") ?: JSONArray()
        val textParts = mutableListOf<String>()
        for (i in 0 until contents.length()) {
            val item = contents.optJSONObject(i) ?: continue
            val txt = item.optString("text", "")
            if (txt.isNotBlank()) textParts.add(txt)
            else if (item.has("blob")) textParts.add("[binary blob mime=${item.optString("mimeType", "application/octet-stream")}]")
        }
        return JSONObject()
            .put("ok", true)
            .put("server", target.getString("id"))
            .put("uri", cleanUri)
            .put("content", textParts.joinToString("\n").take(12_000))
    }

    private fun findServer(context: Context, serverId: String): JSONObject {
        val servers = loadServers(context)
        val targetId = sanitizeId(serverId)
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            if (s.optString("id") == targetId || s.optString("name").equals(serverId.trim(), ignoreCase = true)) {
                return s
            }
        }
        throw IllegalArgumentException("未找到 MCP 服务器：$serverId")
    }

    private fun postWithSessionRetry(url: String, auth: String, method: String, params: JSONObject): RpcResponse {
        val cacheKey = "$url|$auth"
        val cachedSession = sessionCache[cacheKey]
        val sessionId = cachedSession ?: runCatching { initializeSession(url, auth) }.getOrNull()?.also { sid ->
            sessionCache[cacheKey] = sid
        }
        val res = try {
            postRpc(url = url, authHeader = auth, sessionId = sessionId, method = method, params = params)
        } catch (err: Throwable) {
            if (cachedSession != null) {
                sessionCache.remove(cacheKey)
                val freshSession = runCatching { initializeSession(url, auth) }.getOrNull()?.also { sid ->
                    sessionCache[cacheKey] = sid
                }
                postRpc(url = url, authHeader = auth, sessionId = freshSession, method = method, params = params)
            } else {
                throw err
            }
        }
        res.sessionId?.takeIf(String::isNotBlank)?.let { sessionCache[cacheKey] = it }
        return res
    }

    fun callTool(context: Context, serverId: String, toolName: String, arguments: JSONObject): JSONObject {
        val servers = loadServers(context)
        val targetId = sanitizeId(serverId)
        var server: JSONObject? = null
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            if (s.optString("id") == targetId || s.optString("name").equals(serverId.trim(), ignoreCase = true)) {
                server = s
                break
            }
        }
        val target = server ?: throw IllegalArgumentException("未找到 MCP 服务器：$serverId")
        val url = target.getString("url")
        if (target.optString("transport") == "python_inproc" || url.startsWith("python://")) {
            return callPythonMcpTool(context, target.getString("id"), toolName, arguments)
        }
        val auth = target.optString("authHeader")
        val cacheKey = "$url|$auth"
        val cachedSession = sessionCache[cacheKey]
        val sessionId = cachedSession ?: runCatching { initializeSession(url, auth) }.getOrNull()?.also { sid ->
            sessionCache[cacheKey] = sid
        }
        val params = JSONObject().put("name", toolName).put("arguments", arguments)
        val res = try {
            postRpc(
                url = url,
                authHeader = auth,
                sessionId = sessionId,
                method = "tools/call",
                params = params,
            )
        } catch (err: Throwable) {
            if (cachedSession != null) {
                // 缓存会话过期时自动重握一次，兼顾低延迟与高可用
                sessionCache.remove(cacheKey)
                val freshSession = runCatching { initializeSession(url, auth) }.getOrNull()?.also { sid ->
                    sessionCache[cacheKey] = sid
                }
                postRpc(
                    url = url,
                    authHeader = auth,
                    sessionId = freshSession,
                    method = "tools/call",
                    params = params,
                )
            } else {
                throw err
            }
        }
        res.sessionId?.takeIf(String::isNotBlank)?.let { sessionCache[cacheKey] = it }
        val result = res.json.optJSONObject("result") ?: JSONObject()
        val isError = result.optBoolean("isError", false)
        val contentArr = result.optJSONArray("content")
        val textParts = mutableListOf<String>()
        if (contentArr != null) {
            for (i in 0 until contentArr.length()) {
                val part = contentArr.optJSONObject(i) ?: continue
                when (part.optString("type")) {
                    "text" -> part.optString("text").takeIf(String::isNotBlank)?.let(textParts::add)
                    "resource" -> part.optJSONObject("resource")?.optString("text")?.takeIf(String::isNotBlank)?.let(textParts::add)
                    else -> textParts.add(part.toString().take(400))
                }
            }
        }
        return JSONObject()
            .put("ok", !isError)
            .put("server", target.optString("id"))
            .put("tool", toolName)
            .put("output", if (textParts.isNotEmpty()) textParts.joinToString("\n").take(10_000) else result.toString().take(10_000))
    }

    /** 将已启用的 MCP 远端工具动态导出为 OpenAI Function Calling Schema。 */
    fun mcpToolSchemas(context: Context): List<JSONObject> {
        val servers = loadServers(context)
        val out = mutableListOf<JSONObject>()
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            if (!s.optBoolean("enabled", true)) continue
            val serverId = s.optString("id")
            val serverName = s.optString("name", serverId)
            val tools = s.optJSONArray("tools") ?: continue
            for (j in 0 until tools.length()) {
                if (out.size >= MAX_DYNAMIC_TOOLS) return out
                val t = tools.optJSONObject(j) ?: continue
                val tName = t.optString("name").trim()
                if (tName.isEmpty()) continue
                val safeTool = tName.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(36)
                val fullName = "mcp__${serverId}__${safeTool}".take(64)
                val desc = "[MCP:$serverName] ${t.optString("description").ifBlank { tName }}".take(220)
                val inputSchema = t.optJSONObject("inputSchema")
                    ?: JSONObject().put("type", "object").put("properties", JSONObject())
                out.add(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", fullName)
                                .put("description", desc)
                                .put("parameters", inputSchema),
                        ),
                )
            }
        }
        return out
    }

    /** 若工具名为 mcp__<serverId>__<toolName>，直接路由至对应 MCP 服务器执行。 */
    fun tryExecuteDynamic(context: Context, fullName: String, args: JSONObject): WhaleNativeToolRegistry.ToolOutcome? {
        if (!fullName.startsWith("mcp__")) return null
        val rest = fullName.removePrefix("mcp__")
        val sep = rest.indexOf("__")
        if (sep <= 0) return null
        val serverId = rest.substring(0, sep)
        val toolSlug = rest.substring(sep + 2)
        // 还原原始工具名（若含特殊字符）
        val servers = loadServers(context)
        var actualToolName = toolSlug
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            if (s.optString("id") == serverId) {
                val tools = s.optJSONArray("tools") ?: break
                for (j in 0 until tools.length()) {
                    val tName = tools.optJSONObject(j)?.optString("name") ?: continue
                    val safe = tName.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(36)
                    if (tName == toolSlug || safe == toolSlug) {
                        actualToolName = tName
                        break
                    }
                }
                break
            }
        }
        val res = callTool(context, serverId, actualToolName, args)
        return WhaleNativeToolRegistry.ToolOutcome(
            tool = fullName,
            label = "MCP：$serverId.$actualToolName",
            ok = res.optBoolean("ok", true),
            payload = res.toString(),
            mutating = true,
        )
    }

    fun promptSummary(context: Context): String {
        val servers = loadServers(context)
        val lines = mutableListOf<String>()
        for (i in 0 until servers.length()) {
            val s = servers.optJSONObject(i) ?: continue
            if (!s.optBoolean("enabled", true)) continue
            val tools = s.optJSONArray("tools") ?: JSONArray()
            lines.add("- ${s.optString("name")} (id=${s.optString("id")}, ${tools.length()}个工具)")
        }
        if (lines.isEmpty()) return ""
        return "[已连接 MCP 服务器]\n" + lines.joinToString("\n")
    }
}
