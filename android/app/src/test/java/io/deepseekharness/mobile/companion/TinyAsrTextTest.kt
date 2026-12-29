package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

class TinyAsrTextTest {
    @Test fun partialNeverBecomesFinalAndCommitDoesNotDuplicate() {
        val text = TinyAsrText()
        text.apply(JSONArray("""[{"type":"partial","open":[{"text":"不要"}],"tail":[{"text":"发送"}]}]"""))
        assertEquals("不要发送", text.preview())
        assertEquals("", text.finalText())
        text.apply(JSONArray("""[{"type":"commit","words":[{"text":"不要"},{"text":"发送。"}]},{"type":"partial","open":[{"text":"查"}]}]"""))
        assertEquals("不要发送。查", text.preview())
        assertEquals("不要发送。", text.finalText())
        text.apply(JSONArray("""[{"type":"commit","words":[{"text":"查"}]},{"type":"replace","words":[{"text":"只查"},{"text":"APK"},{"text":"文件。"}]}]"""))
        assertEquals("只查APK文件。", text.finalText())
    }

    @Test fun joinsLatinTokensWithoutAddingChineseSpaces() {
        val text = TinyAsrText()
        text.apply(JSONArray("""[{"type":"commit","words":[{"text":"对比"},{"text":"NR"},{"text":"DMRS"},{"text":"和"},{"text":"CE"},{"text":"。"}]}]"""))
        assertEquals("对比NR DMRS和CE。", text.finalText())
    }
}
