package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/**
 * 用户选择的思考强度，对应 DeepSeek Chat Completions 的 `reasoning_effort`。
 *
 * 官方取值是 `none` / `low` / `high` / `max`。接口还会接受并折叠这些别名：
 * `minimal`→`low`，`medium` 与 `xhigh`→`high`，`ultra`→`max`。
 * 不传这个字段时，官方默认就是思考开启、强度 `high`。
 * 未指定时，完整任务沿用 high，日常对话按需选择。
 *
 * 不要再同时传 `thinking` 对象：文档规定该对象优先于 `reasoning_effort` 决定开或关。
 * `none` 本身就会关掉思考。
 *
 * 见 https://api-docs.deepseek.com/guides/thinking_mode
 */
internal enum class ThinkingEffort(val wire: String) {
    NONE("none"),
    LOW("low"),
    HIGH("high"),
    MAX("max"),
    ;

    companion object {
        val DEFAULT = HIGH

        fun parseOrNull(raw: String?): ThinkingEffort? {
            val value = raw?.trim()?.lowercase(Locale.US).orEmpty()
            if (value.isEmpty()) return null
            return when (value) {
                "none", "off", "disabled" -> NONE
                "minimal", "low" -> LOW
                "medium", "high", "xhigh" -> HIGH
                "max", "ultra" -> MAX
                else -> null
            }
        }

        fun parse(raw: String?): ThinkingEffort = parseOrNull(raw) ?: DEFAULT
    }
}

/** 写进某一次模型请求体的思考字段。两种字段不会同时出现。 */
internal data class ThinkingRequestPatch(
    val reasoningEffort: String? = null,
    val disableThinking: Boolean = false,
)

internal fun applyThinkingRequest(body: JSONObject, patch: ThinkingRequestPatch) {
    if (patch.disableThinking) {
        body.put("thinking", JSONObject().put("type", "disabled"))
        return
    }
    val effort = patch.reasoningEffort?.trim().orEmpty()
    if (effort.isNotEmpty()) body.put("reasoning_effort", effort)
}

internal object ThinkingEffortPolicy {
    /** 只有 DeepSeek 官方主机认识这组枚举；其它兼容接口收到未知字段可能直接 400。 */
    fun supports(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host }.getOrNull()
            ?.lowercase(Locale.US)
            ?.trim()
            ?.trimEnd('.')
            ?: return false
        return host == "api.deepseek.com"
    }

    /**
     * 主对话与后台 Worker：没存过时按官方默认 `high` 显式带上，效果与现在「不传」一致。
     * 非 DeepSeek 主机不带这个字段。
     */
    fun agentPatch(url: String, storedRaw: String?, override: ThinkingEffort? = null): ThinkingRequestPatch {
        if (!supports(url)) return ThinkingRequestPatch()
        val effort = override ?: ThinkingEffort.parse(storedRaw)
        return ThinkingRequestPatch(reasoningEffort = effort.wire)
    }

    /**
     * 桌宠短回复通道现在写死关闭思考，避免 2048 token 预算被思考吃掉。
     * 用户还没选过档位时保持那份请求体；一旦选定，就按同一档位走。
     */
    fun directChatPatch(storedRaw: String?): ThinkingRequestPatch {
        val effort = ThinkingEffort.parseOrNull(storedRaw) ?: return ThinkingRequestPatch(disableThinking = true)
        return if (effort == ThinkingEffort.NONE) {
            ThinkingRequestPatch(reasoningEffort = ThinkingEffort.NONE.wire)
        } else {
            ThinkingRequestPatch(reasoningEffort = effort.wire)
        }
    }
}

internal interface ThinkingEffortPreferences {
    fun get(): String?
    fun set(value: String): Boolean
}

internal class ThinkingEffortStore(private val prefs: ThinkingEffortPreferences) {
    /** 盘上的原文。没有写过、或写过但认不出来时返回 null。 */
    fun readRaw(): String? = ThinkingEffort.parseOrNull(prefs.get())?.wire

    fun read(): ThinkingEffort = ThinkingEffort.parse(readRaw())

    fun write(effort: ThinkingEffort): Boolean = prefs.set(effort.wire)

    fun reset(): Boolean = prefs.set("")

    companion object {
        const val PREFS_NAME = "whale_thinking_effort_v1"
        const val KEY = "effort"

        fun from(context: Context): ThinkingEffortStore {
            val preferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return ThinkingEffortStore(object : ThinkingEffortPreferences {
                override fun get(): String? = preferences.getString(KEY, null)
                override fun set(value: String): Boolean = preferences.edit().apply {
                    if (value.isEmpty()) remove(KEY) else putString(KEY, value)
                }.commit()
            })
        }
    }
}
