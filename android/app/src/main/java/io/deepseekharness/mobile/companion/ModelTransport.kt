package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

internal open class TransientHttpException(message: String, val status: Int? = null) : IllegalStateException(message)

internal class ModelHttpException(val status: Int, message: String) : IllegalStateException(message)

/** Per-send only. Keep provider continuation data out of transcripts, logs and other endpoints. */
internal class ToolContinuations {
    private class Entry(val url: String, val model: String, val value: String)
    private val entries = java.util.IdentityHashMap<JSONObject, Entry>()

    fun remember(message: JSONObject, url: String, model: String, value: String) {
        if (ThinkingEffortPolicy.supports(url)) entries[message] = Entry(url, model, value)
    }

    fun forRequest(messages: JSONArray, url: String, model: String): JSONArray {
        if (!ThinkingEffortPolicy.supports(url)) return messages
        val wire = JSONArray()
        for (i in 0 until messages.length()) {
            val message = messages.getJSONObject(i)
            if (message.optString("role") != "assistant" || (message.optJSONArray("tool_calls")?.length() ?: 0) == 0) {
                wire.put(message)
                continue
            }
            val entry = entries[message]?.takeIf { it.url == url && it.model == model }
            // Older transcripts deliberately omit this field. An empty value keeps the tool receipt valid.
            wire.put(JSONObject(message.toString()).put("reasoning_content", entry?.value.orEmpty()))
        }
        return wire
    }
}

internal class CommittedStreamException(cause: IOException) : IOException("流式输出已开始后连接中断", cause)

/** 模型请求出口。生产环境走 HttpURLConnection，单测注入假实现以捕获请求体。 */
internal interface ModelTransport {
    data class Call(
        val url: String,
        val apiKey: String,
        val model: String,
        val messages: JSONArray,
        val tools: JSONArray?,
        val stream: Boolean,
        val includeUsageOption: Boolean = true,
        /** DeepSeek `reasoning_effort`。空则不写这个字段，避免非官方接口收到未知枚举。 */
        val reasoningEffort: String? = null,
        val maxTokens: Int? = null,
        val jsonObject: Boolean = false,
    )

    data class Reply(
        val content: String,
        val toolCalls: JSONArray?,
        val reasoning: String = "",
        val promptTokens: Long = 0,
        val completionTokens: Long = 0,
        val cacheHitTokens: Long = 0,
        val cacheMissTokens: Long? = null,
        val reportedByApi: Boolean = true,
    )

    interface Hooks {
        fun onDelta(text: String) {}
        fun onReasoning(text: String) {}
        fun isCancelled(): Boolean = false
        fun attach(conn: HttpURLConnection) {}
        fun detach(conn: HttpURLConnection) {}
    }

    fun complete(call: Call, hooks: Hooks = object : Hooks {}): Reply
}

/** 组装对话补全请求体。思考强度只在调用方已经判定该主机支持时写入。 */
internal fun buildChatCompletionBody(call: ModelTransport.Call): JSONObject {
    val body = JSONObject()
        .put("model", call.model)
        .put("messages", call.messages)
        .put("stream", call.stream)
    if (call.jsonObject) body.put("response_format", JSONObject().put("type", "json_object"))
    call.maxTokens?.let { limit ->
        require(limit > 0)
        body.put("max_tokens", limit)
    }
    if (call.stream && call.includeUsageOption) {
        body.put("stream_options", JSONObject().put("include_usage", true))
    }
    if (call.tools != null && call.tools.length() > 0) {
        body.put("tools", call.tools)
        body.put("tool_choice", "auto")
    }
    applyThinkingRequest(body, ThinkingRequestPatch(reasoningEffort = call.reasoningEffort))
    return body
}

