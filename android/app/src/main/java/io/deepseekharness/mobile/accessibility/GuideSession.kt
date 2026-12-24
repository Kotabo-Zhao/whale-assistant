package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Intent
import io.deepseekharness.mobile.accessibility.FreefallProtocol.LastScroll
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Proposal
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Reason
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Resolution
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Share
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Target
import io.deepseekharness.mobile.companion.WhaleNativeAgentEngine.RunControl
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs only for a user-started session. UI callbacks are confined to the main executor.
 * A new command, manual takeover, or stop revokes all old work, including in-flight HTTP.
 */
internal class GuideSession(
    private val mode: Mode,
    private val screen: GuideScreen,
    private val partialSupported: Boolean,
    private val clock: () -> Long,
    private val main: Executor,
    private val worker: Executor,
    private val locate: (Share, RunControl) -> Intent.Element?,
    private val render: (State) -> Unit,
    private val practice: VocabularyRound? = null,
) {
    sealed interface State {
        data object Closed : State
        data object Ready : State
        data object Looking : State
        data object Asking : State
        data object Checking : State
        data object Unchanged : State
        data object Unchecked : State
        data object Clicked : State
        data object Scrolled : State
        data object Unavailable : State
        data object Sensitive : State
        data object Incomplete : State
        data object NoConnection : State
        data object CannotShare : State
        data object PracticeOff : State
        data object NeedCard : State
        data object Recall : State
        data class StudyPreview(val card: Vocabulary.Card) : State
        data class Studying(val number: Int, val line: String, val target: Target?) : State
        data class Studied(val count: Int) : State
        data class Rejected(val reason: Reason) : State
        data class Marked(val target: Target, val review: Boolean) : State
        data class Preview(val share: Share) : State
        data class Unsure(val question: String) : State
    }

    private data class PracticeRequest(val frame: Frame, val at: Long)
    private var practiceRequest: PracticeRequest? = null
    private var practicing = false
    private data class Request(val frame: Frame, val share: Share, val at: Long)
    private val generation = AtomicLong()
    private val network = AtomicReference<RunControl?>()
    @Volatile private var active = true
    private var approval: Proposal? = null
    private var reviewingEntry = false
    private var sharing: Request? = null
    private var scroll: LastScroll? = null
    private var lastFrame: Frame? = null
    private var activePreview = false
    private var working = false
    private var checking = false

    private fun display(state: State) {
        checking = state == State.Checking
        working = state == State.Looking || state == State.Asking || state is State.Studying
        render(state)
    }

    private fun invalidate(): Long {
        val ticket = generation.incrementAndGet()
        network.getAndSet(null)?.cancel()
        practicing = false
        practiceRequest = null
        approval = null
        reviewingEntry = false
        sharing = null
        lastFrame = null
        activePreview = false
        working = false
        checking = false
        return ticket
    }

    fun stop() {
        if (!active) return
        active = false
        invalidate()
        scroll = null
        display(State.Closed)
    }

    fun clear() {
        if (!active) return
        invalidate()
        display(State.Ready)
    }

    fun expectingClick(window: Int) = practicing && practice?.expecting(window) == true

    fun takeover(
        transition: Boolean,
        changedWindow: Int,
        gesture: Boolean = false,
        taps: List<String> = emptyList(),
        box: FreefallProtocol.Box? = null,
    ) {
        if (!active) return
        if (practicing && gesture && !transition) {
            if (practice?.ownTap(changedWindow, taps, box) == true) return
            invalidate()
            display(State.Rejected(Reason.STALE))
            return
        }
        // Passive redraws do not spend the user's approval. A fresh guarded scan is mandatory
        // on confirmation. A gesture, focus change or manual intervention still revokes it.
        if (!transition && !gesture && (practiceRequest != null ||
                approval?.frame?.controlVersion?.isNotEmpty() == true)) return
        if (transition) scroll = null
        if (transition || (activePreview && lastFrame?.window?.id == changedWindow)) {
            val pending = activePreview || working
            val verifying = checking
            invalidate()
            if (verifying) display(State.Unchecked)
            else if (pending) display(State.Rejected(Reason.STALE))
        }
    }

    private fun valid(ticket: Long): Boolean = active && generation.get() == ticket

    private fun run(ticket: Long, block: (() -> Boolean) -> Unit) {
        worker.execute {
            if (!valid(ticket)) return@execute
            try {
                block { valid(ticket) }
            } catch (_: SensitiveGuideFrame) {
                post(ticket) { invalidate(); display(State.Sensitive) }
            } catch (_: IncompleteGuideFrame) {
                post(ticket) { invalidate(); display(State.Incomplete) }
            } catch (_: Exception) {
                post(ticket) { invalidate(); display(State.Unavailable) }
            }
        }
    }

    private fun post(ticket: Long, block: () -> Unit) {
        main.execute { if (valid(ticket)) block() }
    }

    private fun show(ticket: Long, frame: Frame, target: Target, review: Boolean, studyEntry: Boolean = false) = post(ticket) {
        reviewingEntry = studyEntry
        lastFrame = frame
        activePreview = true
        if (review) approval = Proposal(frame, target, clock(), userReviewed = true)
        display(State.Marked(target, review))
    }

    /** Only local, whole-utterance gestures and label searches run without a second user choice. */
    fun submit(raw: String) {
        if (!active) return
        val ticket = invalidate()
        if (Vocabulary.requested(raw)) return previewPractice(ticket)
        val intent = FreefallProtocol.parse(raw)
        if (intent == Intent.Stop) { stop(); return }
        if (intent == Intent.Clear) { scroll = null; display(State.Ready); return }
        // An element number must have been advertised by a preview for this frame.
        if (intent == null || intent is Intent.Element) {
            display(if (FreefallProtocol.sharable(raw, FreefallProtocol.MAX_COMMAND))
                State.Unsure(raw) else State.CannotShare)
            return
        }
        val previous = scroll
        scroll = null
        display(State.Looking)
        run(ticket) { valid ->
            val frame = screen.read(valid)
            when (val result = FreefallProtocol.resolve(frame, intent, mode, previous, clock(), partialSupported)) {
                is Resolution.Point -> show(ticket, frame, result.target, false)
                is Resolution.Review -> show(ticket, frame, result.target, true)
                is Resolution.Blocked -> post(ticket) {
                    if (result.reason == Reason.NO_MATCH && intent is Intent.Find && !intent.click &&
                        FreefallProtocol.sharable(raw, FreefallProtocol.MAX_COMMAND)) display(State.Unsure(raw))
                    else display(State.Rejected(result.reason))
                }
                is Resolution.Move -> dispatch(ticket, frame, result, null, valid)
            }
        }
    }

    /** The confirmation button consumes the only live proposal before any async work. */
    fun confirmClick() {
        val proposal = approval ?: return
        val checkEntry = reviewingEntry
        val ticket = invalidate()
        if (!proposal.valid(proposal.frame, mode, clock())) {
            display(State.Rejected(Reason.STALE))
            return
        }
        display(State.Looking)
        run(ticket) { valid ->
            val checked = if (proposal.frame.controlVersion.isNotEmpty())
                proposal.refresh(screen.read(valid), mode, clock()) else proposal
            if (checked == null || checkEntry && Vocabulary.entry(checked.frame) != checked.target.label) {
                post(ticket) { display(State.Rejected(Reason.STALE)) }
                return@run
            }
            dispatch(ticket, checked.frame, Resolution.Review(checked.target), checked, valid)
        }
    }

    /**
     * Freefall run_instant / screen_moved: an accepted input is not proof of progress.
     * Arm the listener before dispatch and distinguish no change from no observation.
     */
    private fun dispatch(
        ticket: Long,
        frame: Frame,
        result: Resolution,
        proposal: Proposal?,
        valid: () -> Boolean,
    ) {
        val changes = screen.changes
        val start = changes?.mark(frame.window.id)
        if (!valid() || !screen.act(frame, result, proposal, mode, valid)) {
            post(ticket) { scroll = null; display(State.Rejected(Reason.STALE)) }
            return
        }
        post(ticket) { display(State.Checking) }
        var observed = false
        fun verify(): State? {
            if (!valid()) return null
            val next = try { screen.read(valid) }
                catch (_: IncompleteGuideFrame) { return null }
                catch (_: Exception) { return State.Unchecked }
            if (next.window != frame.window || next.admission != frame.admission) return State.Unchecked
            observed = true
            if (!FreefallProtocol.moved(frame, next, result)) return null
            return if (result is Resolution.Move) State.Scrolled else State.Clicked
        }
        val verified = if (changes != null && start != null) changes.observe(start, valid, probe = ::verify)
            else verify()
        post(ticket) {
            scroll = if (verified == State.Scrolled && result is Resolution.Move)
                LastScroll(frame.window, result.area.path, clock(), result.pages) else null
            display(verified ?: if (observed) State.Unchanged else State.Unchecked)
        }
    }

    private fun previewPractice(ticket: Long) {
        scroll = null
        if (mode != Mode.ASSIST || practice == null) {
            display(State.PracticeOff)
            return
        }
        display(State.Looking)
        run(ticket) { valid ->
            val frame = screen.read(valid)
            val card = Vocabulary.card(frame)
            post(ticket) {
                if (card == null) {
                    val entry = Vocabulary.entry(frame)
                    if (Vocabulary.recall(frame)) display(State.Recall)
                    else if (entry != null) {
                        val result = FreefallProtocol.resolve(frame, Intent.Find(entry, true), mode, null, clock(), partialSupported)
                        if (result is Resolution.Review) show(ticket, frame, result.target, true, studyEntry = true)
                        else display(State.NeedCard)
                    } else display(State.NeedCard)
                } else {
                    lastFrame = frame
                    activePreview = true
                    practiceRequest = PracticeRequest(frame, clock())
                    display(State.StudyPreview(card))
                }
            }
        }
    }

    /** A confirmed round has its own revocable ticket, never a general tap permission. */
    fun confirmPractice() {
        val first = practiceRequest ?: return
        val round = practice ?: return
        val ticket = invalidate()
        if (mode != Mode.ASSIST || clock() - first.at !in 0..FreefallProtocol.REVIEW_MS) {
            display(State.Rejected(Reason.STALE))
            return
        }
        val control = RunControl()
        network.set(control)
        practicing = true
        display(State.Asking)
        run(ticket) { valid ->
            val count = try {
                round.run(first.frame, control, valid) { number, line, target ->
                    post(ticket) { display(State.Studying(number, line, target)) }
                }
            } catch (e: SensitiveGuideFrame) {
                throw e
            } catch (e: IncompleteGuideFrame) {
                throw e
            } catch (_: VocabularyRound.ConnectionFailure) {
                post(ticket) { invalidate(); display(State.NoConnection) }
                return@run
            } catch (_: Exception) {
                post(ticket) { invalidate(); display(State.Unchecked) }
                return@run
            } finally { network.compareAndSet(control, null) }
            post(ticket) { invalidate(); display(State.Studied(count)) }
        }
    }

    /** Generate a local preview. No model is contacted in this method. */
    fun preview(question: String) {
        if (!active) return
        val ticket = invalidate()
        display(State.Looking)
        run(ticket) { valid ->
            val frame = screen.read(valid)
            val share = FreefallProtocol.share(frame, question)
            post(ticket) {
                if (share == null) display(State.CannotShare)
                else {
                    lastFrame = frame
                    activePreview = true
                    sharing = Request(frame, share, clock())
                    display(State.Preview(share))
                }
            }
        }
    }

    fun confirmShare() {
        val request = sharing ?: return
        val ticket = invalidate()
        lastFrame = request.frame
        activePreview = true
        display(State.Asking)
        run(ticket) { valid ->
            if (clock() - request.at !in 0..FreefallProtocol.REVIEW_MS || screen.read(valid) != request.frame) {
                post(ticket) { invalidate(); display(State.Rejected(Reason.STALE)) }
                return@run
            }
            val control = RunControl()
            if (!network.compareAndSet(null, control)) return@run
            val point = try {
                if (!valid()) return@run
                locate(request.share, control)
            } catch (_: Exception) {
                post(ticket) { invalidate(); display(State.NoConnection) }
                return@run
            } finally { network.compareAndSet(control, null) }
            if (!valid()) return@run
            if (point == null || point.click || point.ref !in request.share.allowed) {
                post(ticket) { invalidate(); display(State.Rejected(Reason.NO_MATCH)) }
                return@run
            }
            val current = screen.read(valid)
            if (current != request.frame) {
                post(ticket) { invalidate(); display(State.Rejected(Reason.STALE)) }
                return@run
            }
            // The model is always in Guide mode even when local taps are enabled.
            val result = FreefallProtocol.resolve(current, point, Mode.GUIDE, null, clock(), false)
            if (result is Resolution.Point) show(ticket, current, result.target, false)
            else post(ticket) { invalidate(); display(State.Rejected(Reason.NO_MATCH)) }
        }
    }
}
