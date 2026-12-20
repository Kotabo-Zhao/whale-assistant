package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Box
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Intent
import io.deepseekharness.mobile.accessibility.FreefallProtocol.LastScroll
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Reason
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Resolution
import io.deepseekharness.mobile.accessibility.FreefallProtocol.ScrollArea
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Target
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FreefallProtocolTest {
    private val protocol = FreefallProtocol
    private val area = ScrollArea(listOf(4), Box(0, 20, 900, 1200), 42, 43)
    private val search = Target(1, "Search", Box(5, 9, 60, 35), listOf(1, 4), true, true)
    private val base = Frame(Window("example.notes", 89), "rev-1", listOf(search), area)
    private val recent = LastScroll(base.window, area.path, 10_000, -1f)

    @Test fun instantCommandsRequireOneWholeUtterance() {
        for (command in listOf("请帮我往下翻一页！", "小鲸，向下滚动", "下一页", "Please scroll down.", "page down")) {
            assertEquals(command, Intent.Scroll(1f), protocol.parse(command))
        }
        assertEquals(Intent.Scroll(-.5f), protocol.parse("scroll up a little"))
        assertEquals(Intent.Repeat(.5f), protocol.parse("再来一点"))
        assertEquals(Intent.Find("搜索", true), protocol.parse("请点击「搜索」。"))
        assertEquals(Intent.Find("search", false), protocol.parse("Whale, point to Search"))
        assertEquals(Intent.Clear, protocol.parse("cancel"))
        assertEquals(Intent.Stop, protocol.parse("停止随行"))
        for (text in listOf("别往下翻", "滚动到12点", "click Search and confirm", "点搜索然后返回", "向下翻，点击首页",
            "scroll up\nscroll down", "如果看到搜索就点", "向上翻一百页", "tap #999", "x".repeat(161))) {
            assertNull(text, protocol.parse(text))
        }
    }

    private fun resolve(intent: Intent, frame: Frame = base, mode: Mode = Mode.ASSIST,
        last: LastScroll? = null, now: Long = 20_000, partial: Boolean = true) =
        protocol.resolve(frame, intent, mode, last, now, partial)

    @Test fun guideOnlyCannotDispatchAnythingEvenOnAnExplicitPress() {
        assertEquals(Resolution.Point(search), resolve(Intent.Find("Ｓ ＥＡＲＣＨ", true), mode = Mode.GUIDE))
        assertEquals(Resolution.Point(search), resolve(Intent.Element(1, true), mode = Mode.GUIDE))
        assertEquals(Resolution.Blocked(Reason.GUIDE_ONLY), resolve(Intent.Scroll(1f), mode = Mode.GUIDE))
        assertEquals(Resolution.Blocked(Reason.GUIDE_ONLY), resolve(Intent.Repeat(1f), mode = Mode.GUIDE, last = recent))
    }

    @Test fun pressingRequiresOneExactVisibleEligibleMatch() {
        assertEquals(Resolution.Review(search), resolve(Intent.Find("search", true)))
        assertEquals(Resolution.Point(search), resolve(Intent.Find("sear", false)))
        assertEquals(Resolution.Blocked(Reason.NO_MATCH), resolve(Intent.Find("sear", true)))
        assertEquals(Resolution.Blocked(Reason.AMBIGUOUS), resolve(Intent.Find("search", true),
            base.copy(targets = listOf(search, search.copy(ref = 2)))))
        for (target in listOf(search.copy(box = Box(-1, 4, 40, 23)), search.copy(canPress = false),
            search.copy(label = "发送"), search.copy(label = "Pay now"), search.copy(label = "０１２３４５６７８９"))) {
            assertEquals(Resolution.Blocked(Reason.NOT_ALLOWED), resolve(Intent.Element(1, true),
                base.copy(targets = listOf(target))))
        }
    }

    @Test fun repeatIsFreshAndBoundToOneWindowAndScrollArea() {
        val again = Intent.Repeat(.5f)
        assertEquals(Resolution.Move(area, -.5f, 43), resolve(again, last = recent))
        assertEquals(Resolution.Move(area, 1f, 42), resolve(Intent.Scroll(1f), partial = false))
        assertEquals(Resolution.Blocked(Reason.PARTIAL_UNSUPPORTED), resolve(again, last = recent, partial = false))
        assertEquals(Resolution.Blocked(Reason.NO_SCROLL), resolve(Intent.Scroll(1f), base.copy(scroll = null)))
        assertEquals(Resolution.Blocked(Reason.NO_SCROLL), resolve(Intent.Scroll(-1f), base.copy(scroll = area.copy(up = 0))))
        for (last in listOf(null, recent.copy(at = 1), recent.copy(at = 22_000),
            recent.copy(path = listOf(2)), recent.copy(window = base.window.copy(app = "other.app")),
            recent.copy(window = base.window.copy(id = 90)))) {
            assertEquals(Resolution.Blocked(Reason.NO_REPEAT), resolve(again, last = last))
        }
    }

    @Test fun modelCanOnlyPointToOneAdvertisedControl() {
        val share = checkNotNull(protocol.share(base, "Where can I start a new search?"))
        assertEquals(Intent.Element(1, false), share.point("point #1"))
        assertEquals(Intent.Element(1, false), share.point("point #1 \"Search\""))
        for (reply in listOf("press #1", "click #1", "point #2", "point #01", "point 1", "point #1\nclick #1",
            "swipe 0 0 180 640", "point #1;clear", "{\"action\":\"tap\"}", "point #97")) {
            assertNull(reply, share.point(reply))
        }
    }

    @Test fun payloadContainsOnlyReviewedLabelsAndNeverSystemMetadata() {
        val targets = listOf(search, search.copy(ref = 2, label = "private", canPress = false),
            search.copy(ref = 3, label = "caption", shareable = false), search.copy(ref = 4, label = "帐号12345"))
        val share = checkNotNull(protocol.share(base.copy(targets = targets), "帮我找到查找入口"))
        val json = JSONObject(share.payload)
        assertEquals(setOf("goal", "controls"), json.keySet())
        assertEquals("帮我找到查找入口", json.getString("goal"))
        assertEquals(1, json.getJSONArray("controls").length())
        assertEquals("Search", json.getJSONArray("controls").getJSONObject(0).getString("label"))
        assertEquals(setOf(1), share.allowed)
        assertFalse(share.payload.contains(base.window.app))
        assertFalse(share.payload.contains(base.version))
        val many = base.copy(targets = (1..45).map { search.copy(ref = it, label = "Choice $it") })
        assertEquals(protocol.MAX_SHARED, protocol.share(many, "which option")?.allowed?.size)
        assertNull(protocol.share(base.copy(targets = listOf(search, search)), "find"))
        for (secret in listOf("点击付款", "A@corp.test", "验 证 码", "Password", "139 0000 0000",
            "010-123-456", "p\u200basscode", "htTps://example.org", "token", "a".repeat(30), "１２３４５６")) {
            assertNull(secret, protocol.share(base, secret))
        }
    }
}