internal class HttpModelTransport : ModelTransport {
    override fun complete(call: ModelTransport.Call, hooks: ModelTransport.Hooks): ModelTransport.Reply {
        val body = buildChatCompletionBody(call)
        val conn = (URL(call.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 180_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${call.apiKey}")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (call.stream) setRequestProperty("Accept", "text/event-stream, application/json")
        }
        hooks.attach(conn)
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            if (code !in 200..299) {
                val errText = stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
                if (code == 400 && call.stream && call.includeUsageOption && errText.contains("stream_options", ignoreCase = true)) {
                    return complete(call.copy(includeUsageOption = false), hooks)
                }
                val msg = "模型接口返回 HTTP $code：${errText.take(240)}"
                if (WhaleSuperagentCore.isTransientFailure(statusCode = code, errorText = errText)) throw TransientHttpException(msg, code)
                throw ModelHttpException(code, msg)
            }
            val contentType = conn.contentType.orEmpty().lowercase()
            if (call.stream && contentType.contains("text/event-stream")) {
                return parseSse(BufferedReader(InputStreamReader(stream, Charsets.UTF_8)), hooks)
            }
            val text = if (call.stream && stream != null) {
                val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
                val peekBuf = CharArray(64)
                reader.mark(peekBuf.size + 4)
                var readCount = 0
                while (readCount < peekBuf.size) {
                    val n = reader.read(peekBuf, readCount, peekBuf.size - readCount)
                    if (n <= 0) break
                    readCount += n
                    val trimmed = String(peekBuf, 0, readCount).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                    if (trimmed.length >= 6) break
                }
                reader.reset()
                val prefix = if (readCount > 0) {
                    String(peekBuf, 0, readCount).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                } else {
                    ""
                }
                if (prefix.startsWith("data:") || prefix.startsWith("event:")) {
                    return parseSse(reader, hooks)
                }
                reader.use { it.readText() }
            } else {
                stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
            }
            val response = JSONObject(text)
            val usage = response.optJSONObject("usage")
            val choice = response.optJSONArray("choices")?.optJSONObject(0)
                ?: throw IllegalStateException("模型服务未返回有效内容")
            val message = choice.optJSONObject("message")
                ?: throw IllegalStateException("模型响应缺少 message 字段")
            val reasoning = optString(message, "reasoning_content")
            if (reasoning.isNotEmpty()) hooks.onReasoning(reasoning)
            val content = optString(message, "content")
            if (content.isNotEmpty()) hooks.onDelta(content)
            val reply = replyOf(content, message.optJSONArray("tool_calls"), reasoning, usage, fallbackPromptChars = call.messages.toString().length, fallbackCompletionChars = text.length)
            if (!hooks.isCancelled() && StreamRetryBoundary.isEmptyCompletion(reply.content, reply.toolCalls, reply.completionTokens, reply.reportedByApi)) {
                throw EmptyCompletionException()
            }
            return reply
        } finally {
            hooks.detach(conn)
            conn.disconnect()
        }
    }

