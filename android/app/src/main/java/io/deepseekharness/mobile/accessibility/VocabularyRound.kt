/*
 * Android adaptation of Freefall's bounded observation and repeated-action guard.
 * See brain/loop.py, capture/ring.py and act/interrupt.py at 67d3757.
 * Copyright (c) 2026 Freefall contributors. MIT, see legal/licenses/freefall-LICENSE.txt.
 */
package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Proposal
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Resolution
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Target
import io.deepseekharness.mobile.companion.WhaleNativeAgentEngine.RunControl
import java.util.concurrent.atomic.AtomicReference

/**
 * One explicitly approved practice round. Only the word and four meanings leave
 * the device. All action targets, including the optional detail button, are local.
 * A changed window, repeated card, blocked page or uncertain answer ends the round.
 */
internal class VocabularyRound(
    private val screen: GuideScreen,
    private val clock: () -> Long,
    private val changes: FreefallFrames,
    private val decide: (Vocabulary.Card, RunControl) -> Vocabulary.Answer?,
) {
    internal class ConnectionFailure : Exception()
    private data class Expected(val window: Int, val target: Target, val at: Long)
    private val expected = AtomicReference<Expected?>()

    /** Android has no process-local input tag. Consume only one matching event. */
    fun expecting(window: Int) = expected.get()?.let { it.window == window && clock() - it.at in 0..1_500 } == true
    fun ownTap(window: Int, labels: List<String>, bounds: FreefallProtocol.Box? = null): Boolean {
        val tap = expected.get() ?: return false
        if (tap.window != window || clock() - tap.at !in 0..1_500) return false
        val match = tap.target.box == bounds &&
            (labels.none(String::isNotBlank) || labels.any { it.trim() == tap.target.label })
        return match && expected.compareAndSet(tap, null)
    }

    private sealed interface Progress {
        data object Halt : Progress
        data class Question(val frame: Frame) : Progress
        data class Detail(val frame: Frame) : Progress
    }

    fun run(
        initial: Frame,
        control: RunControl,
        active: () -> Boolean,
        update: (Int, String, Target?) -> Unit,
    ): Int {
        val started = clock()
        fun valid() = active() && !control.cancelled.get() && clock() - started in 0..90_000
        fun read(): Frame? {
            if (!valid()) return null
            return screen.read(::valid).takeIf { it.window == initial.window &&
                it.admission == initial.admission && Vocabulary.eligible(it) && valid() }
        }
        var lastAction = -1L
        fun ready() {
            changes.afterCooldown(lastAction, DeepSeekAccessibilityService.ACTION_INTERVAL_MS, ::valid)
        }
        fun tap(frame: Frame, target: Target): FreefallFrames.Mark? {
            if (!valid()) return null
            val intent = FreefallProtocol.element("click #" + target.ref) ?: return null
            val choice = FreefallProtocol.resolve(frame, intent, Mode.ASSIST, null, clock(), false)
                as? Resolution.Review ?: return null
            if (target != choice.target) return null
            val mark = changes.mark(frame.window.id)
            expected.set(Expected(frame.window.id, target, clock()))
            if (!screen.act(frame, choice, Proposal(frame, target, clock()), Mode.ASSIST, ::valid)) return null
            lastAction = changes.mark().since
            return mark
        }

        fun follow(mark: FreefallFrames.Mark, word: String, allowDetail: Boolean): Progress {
            // App animations can span multiple coalesced events. Never poll the model while
            // waiting and never resend the click just because a frame is slow to arrive.
            return changes.observe(mark, ::valid, timeout = 3_200) {
                val next = try { read() } catch (_: IncompleteGuideFrame) { return@observe null }
                    ?: return@observe Progress.Halt
                val card = Vocabulary.card(next)
                when {
                    card != null && !card.word.equals(word, ignoreCase = true) -> Progress.Question(next)
                    allowDetail && Vocabulary.detail(next, word) != null -> Progress.Detail(next)
                    else -> null
                }
            } ?: Progress.Halt
        }

        expected.set(null)
        val visited = mutableSetOf<String>()
        var count = 0
        // Revalidate the exact disclosed word, ordered choices and their control identities.
        // A passive change outside the question must not invalidate an otherwise identical card.
        val preview = Vocabulary.card(initial) ?: return 0
        var frame = read()?.takeIf { Vocabulary.card(it) == preview } ?: return 0
        while (valid() && count < Vocabulary.LIMIT) {
            val card = Vocabulary.card(frame) ?: break
            if (!visited.add(card.word.lowercase())) break
            val number = count + 1
            update(number, card.word, null)
            val answer = try { decide(card, control) } catch (_: Exception) { throw ConnectionFailure() }
                ?: break
            val target = card.options.getOrNull(answer.option) ?: break
            if (!valid()) break
            update(number, card.word + " · " + target.label, target)
            ready()
            val current = read() ?: break
            val fresh = Vocabulary.card(current) ?: break
            // Compose may rebuild a card while its entrance animation completes.
            // Re-resolve by the ordered model input, never by the old position.
            if (fresh.word != card.word || fresh.options.map { it.label } != card.options.map { it.label }) break
            val mark = tap(current, fresh.options[answer.option]) ?: break
            count = number
            update(count, answer.note.ifBlank { card.word + " · " + target.label }, null)
            if (count == Vocabulary.LIMIT) break

            var result = follow(mark, card.word, allowDetail = true)
            if (result is Progress.Detail) {
                if (!Vocabulary.confirms(result.frame, target)) break
                ready()
                val detail = read() ?: break
                val go = Vocabulary.detail(detail, card.word) ?: break
                if (!Vocabulary.confirms(detail, target)) break
                val advance = tap(detail, go) ?: break
                result = follow(advance, card.word, allowDetail = false)
            }
            frame = (result as? Progress.Question)?.frame ?: break
        }
        return count
    }
}
