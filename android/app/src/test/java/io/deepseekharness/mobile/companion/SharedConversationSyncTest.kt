package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedConversationSyncTest {
    @Rule @JvmField val folder = TemporaryFolder()

    @Test
    fun duplicateWriteWithinTheWindowIsDroppedButALaterRepeatIsKept() {
        val first = SharedConversationSync.append(emptyList(), "s-1", "你好", "在的", "app", now = 1_000)
        val again = SharedConversationSync.append(first, "s-1", "你好", "在的", "app", now = 1_200)
        assertEquals(first.map { it.seq }, again.map { it.seq })
        val later = SharedConversationSync.append(again, "s-1", "你好", "在的", "pet", now = 20_000)
        assertEquals(4, later.size)
        assertEquals(listOf("app", "app", "pet", "pet"), later.map { it.source })
    }

    @Test
    fun privateLanesDoNotStealTheBoundSession() {
        assertEquals("s-app", SharedConversationSync.recordSession("s-app", "pet-direct-1"))
        assertEquals("s-app", SharedConversationSync.recordSession("s-app", "whale-overlay-ask"))
        assertEquals("s-app", SharedConversationSync.recordSession("s-app", "whale-pet"))
        assertEquals("whale-main", SharedConversationSync.recordSession(null, "pet-direct-1"))
        assertEquals("s-next", SharedConversationSync.recordSession("s-app", "s-next"))
        assertEquals("s-app", SharedConversationSync.displaySession("s-app", null))
        assertEquals("session-hand", SharedConversationSync.displaySession("s-app", "session-hand"))
        assertTrue(SharedConversationSync.isPrivateLane("whale-overlay-ask"))
        assertFalse(SharedConversationSync.isPrivateLane("s-app"))
        assertFalse(WhalePromptLayout.usesTranscript("whale-overlay-ask"))
        assertTrue(WhalePromptLayout.usesTranscript("s-app"))
    }

    @Test
    fun mergeKeepsUntimedLocalMessagesAndOrdersByTime() {
        val ledger = SharedConversationSync.append(emptyList(), "s-1", "App 问", "App 答", "app", now = 5_000)
        val local = listOf(
            SharedConversationSync.Visible("", "user", "桌宠旧问题", 0L, 0L, "pet"),
            SharedConversationSync.Visible("", "assistant", "桌宠旧回答", 0L, 0L, "pet"),
            SharedConversationSync.Visible("", "user", "桌宠新问题", 8_000L, 0L, "pet"),
        )
        val merged = SharedConversationSync.merge(local, ledger, "s-1", limit = 40)
        assertEquals(listOf("App 问", "App 答", "桌宠新问题", "桌宠旧问题", "桌宠旧回答"), merged.map { it.text })
        assertTrue(merged.all { it.atMs > 0L })
        val trimmed = SharedConversationSync.merge(local, ledger, "s-1", limit = 2)
        assertEquals(listOf("App 答", "桌宠新问题"), trimmed.map { it.text })
    }

    @Test
    fun otherSessionsStayOutAndFallbackMovesOnce() {
        var rows = SharedConversationSync.append(emptyList(), "whale-main", "先在桌宠说", "先回", "pet", now = 100)
        rows = SharedConversationSync.append(rows, "s-2", "另一个会话", "另一句", "app", now = 200)
        assertEquals(listOf("先在桌宠说", "先回"), SharedConversationSync.visibleFor(rows, "whale-main").map { it.text })
        val moved = SharedConversationSync.retag(rows, "whale-main", "s-1")
        assertEquals(listOf("先在桌宠说", "先回"), SharedConversationSync.visibleFor(moved, "s-1").map { it.text })
        assertTrue(SharedConversationSync.visibleFor(moved, "s-2").none { it.text == "先在桌宠说" })
        assertEquals(listOf("另一个会话", "另一句"), SharedConversationSync.visibleFor(moved, "s-2").map { it.text })
    }

    @Test
    fun legacyRowsWithoutSeqStillReadInOrder() {
        val arr = JSONArray()
            .put(JSONObject().put("role", "user").put("text", "旧的一句").put("source", "pet").put("atMs", 50))
            .put(JSONObject().put("id", "sync-9-a").put("role", "assistant").put("text", "旧回复").put("source", "pet").put("seq", 9).put("atMs", 51))
        val rows = WhaleSharedChatStore.decode(arr)
        assertEquals(listOf(10L, 9L), rows.map { it.seq })
        assertEquals("旧的一句", rows[0].text)
    }

    @Test
    fun fileLedgerBindsFallbackOntoTheAppSessionAndSkipsASecondWrite() {
        val root = folder.newFolder("ledger")
        WhaleSharedChatStore.appendTurn(root, "桌宠问题", "桌宠回答", "pet", null, now = 1_000)
        assertEquals("whale-main", WhaleSharedChatStore.readRows(root).single { it.role == "user" }.sessionId)
        WhaleSharedChatStore.bindSession(root, "s-app")
        val bound = WhaleSharedChatStore.readRows(root)
        assertTrue(bound.all { it.sessionId == "s-app" })
        WhaleSharedChatStore.appendTurn(root, "桌宠问题", "桌宠回答", "app", "s-app", now = 1_100)
        assertEquals(2, WhaleSharedChatStore.readRows(root).size)
        val fresh = SharedConversationSync.missing(
            listOf(SharedConversationSync.Visible("", "user", "桌宠问题", 1_000, 0, "pet")),
            WhaleSharedChatStore.readRows(root),
            "s-app",
        )
        assertEquals(listOf("桌宠回答"), fresh.map { it.text })
        WhaleSharedChatStore.bindSession(root, "s-other")
        assertTrue(WhaleSharedChatStore.readRows(root).all { it.sessionId == "s-app" })
    }
}