    private fun parseSse(reader: BufferedReader, hooks: ModelTransport.Hooks): ModelTransport.Reply {
        val contentBuilder = StringBuilder()
        val reasoningBuilder = StringBuilder()
        val toolAccumulators = linkedMapOf<Int, MutableToolCall>()
        val replyLoopGuard = WhaleReplyLoopGuard()
        var usage: JSONObject? = null
        var streamOutputCommitted = false
        try {
            reader.useLines { lines ->
                for (rawLine in lines) {
                    if (hooks.isCancelled()) break
                    val line = rawLine.trim()
                    if (line.isEmpty() || !line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload == "[DONE]") break
                    val chunk = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                    if (chunk.has("error") && !chunk.isNull("error")) {
                        val errObj = chunk.optJSONObject("error")
                        val errMsg = errObj?.optString("message", "").orEmpty().ifBlank { chunk.optString("error", "上游流式服务返回错误") }
                        val msg = "模型流式响应报告错误：${errMsg.take(240)}"
                        if (!streamOutputCommitted && WhaleSuperagentCore.isTransientFailure(errorText = errMsg)) {
                            throw TransientHttpException(msg)
                        }
                        throw IllegalStateException(msg)
                    }
                    val chunkUsage = chunk.optJSONObject("usage")
                    if (chunkUsage != null && (usage == null || chunkUsage.optLong("prompt_tokens", 0L) > 0L || chunkUsage.optLong("completion_tokens", 0L) > 0L)) {
                        usage = chunkUsage
                    }
                    val delta = chunk.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                    val deltaReasoning = optString(delta, "reasoning_content")
                    if (deltaReasoning.isNotEmpty()) {
                        replyLoopGuard.feedReasoning(deltaReasoning)?.let { trip ->
                            throw ReplyLoopDetectedException(trip)
                        }
                        reasoningBuilder.append(deltaReasoning)
                        hooks.onReasoning(deltaReasoning)
                    }
                    val deltaText = optString(delta, "content")
                    if (deltaText.isNotEmpty()) {
                        replyLoopGuard.feedText(deltaText)?.let { trip ->
                            throw ReplyLoopDetectedException(trip)
                        }
                        if (deltaText.any { !it.isWhitespace() }) {
                            streamOutputCommitted = true
                        }
                        contentBuilder.append(deltaText)
                        hooks.onDelta(deltaText)
                    }
                    val deltaCalls = delta.optJSONArray("tool_calls")
                    if (deltaCalls != null) {
                        for (i in 0 until deltaCalls.length()) {
                            val tc = deltaCalls.optJSONObject(i) ?: continue
                            val idx = tc.optInt("index", i)
                            val acc = toolAccumulators.getOrPut(idx) { MutableToolCall() }
                            val id = optString(tc, "id")
                            if (id.isNotEmpty()) acc.id = id
                            val fn = tc.optJSONObject("function")
                            if (fn != null) {
                                val namePart = optString(fn, "name")
                                if (namePart.isNotEmpty()) acc.name.append(namePart)
                                val argsPart = optString(fn, "arguments")
                                if (argsPart.isNotEmpty()) acc.arguments.append(argsPart)
                            }
                        }
                    }
                }
            }
        } catch (ioe: IOException) {
            // 在吐出可见正文前的流式前奏或半截 tool_calls 阶段断流，标记为可安全重试的前奏异常（ZCode stream-retry-boundary）
            if (!hooks.isCancelled()) {
                if (!streamOutputCommitted) {
                    throw RetryablePreludeStreamException("流式前奏阶段网络中断，准备自动重试：${ioe.message}", ioe)
                }
                throw CommittedStreamException(ioe)
            }
            throw ioe
        }
        val toolCalls = if (toolAccumulators.isEmpty()) {
            null
        } else {
            JSONArray().apply {
                toolAccumulators.values.forEach { acc ->
                    put(
                        JSONObject()
                            .put("id", acc.id.ifBlank { UUID.randomUUID().toString() })
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", acc.name.toString())
                                    .put("arguments", acc.arguments.toString().ifBlank { "{}" }),
                            ),
                    )
                }
            }
        }
        val reply = replyOf(
            contentBuilder.toString(),
            toolCalls,
            reasoningBuilder.toString(),
            usage,
            fallbackPromptChars = 0,
            fallbackCompletionChars = contentBuilder.length,
        )
        if (!hooks.isCancelled() && StreamRetryBoundary.isEmptyCompletion(reply.content, reply.toolCalls, reply.completionTokens, reply.reportedByApi)) {
            throw EmptyCompletionException()
        }
        return reply
    }

    private fun replyOf(
        content: String,
        toolCalls: JSONArray?,
        reasoning: String,
        usage: JSONObject?,
        fallbackPromptChars: Int,
        fallbackCompletionChars: Int,
    ): ModelTransport.Reply {
        if (usage == null) {
            return ModelTransport.Reply(
                content = content,
                toolCalls = toolCalls,
                reasoning = reasoning,
                promptTokens = (fallbackPromptChars / 3L).coerceAtLeast(0L),
                completionTokens = (fallbackCompletionChars.coerceAtLeast(12) / 2L),
                reportedByApi = false,
            )
        }
        return ModelTransport.Reply(
            content = content,
            toolCalls = toolCalls,
            reasoning = reasoning,
            promptTokens = usage.optLong("prompt_tokens", 0L),
            completionTokens = usage.optLong("completion_tokens", 0L),
            cacheHitTokens = WhaleTokenMeter.extractCacheHitTokens(usage),
            cacheMissTokens = WhaleTokenMeter.extractCacheMissTokens(usage),
            reportedByApi = true,
        )
    }

    private fun optString(obj: JSONObject, key: String): String =
        if (!obj.has(key) || obj.isNull(key)) "" else obj.optString(key, "")

    private class MutableToolCall {
        var id: String = ""
        val name = StringBuilder()
        val arguments = StringBuilder()
    }
}
