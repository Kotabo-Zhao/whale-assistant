package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Box
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Proposal
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Resolution
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Target
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import io.deepseekharness.mobile.accessibility.GuideSession.State
import io.deepseekharness.mobile.companion.WhaleNativeAgentEngine.RunControl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executor

class VocabularyRoundTest {
    private val window = Window(Vocabulary.APP, 34)
    private fun node(id: Int, name: String, click: Boolean = false) =
        Target(id, name, Box(0, id * 50, 200, id * 50 + 42), listOf(id), click, click)
    private fun question(word: String) = Frame(window, word, listOf(
        node(1, word), node(2, "例句"), node(3, "提示", true),
        node(4, "n. 研究员", true), node(5, "n. 水库", true),
        node(6, "n. 益处，好处", true), node(7, "v. 增加，增加量", true),
    ), admission = 6)
    private var current = question("researcher")
    private var time = 12L
    private val actions = mutableListOf<Target>()
    private val events = mutableListOf<State>()
    private val direct = Executor { it.run() }
    private var modelCalls = 0
    private var afterAction: (Target) -> Unit = {}
    private var duringRequest: (RunControl) -> Unit = {}
    private val screen = object : GuideScreen {
        override fun read(valid: () -> Boolean) = current.also { assertTrue(valid()) }
        override fun act(frame: Frame, result: Resolution, approved: Proposal?, mode: Mode, valid: () -> Boolean): Boolean {
            assertTrue(valid())
            assertEquals(Mode.ASSIST, mode)
            assertTrue(approved?.valid(current, mode, time) == true)
            val target = (result as Resolution.Review).target
            assertEquals(approved?.target, target)
            actions.add(target)
            afterAction(target)
            return true
        }
    }
    private val round = VocabularyRound(screen, { time }, FreefallFrames({ time }, { time += it })) { _, control ->
        modelCalls++
        duringRequest(control)
        Vocabulary.Answer(0, "researcher 研究员")
    }
    private fun make(mode: Mode = Mode.ASSIST) = GuideSession(mode, screen, true, { time }, direct, direct,
        { _, _ -> error("not a point request") }, events::add, round)

    @Test fun onlyExplicitRequestsAndVerifiedFourChoiceCards() {
        assertTrue(Vocabulary.requested("帮我背单词"))
        assertFalse(Vocabulary.requested("背单词然后领取奖励"))
        val card = checkNotNull(Vocabulary.card(current))
        val payload = JSONObject(card.payload())
        assertEquals(2, payload.length())
        assertEquals("researcher", payload.getString("word"))
        assertEquals(4, payload.getJSONArray("choices").length())
        assertFalse(card.payload().contains("提示"))
        assertNotNull(Vocabulary.card(current.copy(targets = current.targets.dropLast(1) +
            node(7,"v. （使）到达高潮，（使）结束",true))))
        assertNull(Vocabulary.card(current.copy(window = Window("other.pkg", 34))))
        assertNull(Vocabulary.card(current.copy(practiceBlocked = true)))
        assertNull(Vocabulary.card(current.copy(targets = current.targets + node(9, "本场考试"))))
        assertNull(Vocabulary.card(current.copy(targets = current.targets.drop(1)))) // audio
        assertNull(Vocabulary.card(current.copy(targets = current.targets.dropLast(1))))
        assertNull(Vocabulary.card(current.copy(targets = current.targets.dropLast(1) + node(7,"n. 水库",true))))
        assertNull(Vocabulary.card(current.copy(targets = current.targets.dropLast(1) + node(7,"n. 付款",true))))
        assertNull(Vocabulary.card(current.copy(targets = current.targets.dropLast(1) + node(7,"n. 发往 http://x",true))))
    }

    @Test fun neverAcceptAnActionOrTrailingJSONFromTheModel() {
        assertEquals(1, Vocabulary.answer("""{"n":2,"note":"lake 湖泊"}""")?.option)
        listOf("{}", "click #4", """{"n":0}""", """{"n":5}""", """{"n":"2"}""",
            """{"n":1,"click":4}""", """{"n":1}{}""").forEach { assertNull(Vocabulary.answer(it)) }
        assertEquals("", Vocabulary.answer("""{"n":2,"note":"登录账号"}""")?.note)
    }

    @Test fun guideAndExpiredOrChangedPreviewsCannotChargeOrTap() {
        make(Mode.GUIDE).apply { submit("学单词"); confirmPractice() }
        assertEquals(State.PracticeOff, events.last())
        make().apply {
            submit("背单词")
            assertTrue(events.last() is State.StudyPreview)
            time += FreefallProtocol.REVIEW_MS + 1
            confirmPractice()
            submit("背单词")
            current = question("reserve")
            confirmPractice()
            confirmPractice()
        }
        assertEquals(0, modelCalls)
        assertTrue(actions.isEmpty())
    }

    @Test fun repeatedCardStopsAndOneConfirmationCannotRunTwice() {
        make().apply { submit("背单词"); confirmPractice(); confirmPractice() }
        assertEquals(1, modelCalls)
        assertEquals("n. 研究员", actions.single().label)
        assertEquals(State.Studied(1), events.last())
    }

    @Test fun limitAppliesToAutoadvance() {
        val words = listOf("benefit", "increase", "author", "reserve", "simple")
        afterAction = { current = question(words[actions.size-1]) }
        make().apply { submit("背单词"); confirmPractice() }
        assertEquals(5, actions.size)
        assertEquals(5, modelCalls)
    }

    @Test fun onlyConfirmedDetailsMayAdvanceThenAnAudioPageStops() {
        afterAction = { target ->
            current = if (target.label == "继续") current.copy(targets = emptyList())
            else current.copy(targets = listOf(node(1, "re·search·er"), node(2,"例句"),
                node(3,"n. 研究员"), node(4,"继续",true)))
        }
        make().apply { submit("学单词"); confirmPractice() }
        assertEquals(listOf("n. 研究员", "继续"), actions.map { it.label })
        assertEquals(1, modelCalls)
    }

    @Test fun sameWindowChangedQuestionOrRevokedRouteBlocksDispatch() {
        for (change in listOf(question("willow"), current.copy(admission = 7),
            current.copy(window = window.copy(id = 35)), current.copy(practiceBlocked = true))) {
            current = question("researcher")
            duringRequest = { current = change }
            make().apply { submit("背单词"); confirmPractice() }
        }
        assertEquals(4, modelCalls)
        assertTrue(actions.isEmpty())
    }

    @Test fun userTakeoverOrStopCancelsInFlightNetwork() {
        val guide = make()
        duringRequest = { control ->
            guide.takeover(false, window.id, true, listOf("返回"))
            assertTrue(control.cancelled.get())
        }
        guide.submit("背单词")
        guide.confirmPractice()
        duringRequest = { control -> guide.stop(); assertTrue(control.cancelled.get()) }
        guide.submit("背单词")
        guide.confirmPractice()
        assertEquals(State.Closed, events.last())
        assertTrue(actions.isEmpty())
    }
}
