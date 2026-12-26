package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Box
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Intent
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Proposal
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Reason
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Resolution
import io.deepseekharness.mobile.accessibility.FreefallProtocol.ScrollArea
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Target
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import io.deepseekharness.mobile.accessibility.GuideSession.State
import io.deepseekharness.mobile.companion.WhaleNativeAgentEngine.RunControl
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class GuideSessionTest {
    @Test fun theOverlayDefaultsToHighlightingShortBareLabelsWithoutChangingCommands() {
        assertEquals("find 「Search」", GuideNavigation.editorCommand(" Search "))
        assertEquals("find 「设置」", GuideNavigation.editorCommand("设置"))
        assertEquals("find 「Text size」", GuideNavigation.editorCommand("Text size"))
        for (command in listOf("点击搜索", "find Settings", "stop", "page up", "上一页", "背单词", "study words",
            "密码", "Search and tap", "Search\nNext", "123456", "https://example.com", "Delete", "point #2")) {
            assertEquals(command, GuideNavigation.editorCommand(command))
            assertNull(GuideNavigation.plainLabel(command))
        }
        val session = make(quick = true)
        session.submit(GuideNavigation.editorCommand("Search"))
        assertEquals(State.Marked(search, false), events.last())
        assertTrue(actions.isEmpty())
    }

    private val search = Target(1, "Search", Box(10, 50, 100, 110), listOf(1), true, true)
    private var current = Frame(Window("example.notes", 7), "first", listOf(search),
        ScrollArea(emptyList(), Box(20, 100, 600, 1100), 30, 40), admission = 23)
    private var time = 100L
    private val actions = mutableListOf<Resolution>()
    private var moveAfterAction = true
    private val events = mutableListOf<State>()
    private val direct = Executor { it.run() }
    private val queue = ArrayDeque<Runnable>()
    private val delayed = Executor { queue.addLast(it) }
    private var readFailure: Exception? = null
    private var reads = 0
    private var sends = 0
    private val screen = object : GuideScreen {
        override fun read(valid: () -> Boolean): Frame {
            check(valid())
            reads++
            readFailure?.let { throw it }
            return current
        }
        override fun act(frame: Frame, result: Resolution, approved: Proposal?, mode: Mode, valid: () -> Boolean): Boolean {
            if (!valid() || frame != current || mode != Mode.ASSIST) return false
            when (result) {
                is Resolution.Review -> if (approved?.valid(current, mode, time) != true) return false
                is Resolution.Move -> check(approved == null)
                else -> error("Unexpected action")
            }
            actions += result
            if (moveAfterAction) current = current.copy(version = "page-${actions.size}",
                targets = listOf(search.copy(label = "Result ${actions.size}")))
            return true
        }
    }

    private fun make(mode: Mode = Mode.ASSIST, worker: Executor = direct, main: Executor = direct,
        quick: Boolean = false,
        answer: (RunControl) -> Intent.Element? = { Intent.Element(1, false) }) =
        GuideSession(mode, screen, true, { time }, main, worker, { _, control -> sends++; answer(control) }, events::add,
            quickNavigation = quick)

    @Test fun aLaunchCanOnlyPointOnceAtTheRequestedAppAndWindow() {
        current = current.copy(controlVersion = "complete")
        val arrival = checkNotNull(GuideArrival.forLabel(current.window.app, "Search"))
        assertFalse(arrival.observe("another.app", 9, transition = true, gesture = false))
        assertTrue(arrival.observe(current.window.app, 6, transition = true, gesture = false))
        assertTrue(arrival.observe(current.window.app, current.window.id, transition = true, gesture = false))
        assertFalse(arrival.observe(current.window.app, current.window.id, transition = false, gesture = false))
        val window = checkNotNull(arrival.take())
        assertNull(arrival.take())
        assertFalse(arrival.query.click)
        val session = make(quick = true)
        session.pointOnArrival(window, arrival.query.label)
        assertEquals(State.Marked(search, false), events.last())
        assertEquals(0, sends)
        assertTrue(actions.isEmpty())
        session.pointOnArrival(Window("other.reader", 7), "Search")
        assertEquals(State.Unavailable, events.last())
        session.pointOnArrival(Window(window.app, 11), "Search")
        assertEquals(State.Unavailable, events.last())
        assertTrue(actions.isEmpty())
    }

    @Test fun anotherWindowBetweenImeHandoffAndScanCannotInheritAQuickTap() {
        current = current.copy(controlVersion = "complete")
        val session = make(worker = delayed, quick = true)
        session.submit("tap Search", expectedWindow = 7)
        current = current.copy(window = Window("example.notes", 8))
        queue.removeFirst().run()
        assertTrue(actions.isEmpty())
        assertEquals(State.Rejected(Reason.STALE), events.last())
    }

    @Test fun anInterruptionOrUserGestureCancelsPendingLookup() {
        for (gesture in listOf(true, false)) {
            val arrival = checkNotNull(GuideArrival.forLabel(current.window.app, "目录"))
            assertTrue(arrival.observe(current.window.app, 7, transition = false, gesture = false))
            assertFalse(arrival.observe("other.app", 9, transition = !gesture, gesture = gesture))
            assertFalse(arrival.observe(current.window.app, 10, transition = true, gesture = false))
            assertNull(arrival.take())
        }
        val session = make(worker = delayed)
        session.pointOnArrival(current.window, "Search")
        session.stop()
        queue.removeFirst().run()
        assertEquals(0, reads)
        assertEquals(State.Closed, events.last())
    }

    @Test fun launchLabelsAreNotCommandsLinksOrCredentialFields() {
        for (invalid in listOf("", "x".repeat(41), "目录，然后点击", "https://example.org", "验证码", "支付", "Search\nNext")) {
            assertNull(invalid, GuideArrival.forLabel("example.reader", invalid))
        }
        assertNull(GuideArrival.forLabel(null, "目录"))
        assertFalse(checkNotNull(GuideArrival.forLabel("example.reader", "Next Page")).query.click)
        assertFalse(checkNotNull(GuideArrival.forLabel("example.reader", "背单词")).query.click)
    }

    @Test fun findOnAnotherPageKeepsTheQueryAndOnlyHighlightsEvenForAnEarlierTapRequest() {
        current = current.copy(controlVersion = "complete")
        val session = make(quick = true)
        session.submit("click Result 2")
        assertTrue((events.last() as State.Unsure).down)
        assertTrue(actions.isEmpty())
        session.searchPage(true)
        assertTrue((events.last() as State.Unsure).up)
        session.searchPage(true)
        val match = events.last() as State.Marked
        assertEquals("Result 2", match.target.label)
        assertFalse(match.review)
        session.confirmClick()
        session.searchPage(false)
        assertEquals(2, actions.size)
        assertTrue(actions.all { it is Resolution.Move && it.pages == 1f })
        assertEquals(0, sends)
    }

    @Test fun searchOnEarlierPageUsesOnlyAnAvailableDirectionAndStopsWhenNothingMoved() {
        current = current.copy(controlVersion = "complete", scroll = current.scroll!!.copy(down = 0))
        val session = make()
        session.submit("找一下书签")
        val offer = events.last() as State.Unsure
        assertTrue(offer.up)
        assertFalse(offer.down)
        assertEquals("书签", offer.label)
        session.searchPage(true)
        assertEquals(State.Rejected(Reason.NO_SCROLL), events.last())
        session.submit("找书签")
        moveAfterAction = false
        session.searchPage(false)
        assertEquals(State.Unchanged, events.last())
        session.searchPage(false)
        assertEquals(-1f, (actions.single() as Resolution.Move).pages)
        assertEquals(0, sends)
    }

    @Test fun pageSearchCannotResumeAfterTimeoutWindowChangeOrManualTakeover() {
        current = current.copy(controlVersion = "complete")
        val session = make()
        session.submit("find History")
        time += FreefallProtocol.REVIEW_MS + 1
        session.searchPage(true)
        assertEquals(State.Rejected(Reason.STALE), events.last())
        session.submit("find History")
        current = current.copy(admission = 99)
        session.searchPage(true)
        assertEquals(State.Rejected(Reason.STALE), events.last())
        session.submit("find History")
        session.takeover(false, 7, gesture = true)
        session.searchPage(true)
        assertEquals(State.Rejected(Reason.STALE), events.last())
        val guide = make(mode = Mode.GUIDE)
        guide.submit("find History")
        assertFalse((events.last() as State.Unsure).down)
        guide.searchPage(true)
        assertTrue(actions.isEmpty())
        assertEquals(0, sends)
    }

    @Test fun quickNavigationUsesOneLocalTapOnAnExactPublicDestination() {
        current = current.copy(controlVersion = "guarded")
        val session = make(quick = true)
        session.submit("find Search")
        assertEquals(State.Marked(search, false), events.last())
        session.submit("tap Search")
        session.confirmClick()
        assertEquals(listOf(Resolution.Review(search)), actions)
        assertEquals(0, sends)
    }

    @Test fun quickNavigationStillReviewsOtherControlsAndNeverClicksModelOutput() {
        current = current.copy(controlVersion = "guarded")
        val first = current
        val session = make(quick = true)
        for (target in listOf(search.copy(label = "Other"), search.copy(label = "Search history"), search.copy(shareable = false))) {
            current = first.copy(targets = listOf(target))
            session.submit("click " + target.label)
            assertEquals(State.Marked(target, true), events.last())
        }
        current = first.copy(practiceBlocked = true)
        session.submit("click Search")
        assertEquals(State.Marked(search, true), events.last())
        current = first
        session.preview("Find something")
        session.confirmShare()
        assertEquals(State.Marked(search, false), events.last())
        session.confirmClick()
        session.submit("click #1")
        make(Mode.GUIDE, quick = true).submit("click Search")
        assertEquals(State.Marked(search, false), events.last())
        assertTrue(actions.isEmpty())
    }

    @Test fun gesturesWhileLookingRevokeQueuedQuickCommands() {
        current = current.copy(controlVersion = "guarded")
        val session = make(worker = delayed, quick = true)
        session.submit("click Search")
        session.takeover(false, current.window.id, gesture = true)
        queue.removeFirst().run()
        assertEquals(State.Rejected(Reason.STALE), events.last())
        assertTrue(actions.isEmpty())
    }

    @Test fun choicesAreOrderedByScreenPositionAndOnlyThePreviewedChoiceMayBePressed() {
        val lower = search.copy(path = listOf(3), ref = 3, box = Box(10, 160, 100, 205))
        current = current.copy(controlVersion = "guarded", targets = listOf(lower, search))
        val session = make(quick = true)
        session.submit("tap Search")
        assertEquals(State.Choose("Search", 2, false), events.last())
        session.choose(1)
        assertEquals(State.Marked(lower, true), events.last())
        session.choose(0)
        assertTrue(actions.isEmpty())
        session.confirmClick()
        session.confirmClick()
        assertEquals(listOf(Resolution.Review(lower)), actions)
        assertEquals(0, sends)
    }

    @Test fun ambiguousChoicesNeverSurviveWindowChangesExpiryOrOverlap() {
        val other = search.copy(path = listOf(3), ref = 2, box = Box(110, 50, 200, 110))
        current = current.copy(controlVersion = "guarded", targets = listOf(other, search))
        val session = make(quick = true)
        session.submit("tap Search")
        assertEquals(State.Choose("Search", 2, true), events.last())
        current = current.copy(window = Window("unrelated", 8))
        session.choose(1)
        assertEquals(State.Rejected(Reason.STALE), events.last())
        session.submit("tap Search")
        time += FreefallProtocol.REVIEW_MS + 1
        session.choose(0)
        assertEquals(State.Rejected(Reason.STALE), events.last())
        session.submit("find Search")
        session.choose(0)
        assertEquals(State.Marked(search, false), events.last())
        session.confirmClick()
        current = current.copy(targets = listOf(search, other.copy(box = search.box)))
        session.submit("tap Search")
        assertEquals(State.Rejected(Reason.AMBIGUOUS), events.last())
        session.choose(0)
        session.confirmClick()
        assertTrue(actions.isEmpty())
    }

    @Test fun explainsTheRejectionWithoutTappingOrSendingAnything() {
        val session = make()
        for ((error, expected) in listOf(SensitiveGuideFrame() to State.Sensitive,
            IncompleteGuideFrame() to State.Incomplete, IllegalStateException() to State.Unavailable)) {
            readFailure = error
            session.submit("click Search")
            assertEquals(expected, events.last())
            session.confirmClick()
        }
        assertTrue(actions.isEmpty())
        assertEquals(0, sends)
    }

    @Test fun onlyDisappearingNodesCanRetryOnceWithinTheSameRequest() {
        var attempts = 0
        assertEquals(2, completeGuideRead({ true }) {
            if (++attempts == 1) throw IncompleteGuideFrame(transient = true)
            attempts
        })
        for ((exception, expected) in listOf(IncompleteGuideFrame() to 1, SensitiveGuideFrame() to 1,
            IncompleteGuideFrame(transient = true) to 2)) {
            attempts = 0
            assertSame(exception, runCatching { completeGuideRead({ true }) { attempts++; throw exception } }.exceptionOrNull())
            assertEquals(expected, attempts)
        }
        attempts = 0
        runCatching { completeGuideRead({ false }) { attempts++; throw IncompleteGuideFrame(true) } }
        assertEquals(1, attempts)
    }

    @Test fun ordinaryReviewedControlsFollowRedrawsOnceWithoutTransferringApproval() {
        current = current.copy(controlVersion = "stable")
        val old = current
        val session = make()
        session.submit("click Search")
        val updated = search.copy(ref = 2)
        current = current.copy(version = "tick", targets = listOf(updated))
        session.takeover(false, 7)
        session.confirmClick()
        session.confirmClick()
        assertEquals(listOf(Resolution.Review(updated)), actions)
        assertFalse(FreefallProtocol.moved(old,old.copy(version = "new banner"),Resolution.Review(search)))
        val proposal = Proposal(old,search,100)
        for (change in listOf(old.copy(window = Window("reader.app",7)),old.copy(admission = 77),
                old.copy(window = old.window.copy(display = 1)),old.copy(controlVersion = "changed"),
                old.copy(targets = listOf(search,updated)),old.copy(targets = listOf(search.copy(path = listOf(5)))),
                old.copy(targets = listOf(search.copy(box = Box(1,1,60,70)))))) {
            assertNull(proposal.refresh(change,Mode.ASSIST,150))
        }
        assertNull(proposal.refresh(old.copy(version = "tick"),Mode.ASSIST,20_000))
        current = old
        session.submit("click Search")
        session.takeover(false, 7, gesture = true)
        session.confirmClick()
        assertEquals(1,actions.size)
    }

    @Test fun aTapNeedsOneRecentReviewAndCanOnlyRunOnce() {
        val session = make()
        session.submit("click Search")
        assertEquals(State.Marked(search, true), events.last())
        assertTrue(actions.isEmpty())
        session.confirmClick()
        session.confirmClick()
        assertEquals(listOf(Resolution.Review(search)), actions)
        assertEquals(State.Clicked, events.last())
        assertEquals(0, sends)
    }

    @Test fun staleOrRevokedApprovalCannotBeReplayed() {
        val session = make()
        session.submit("click Search")
        time += 15_001
        session.confirmClick()
        assertEquals(State.Rejected(Reason.STALE), events.last())
        session.submit("tap search")
        current = current.copy(version = "different")
        session.confirmClick()
        session.submit("tap search")
        session.takeover(false, current.window.id)
        session.confirmClick()
        session.submit("tap search")
        session.clear()
        session.confirmClick()
        session.submit("tap search")
        session.submit("point to search")
        session.confirmClick()
        assertTrue(actions.isEmpty())
        assertEquals(State.Marked(search, false), events.last())
    }

    @Test fun requestedGuideTapAndUnadvertisedIdsNeverReachDispatch() {
        val session = make(Mode.GUIDE)
        session.submit("click Search")
        assertEquals(State.Marked(search, false), events.last())
        session.confirmClick()
        session.submit("click #1")
        session.confirmClick()
        session.submit("scroll down")
        assertEquals(State.Rejected(Reason.GUIDE_ONLY), events.last())
        assertEquals(0, sends)
        assertTrue(actions.isEmpty())
    }

    @Test fun anAcceptedScrollWithoutVisibleMovementCannotBeRepeated() {
        val session = make()
        moveAfterAction = false
        session.submit("下一页")
        assertEquals(State.Unchanged, events.last())
        session.submit("再来一次")
        assertEquals(State.Rejected(Reason.NO_REPEAT), events.last())
        assertEquals(1, actions.size)
        session.submit("点击Search")
        session.confirmClick()
        assertEquals(State.Unchanged, events.last())
        assertEquals(2, actions.size)
    }

    @Test fun aSuccessfulScrollIsRepeatableOnlyInTheSameContext() {
        val session = make()
        session.submit("下一页")
        session.clear() // Collapsing the receipt does not consume a fresh repeat.
        session.submit("再来一点")
        assertEquals(listOf(1f, .5f), actions.map { (it as Resolution.Move).pages })
        session.takeover(true, 16)
        session.submit("再来一次")
        assertEquals(State.Rejected(Reason.NO_REPEAT), events.last())
        assertEquals(2, actions.size)
    }

    @Test fun stoppingCancelsQueuedWorkAndDelayedRendering() {
        val first = make(worker = delayed)
        first.submit("下一页")
        first.stop()
        queue.removeFirst().run()
        assertEquals(0, reads)
        assertTrue(actions.isEmpty())
        val second = make(main = delayed)
        second.submit("tap Search")
        second.submit("exit")
        queue.removeFirst().run()
        second.confirmClick()
        assertTrue(actions.isEmpty())
        assertEquals(State.Closed, events.last())
    }

    @Test fun switchingAppsWhileLookingDismissesSpinnerAndInvalidatesPendingRequests() {
        val session = make(worker = delayed)
        session.submit("click Search")
        session.takeover(true, 13)
        queue.removeFirst().run()
        assertEquals(State.Rejected(Reason.STALE), events.last())
        assertEquals(0, reads)
    }

    @Test fun modelUseRequiresSpecificReviewedShareAndCannotActEvenInAssistMode() {
        val session = make()
        session.submit("Where is the magnifier?")
        assertTrue(events.last() is State.Unsure)
        assertEquals(0, reads)
        session.confirmShare()
        session.preview("Where is the magnifier?")
        assertTrue(events.last() is State.Preview)
        assertEquals(0, sends)
        session.confirmShare()
        session.confirmShare()
        assertEquals(1, sends)
        assertEquals(State.Marked(search, false), events.last())
        session.confirmClick()
        assertTrue(actions.isEmpty())
    }

    @Test fun screenChangedBeforeOrAfterApprovalNeverLeavesAStaleTarget() {
        val session = make {
            current = current.copy(version = "response arrived late")
            Intent.Element(1, false)
        }
        session.preview("Find")
        time += 15_001
        session.confirmShare()
        assertEquals(0, sends)
        session.preview("Find")
        current = current.copy(admission = 24)
        session.confirmShare()
        assertEquals(0, sends)
        session.preview("Find")
        session.confirmShare()
        assertEquals(1, sends)
        assertEquals(State.Rejected(Reason.STALE), events.last())
        assertTrue(events.none { it is State.Marked })
    }

    @Test fun cancellationPropagatesToTheActiveRequest() {
        lateinit var session: GuideSession
        session = make { control ->
            session.stop()
            assertTrue(control.cancelled.get())
            Intent.Element(1, false)
        }
        session.preview("Find")
        session.confirmShare()
        assertEquals(State.Closed, events.last())
        assertTrue(events.none { it is State.Marked })
    }

    @Test fun invalidOutputAndUnadvertisedElementFailClosed() {
        for (bad in listOf(null, Intent.Element(1, true), Intent.Element(4, false))) {
            val session = make { bad }
            session.preview("Find")
            session.confirmShare()
            session.confirmClick()
            assertTrue(actions.isEmpty())
            assertEquals(State.Rejected(Reason.NO_MATCH), events.last())
        }
    }
}
