package io.deepseekharness.mobile.companion

import android.content.Context
import io.deepseekharness.mobile.OverlayBallService

/** User-facing switches are independent. Enabling tools must not opt someone into
 * knowledge access or set up background observation. A preset is just a batch edit. */
internal object AssistantControls {
    const val TOOLS = "masterPetFullAccess"
    const val MEMORY = "masterMemoryAndRag"
    const val PROACTIVE = "masterProactiveAndNotify"

    data class Flags(
        val tools: Boolean, val memory: Boolean, val proactive: Boolean,
        val partialMemory: Boolean = false, val partialProactive: Boolean = false,
    )

    val presets = mapOf(
        "fluent" to Flags(true, true, true),
        "balanced" to Flags(true, true, false),
        "strict" to Flags(false, false, false),
    )

    fun matching(flags: Flags) = presets.entries.firstOrNull { it.value == flags }?.key

    /** Granular settings from older versions remain valid. A partly enabled
     * group must never show as disabled, or match a one-tap preset. */
    internal fun summarize(tools: Boolean, memory: List<Boolean>, proactive: List<Boolean>) = Flags(
        tools, memory.any { it }, proactive.any { it },
        memory.distinct().size > 1, proactive.distinct().size > 1,
    )

    @Synchronized
    fun read(store: CompanionStore, memory: CompanionMemoryStore) = summarize(
        store.bubblePermissionPreset == "danger-full-access",
        listOf(memory.enabled, store.bubbleMemoryAccess, store.knowledgeModelAccess,
            store.knowledgeModelWrite, store.automaticAssistantMemory),
        listOf(store.notificationCapture, store.contextFollowup, store.calendarModelAccess,
            store.notificationModelAccess, store.modelInitiative, store.dailyBriefEnabled),
    )

    @Synchronized
    fun applyPreset(context: Context, key: String) {
        val flags = requireNotNull(presets[key])
        val store = CompanionStore(context)
        update(context, store, TOOLS, flags.tools)
        update(context, store, MEMORY, flags.memory)
        update(context, store, PROACTIVE, flags.proactive)
    }

    @Synchronized
    fun update(context: Context, store: CompanionStore, key: String, enabled: Boolean) {
        when (key) {
            TOOLS -> store.setAutomaticTools(enabled)
            MEMORY -> {
                CompanionMemoryStore(context).enabled = enabled
                store.bubbleMemoryAccess = enabled
                store.knowledgeModelAccess = enabled
                store.knowledgeModelWrite = enabled
                store.automaticAssistantMemory = enabled
                // Other sources, such as notifications and app usage, have
                // independent opt-ins. Do not enable them by changing chat memory.
                if (!enabled) {
                    store.automaticNotificationMemory = false
                    store.automaticUsageMemory = false
                    store.backgroundUnderstanding = false
                    store.backgroundAutoMemory = false
                    store.notificationMemorySuggestions = false
                }
            }
            PROACTIVE -> {
                store.notificationCapture = enabled
                store.notificationBubbles = enabled
                store.candidateNotifications = enabled
                store.notificationModelAccess = enabled
                store.calendarModelAccess = enabled
                store.proactiveMemoryChat = enabled
                store.modelInitiative = enabled
                store.dailyBriefEnabled = enabled
                store.contextFollowup = enabled
                if (enabled) OverlayBallService.checkInitiativeAfterOptIn()
            }
            else -> error("Unknown assistant control")
        }
    }
}
