package io.deepseekharness.mobile.companion

import org.json.JSONObject

/** Resolve the catalog wrapper once, using the same argument precedence as dispatch. */
internal data class ToolInvocation(val name: String, val arguments: String) {
    companion object {
        fun resolve(name: String, arguments: String): ToolInvocation {
            if (name == "whale_call") {
                val wrapper = runCatching { JSONObject(arguments) }.getOrNull()
                if (wrapper != null) unpack(wrapper)?.let { return it }
            }
            return ToolInvocation(name, arguments)
        }

        fun unpack(wrapper: JSONObject): ToolInvocation? {
            val name = (wrapper.opt("tool") as? String)?.trim().orEmpty()
            if (name.isEmpty() || name == "whale_call") return null
            val arguments = when (val value = wrapper.opt("args") ?: wrapper.opt("argsJson")) {
                is JSONObject -> value.toString()
                is String -> value.trim().ifEmpty { "{}" }
                else -> "{}"
            }
            return ToolInvocation(name, arguments)
        }
    }
}
