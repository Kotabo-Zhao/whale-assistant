package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinkingEffortTest {
    @Test
    fun missingOrUnknownValueStaysOnTheCurrentDefault() {
        assertEquals(ThinkingEffort.HIGH, ThinkingEffort.DEFAULT)
        assertEquals(ThinkingEffort.HIGH, ThinkingEffort.parse(null))
        assertEquals(ThinkingEffort.HIGH, ThinkingEffort.parse("  "))
        assertEquals(ThinkingEffort.HIGH, ThinkingEffort.parse("mystery"))
        assertNull(ThinkingEffort.parseOrNull("mystery"))
    }

    @Test
    fun aliasesCollapseOntoTheRealApiBuckets() {
        assertEquals(ThinkingEffort.LOW, ThinkingEffort.parse("minimal"))
        assertEquals(ThinkingEffort.LOW, ThinkingEffort.parse("LOW"))
        assertEquals(ThinkingEffort.HIGH, ThinkingEffort.parse("medium"))
        assertEquals(ThinkingEffort.HIGH, ThinkingEffort.parse("xhigh"))
        assertEquals(ThinkingEffort.MAX, ThinkingEffort.parse("ultra"))
        assertEquals(ThinkingEffort.MAX, ThinkingEffort.parse("max"))
        assertEquals(ThinkingEffort.NONE, ThinkingEffort.parse("off"))
        assertEquals(ThinkingEffort.NONE, ThinkingEffort.parse("disabled"))
    }

    @Test
    fun storeRoundTripsCanonicalValuesAndDropsGarbage() {
        val prefs = MemoryThinkingPrefs()
        val store = ThinkingEffortStore(prefs)
        assertNull(store.readRaw())
        assertEquals(ThinkingEffort.HIGH, store.read())

        assertTrue(store.write(ThinkingEffort.MAX))
        assertEquals("max", prefs.value)
        assertEquals(ThinkingEffort.MAX, store.read())

        prefs.value = "medium"
        assertEquals("high", store.readRaw())
        assertEquals(ThinkingEffort.HIGH, store.read())

        prefs.value = "not-a-level"
        assertNull(store.readRaw())
        assertEquals(ThinkingEffort.HIGH, store.read())
    }

    @Test
    fun deepSeekAgentRequestCarriesTheChosenEffortAndDoesNotToggleThinking() {
        val patch = ThinkingEffortPolicy.agentPatch(
            "https://api.deepseek.com/v1/chat/completions",
            storedRaw = "low",
        )
        val body = buildChatCompletionBody(sampleCall(patch.reasoningEffort))
        assertEquals("low", body.getString("reasoning_effort"))
        assertFalse(body.has("thinking"))
        assertFalse(body.toString().contains("test-key"))
    }

    @Test
    fun unsetAgentEffortMatchesTodaysOmittedDefault() {
        val patch = ThinkingEffortPolicy.agentPatch("https://api.deepseek.com/v1/chat/completions", storedRaw = null)
        assertEquals("high", patch.reasoningEffort)
        assertFalse(patch.disableThinking)
        val body = buildChatCompletionBody(sampleCall(patch.reasoningEffort))
        assertEquals("high", body.getString("reasoning_effort"))
    }

    @Test
    fun runOverrideWinsOverTheStoredValue() {
        val patch = ThinkingEffortPolicy.agentPatch(
            "https://api.deepseek.com/chat/completions",
            storedRaw = "low",
            override = ThinkingEffort.MAX,
        )
        assertEquals("max", patch.reasoningEffort)
    }

    @Test
    fun otherProvidersDoNotReceiveTheDeepSeekField() {
        val openAi = ThinkingEffortPolicy.agentPatch("https://api.openai.com/v1/chat/completions", "max")
        assertNull(openAi.reasoningEffort)
        val openRouter = ThinkingEffortPolicy.agentPatch(
            "https://openrouter.ai/api/v1/chat/completions",
            "max",
        )
        assertNull(openRouter.reasoningEffort)
        val body = buildChatCompletionBody(sampleCall(openAi.reasoningEffort))
        assertFalse(body.has("reasoning_effort"))
        assertFalse(body.has("thinking"))
    }

    @Test
    fun directChatKeepsThinkingOffUntilTheUserSavesALevel() {
        val unset = ThinkingEffortPolicy.directChatPatch(null)
        assertTrue(unset.disableThinking)
        assertNull(unset.reasoningEffort)
        val unsetBody = JSONObject()
        applyThinkingRequest(unsetBody, unset)
        assertEquals("disabled", unsetBody.getJSONObject("thinking").getString("type"))
        assertFalse(unsetBody.has("reasoning_effort"))

        val max = ThinkingEffortPolicy.directChatPatch("max")
        assertFalse(max.disableThinking)
        assertEquals("max", max.reasoningEffort)
        val maxBody = JSONObject()
        applyThinkingRequest(maxBody, max)
        assertEquals("max", maxBody.getString("reasoning_effort"))
        assertFalse(maxBody.has("thinking"))

        val off = ThinkingEffortPolicy.directChatPatch("none")
        assertEquals("none", off.reasoningEffort)
        assertFalse(off.disableThinking)
    }

    private fun sampleCall(reasoningEffort: String?) = ModelTransport.Call(
        url = "https://api.deepseek.com/v1/chat/completions",
        apiKey = "test-key",
        model = "deepseek-flash",
        messages = JSONArray().put(JSONObject().put("role", "user").put("content", "hi")),
        tools = null,
        stream = true,
        reasoningEffort = reasoningEffort,
    )

    private class MemoryThinkingPrefs : ThinkingEffortPreferences {
        var value: String? = null
        override fun get(): String? = value
        override fun set(value: String): Boolean {
            this.value = value
            return true
        }
    }
}
