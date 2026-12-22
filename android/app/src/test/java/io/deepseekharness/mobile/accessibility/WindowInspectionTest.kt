package io.deepseekharness.mobile.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowInspectionTest {
    private class Node(val text: String = "", vararg val children: Node?)
    private class Inspector : WindowInspector<Node>() {
        var released = 0
        var clock = 0L
        var cost = 0L
        override fun now() = clock
        override fun inspectNode(node: Node, content: WindowContent): WindowInspection {
            clock += cost
            return content.inspect(node.text)
        }
        override fun childCount(node: Node) = node.children.size
        override fun child(node: Node, index: Int) = node.children[index]
        override fun release(node: Node) { released++ }
    }

    @Test fun mentionsDoNotDisableUnrelatedControlsAndStateDoesNotLeakAcrossScans() {
        val inspector = Inspector()
        val article = Node("移动支付的发展史", Node("下一页"))
        assertEquals(WindowInspection.SAFE, inspector.inspect(article))
        for (danger in listOf(Node("确认支付"), Node("支", Node("付")), Node("密", Node("码")),
            Node("验", Node("证码")), Node("合计 ￥ 18.00"), Node("支付方式"))) {
            assertEquals(WindowInspection.SENSITIVE, inspector.inspect(Node("", article, danger)))
            assertEquals(WindowInspection.SAFE, inspector.inspect(article))
        }
        assertEquals(WindowInspection.INCOMPLETE, inspector.inspect(Node("题".repeat(65536), Node("字"))))
    }

    @Test fun densePagesAreFullyCheckedBeyondTheOldClickLimit() {
        val inspector = Inspector()
        val items = Array(600) { Node("今日学习 · 第 ${it + 1} 词") }
        assertEquals(WindowInspection.SAFE, inspector.inspect(Node("", *items)))
        assertEquals(600, inspector.released)
        items[599] = Node("请输\u200B入验 证 码")
        assertEquals(WindowInspection.SENSITIVE, inspector.inspect(Node("", *items)))
        assertEquals(1200, inspector.released)
        assertEquals(WindowInspection.INCOMPLETE, inspector.inspect(Node("", *items), limit = 320))
    }

    @Test fun incompleteAndTimedOutPagesNeverPass() {
        val inspector = Inspector()
        assertEquals(WindowInspection.INCOMPLETE, inspector.inspect(Node("", Node(), null)))
        assertEquals(WindowInspection.INCOMPLETE, inspector.inspect(Node("", Node("", Node())), maxDepth = 1))
        assertEquals(WindowInspection.INCOMPLETE, inspector.inspect(Node("", *Array(2048) { Node() })))
        assertEquals(3, inspector.released)
        inspector.cost = 1801
        assertEquals(WindowInspection.INCOMPLETE, inspector.inspect(Node()))
    }

    @Test fun onlyRecognizesAnUnambiguousProgressCounter() {
        for (label in listOf("0/1 组", "1 / 8 题", "99/100词")) assertTrue(label, GuideNodes.progressLabel(label))
        for (label in listOf("0/0 组", "7/5 题", "1/2", "1/2元", "0/1组 立即购买", "提交", "下一题"))
            assertFalse(label, GuideNodes.progressLabel(label))
    }

    @Test fun layoutNamesDoNotMaskIrreversibleOrSensitiveActions() {
        for (name in listOf("dialog", "Dialogs", "com.example:id/dialog_title", "border", "item_border_color"))
            assertTrue(name, FreefallProtocol.safeToPress(name))
        for (name in listOf("dialog_pay", "dialog_delete", "dialog_confirm", "dialog_order", "dial",
            "dial_number", "dial 123", "d i a l", "send", "recall", "Recall message", "dial\u200Bog",
            "border_checkout", "btnOrder", "Enter OTP", "输入验证码", "支付", "删除", "授权", "密码"))
            assertFalse(name, FreefallProtocol.safeToPress(name))
    }
}
