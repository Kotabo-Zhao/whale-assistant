@file:Suppress("DEPRECATION")

package io.deepseekharness.mobile.accessibility

import android.app.Dialog
import android.app.UiAutomation
import android.graphics.Color
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.deepseekharness.mobile.MainActivity
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Intent
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Proposal
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Resolution
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Uses only the test's own dialog. No system access setting, other app or network is involved. */
@RunWith(AndroidJUnit4::class)
class PersonalGuideDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val ui by lazy { inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) }

    private fun <T> onMain(work: () -> T): T {
        val result = AtomicReference<Result<T>>()
        inst.runOnMainSync { result.set(runCatching(work)) }
        return result.get().getOrThrow()
    }

    private fun await(description: String, ready: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 7_000
        do {
            if (ready()) return
            Thread.sleep(70)
        } while (SystemClock.elapsedRealtime() < until)
        fail(description)
    }

    private fun <T> ownRoot(block: (AccessibilityNodeInfo) -> T): T {
        val root = checkNotNull(ui.rootInActiveWindow)
        try {
            check(root.packageName?.toString() == app.packageName)
            check(root.findAccessibilityNodeInfosByText("Guide fixture").isNotEmpty())
            return block(root)
        } finally { root.recycle() }
    }

    /** A newly shown dialog can still be moving. Never retry a press or weaken the bounds check. */
    private fun settledFrame(read: () -> Frame): Frame {
        var last: Frame? = null
        var identical = 0
        await("fixture window has stable content and coordinates") {
            val next = runCatching(read).getOrNull()
            identical = if (next != null && next == last) identical + 1 else 0
            last = next
            identical >= 2
        }
        return checkNotNull(last)
    }

    @Test fun singleNestedLabelCanBeReviewedButNotChangedOrAmbiguousRows() {
        val count = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var dialog: Dialog
            lateinit var title: TextView
            lateinit var tabText: TextView
            scenario.onActivity { activity ->
                dialog = Dialog(activity).apply {
                    requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
                    window?.setWindowAnimations(0)
                    setContentView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(Color.WHITE)
                        addView(TextView(context).apply { text = "Guide fixture" })
                        addView(android.widget.FrameLayout(context).apply {
                            setOnClickListener { count.incrementAndGet() }
                            addView(LinearLayout(context).apply {
                                title = TextView(context).apply { text = "Class"; gravity = Gravity.CENTER }
                                addView(title)
                            })
                        })
                        addView(LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            contentDescription = "Library"
                            setOnClickListener { count.addAndGet(1000) }
                            addView(android.widget.FrameLayout(context).apply {
                                addView(android.view.View(context).apply { visibility = android.view.View.INVISIBLE },32,32)
                                addView(android.widget.ImageView(context),32,32)
                            }, 32, 32)
                            tabText = TextView(context).apply { text = "Library" }
                            addView(tabText)
                        })
                        addView(LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            setOnClickListener { count.addAndGet(10) }
                            addView(TextView(context).apply { text = "First" })
                            addView(TextView(context).apply { text = "Second" })
                        })
                        addView(LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            setOnClickListener { count.addAndGet(100) }
                            addView(TextView(context).apply { text = "新学" })
                            addView(TextView(context).apply { text = "0/1 组" })
                        })
                    })
                    show()
                }
            }
            try {
                fun frame() = ownRoot { GuideNodes.snapshot(it, 8L) { true } }
                await("test rows") { runCatching { frame().targets.any { it.label == "Class" } }.getOrDefault(false) }
                val first = settledFrame(::frame)
                val target = first.targets.single { it.label == "Class" }
                assertTrue(target.canPress)
                val library = first.targets.single { it.label == "Library" }
                assertTrue(library.canPress)
                onMain { tabText.text = "Archive" }
                await("changed tab") { frame().targets.any { it.label == "Archive" } }
                assertFalse(ownRoot { GuideNodes.perform(it, first, Resolution.Review(library)) { true } })
                assertFalse(frame().targets.single { it.label == "Library" }.canPress)
                assertFalse(target.shareable)
                assertFalse(first.targets.single { it.label == "First" }.canPress)
                assertTrue(first.targets.single { it.label == "新学" }.canPress)
                assertFalse(first.targets.any { it.label.contains("0/1") })
                val click = Resolution.Review(target)
                assertTrue(ownRoot { GuideNodes.perform(it, first, click) { true } })
                await("single callback") { count.get() == 1 }
                onMain { title.text = "Fresh" }
                await("changed title") { frame().targets.any { it.label == "Fresh" } }
                assertFalse(ownRoot { GuideNodes.perform(it, first, click) { true } })
                assertEquals(1, count.get())
            } finally { onMain { dialog.dismiss() } }
        }
    }

    @Test fun nativeLabelsReviewedClickScrollAndSensitiveRejection() {
        val count = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var dialog: Dialog
            lateinit var note: TextView
            lateinit var payment: Button
            lateinit var scroll: ScrollView
            scenario.onActivity { activity ->
                dialog = Dialog(activity).apply {
                    requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
                    window?.setWindowAnimations(0)
                    setContentView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(Color.WHITE)
                        addView(TextView(context).apply { text = "Guide fixture"; setTextColor(Color.BLACK) })
                        addView(Button(context).apply {
                            text = "Find"; isAllCaps = false; setOnClickListener { count.incrementAndGet() }
                        })
                        addView(Button(context).apply { text = "Delete"; isAllCaps = false })
                        addView(Button(context).apply { text = "Open dialog"; isAllCaps = false })
                        addView(Button(context).apply { text = "Dialog delete"; isAllCaps = false })
                        payment = Button(context).apply { text = "支付宝" }
                        addView(payment)
                        note = TextView(context).apply { text = "移动支付的发展史" }
                        addView(note)
                        scroll = ScrollView(context).apply {
                            addView(LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                repeat(18) { row -> addView(TextView(context).apply {
                                    text = "Test section $row"
                                    minHeight = (48 * resources.displayMetrics.density).toInt()
                                }) }
                            })
                        }
                        addView(scroll, -1, (138 * resources.displayMetrics.density).toInt())
                    })
                    show()
                    window?.setLayout((resourcesHeight(activity) * .75).toInt(), -2)
                }
            }
            try {
                await("own dialog ready") { runCatching { ownRoot { it.isVisibleToUser } }.getOrDefault(false) }
                fun frame() = ownRoot { GuideNodes.snapshot(it, 2L) { true } }
                val initial = settledFrame(::frame)
                assertTrue(initial.targets.any { it.label == "Find" && it.canPress && it.shareable })
                assertFalse(initial.targets.any { it.label == "Delete" || it.label == "Dialog delete" })
                assertTrue(initial.targets.any { it.label == "Open dialog" && it.canPress })
                val press = FreefallProtocol.resolve(initial, Intent.Find("Find", true), Mode.ASSIST, null, 100L, false)
                assertTrue(press is Resolution.Review)
                val approval = Proposal(initial, (press as Resolution.Review).target, 100L)
                assertTrue(approval.valid(initial, Mode.ASSIST, 120L))
                assertFalse(ownRoot { GuideNodes.perform(it, initial, press) { false } })
                assertEquals(0, count.get())
                onMain { note.text = "移动支付的发展与应用" }
                await("passive text refreshed") { frame().version != initial.version }
                val fresh = frame()
                val checked = checkNotNull(approval.refresh(fresh, Mode.ASSIST, 200L))
                assertTrue(ownRoot { GuideNodes.perform(it, fresh, Resolution.Review(checked.target)) {
                    checked.valid(fresh, Mode.ASSIST, 200L)
                } })
                await("reviewed click arrived") { count.get() == 1 }
                val current = frame()
                val move = FreefallProtocol.resolve(current, Intent.Scroll(1f), Mode.ASSIST, null, 300L, false)
                assertTrue(move is Resolution.Move)
                assertTrue(ownRoot { GuideNodes.perform(it, current, move) { true } })
                await("scroll arrived") { onMain { scroll.scrollY > 0 } }
                await("stale frame revoked") { !approval.valid(frame(), Mode.ASSIST, 400L) }
                onMain { payment.text = "确认支付" }
                await("payment control blocks the same article") {
                    runCatching { frame() }.exceptionOrNull() is SensitiveGuideFrame
                }
                onMain { payment.text = "支付宝" }
                await("article usable again") { runCatching { frame() }.isSuccess }
                onMain { note.text = "密码" }
                await("sensitive label visible") {
                    runCatching { ownRoot { it.findAccessibilityNodeInfosByText("密码").isNotEmpty() } }.getOrDefault(false)
                }
                assertTrue(runCatching { frame() }.exceptionOrNull() is SensitiveGuideFrame)
            } finally { onMain { dialog.dismiss() } }
        }
    }

    private fun resourcesHeight(activity: MainActivity) = activity.resources.displayMetrics.run { minOf(widthPixels, heightPixels) }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    @Test fun floatingPanelPreviewAndOneTapUseOnlyAppWindowsAndAFakeLocator() = panelRun(false)

    @Test fun localQuickNavigationAndNumberedTargetsUseTheCurrentWindow() = panelRun(true)

    private fun panelRun(quick: Boolean) {
        val taps = AtomicInteger()
        val requests = AtomicInteger()
        val closed = AtomicInteger()
        val target = FreefallProtocol.Target(1, "Search", FreefallProtocol.Box(90, 720, 240, 858), listOf(1), true, true)
        val lower = target.copy(ref = 2, path = listOf(2), box = FreefallProtocol.Box(90, 930, 240, 1020))
        val original = Frame(FreefallProtocol.Window(app.packageName, 5), "unchanged", listOf(target), controlVersion = "guarded")
        val shown = java.util.concurrent.atomic.AtomicReference(original)
        val screen = object : GuideScreen {
            override fun read(valid: () -> Boolean) = shown.get()
            override fun act(frame: Frame, result: Resolution, approved: Proposal?, mode: Mode, valid: () -> Boolean): Boolean {
                if (result is Resolution.Move) {
                    check(valid() && approved == null && mode == Mode.ASSIST && result.pages == 1f)
                    return shown.compareAndSet(frame, frame.copy(version = "next", targets = listOf(target.copy(label = "Playlist"))))
                }
                check(valid() && result is Resolution.Review && approved?.valid(frame, mode, SystemClock.elapsedRealtime()) == true)
                check(result.target == if (taps.get() == 0) target else lower)
                taps.incrementAndGet()
                return true
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var overlay: GuideOverlay
            scenario.onActivity { activity ->
                overlay = GuideOverlay(activity, screen, Mode.ASSIST, true, false, { closed.incrementAndGet() },
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL, activity.window.decorView.windowToken,
                    quickNavigation = quick,
                    locate = { share, _ -> requests.incrementAndGet(); share.point("point #1") })
                check(overlay.start())
            }
            try {
                val panel = GuideOverlay::class.java.getDeclaredField("container").apply { isAccessible = true }.get(overlay) as View
                fun button(name: String) = descendants(panel).firstOrNull { it is TextView && it.text.toString() == name && it.isClickable }
                fun click(name: String) {
                    await("display and click $name") { onMain { button(name)?.performClick() == true } }
                }
                fun type(command: String) {
                    await("compass attached") { onMain { descendants(panel).filterIsInstance<GuideCompass>().firstOrNull()?.performClick() == true } }
                    onMain {
                        val edit = descendants(panel).filterIsInstance<EditText>().first()
                        edit.setText(command)
                        edit.onEditorAction(EditorInfo.IME_ACTION_SEND)
                    }
                }
                type("Search")
                await("the keyboard action highlights a plain label") { onMain {
                    descendants(panel).filterIsInstance<TextView>().any { it.text.contains("Here · Search") }
                } }
                assertEquals(0, taps.get())
                click("Hide")
                await("open the editor again") { onMain {
                    descendants(panel).filterIsInstance<GuideCompass>().firstOrNull()?.performClick() == true
                } }
                onMain {
                    val editor = descendants(panel).filterIsInstance<EditText>().first()
                    assertEquals(View.VISIBLE, button("Page up")?.let { (it.parent as View).visibility })
                    editor.setText("Search")
                    assertEquals(View.GONE, button("Page up")?.let { (it.parent as View).visibility })
                    assertEquals(View.VISIBLE, button("Tap")?.visibility)
                    assertNotNull(button("Find"))
                }
                click("Tap")
                if (quick) {
                    await("direct navigation") { taps.get() == 1 }
                    click("Hide")
                    shown.set(original.copy(targets = listOf(lower, target)))
                    type("tap Search")
                    click("2")
                    await("picked control still requires review") { onMain { button("Tap once") != null } }
                    assertEquals(1, taps.get())
                    click("Tap once")
                    await("selected lower control") { taps.get() == 2 }
                    click("Hide")
                    shown.set(original.copy(scroll = FreefallProtocol.ScrollArea(emptyList(),
                        FreefallProtocol.Box(0, 120, 600, 1250), 30, 40)))
                    type("find Playlist")
                    click("Look below")
                    await("same query after one page") { onMain {
                        descendants(panel).filterIsInstance<TextView>().any { it.text.contains("Here · Playlist") }
                    } }
                    assertEquals(2, taps.get())
                    assertEquals(0, requests.get())
                    click("Stop")
                    assertEquals(1, closed.get())
                    return@use
                }
                await("review required") { onMain { button("Tap once") != null } }
                assertEquals(0, taps.get())
                click("Tap once")
                await("one approved press") { taps.get() == 1 }
                click("Hide")
                type("Which opens a search?")
                click("Preview")
                await("preview matches") {
                    onMain { descendants(panel).filterIsInstance<TextView>().any { it.text.contains("· Search") } }
                }
                assertEquals(0, requests.get())
                click("Share once")
                await("guide marker shown") { onMain {
                    descendants(panel).filterIsInstance<TextView>().any { it.text.contains("Here · Search") }
                } }
                assertEquals(1, requests.get())
                assertEquals(1, taps.get())
                assertNull(onMain { button("Tap once") })
                click("Stop")
                assertEquals(1, closed.get())
                assertFalse(onMain { panel.isAttachedToWindow })
            } finally { onMain { overlay.stop() } }
        }
    }
}
