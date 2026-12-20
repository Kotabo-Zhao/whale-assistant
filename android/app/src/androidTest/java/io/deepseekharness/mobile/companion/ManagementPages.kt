package io.deepseekharness.mobile.companion

/** Reuse the same fixed navigation events that MainActivity sends from the isolated surface. */
internal object ManagementPages {
    const val ROOT_READY = "!!document.querySelector('.tide-home, .tide-bar, .whale-chat-screen')"
    fun open(view: String): String {
        require(view in setOf("assistant-memory", "assistant-tasks", "tools", "settings"))
        return "(() => { if (!document.querySelector('#root > *') || document.readyState === 'loading') return false; " +
            "window.dispatchEvent(new CustomEvent('dsh-native-tab',{detail:'$view'}));return true})()"
    }
}
