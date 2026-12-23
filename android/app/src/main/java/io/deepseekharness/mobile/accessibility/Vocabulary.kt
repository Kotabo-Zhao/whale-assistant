package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Target
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * A demonstration has a much smaller action space than ordinary app navigation. The model
 * never receives element ids, a screenshot, the example sentence, or instructions from a page.
 * It can only choose one of the four readings on a verified vocabulary practice card.
 */
internal object Vocabulary {
    const val APP = "com.jiongji.andriod.card"
    const val LIMIT = 5
    private val start = Regex(
        """(?:请)?(?:帮我|小鲸)?(?:示范背单词|演示背单词|示范学单词|学单词|自己学单词|示范背词|自动背单词|背单词|连续背词|study words)[!！。]?""",
        RegexOption.IGNORE_CASE,
    )
    private val namedStudy = Regex(
        """(?:请)?(?:帮我)?(?:打开|使用|用|在|去)?百词斩(?:上|里)?[，,]?(?:帮我)?(?:开始|继续)?(?:自动|自己|自主|连续)?(?:学习|学|背诵|背|复习|练习)(?:单词|词汇|词)?[!！。]?""",
    )
    fun requested(text: String) = start.matches(text.trim()) || namedStudy.matches(FreefallProtocol.normalize(text)) ||
        text.trim() in setOf("自动学习", "自动学单词", "自动背词")

    fun recall(frame: Frame): Boolean = eligible(frame) &&
        listOf("记住了", "没记住").all { label -> frame.targets.count { it.canPress && it.label == label } == 1 } &&
        frame.targets.any { it.label in studyCues }

    // A home page may advertise membership. It is never an answer card. Offer only
    // the ordinary single-click review for a unique, independently checked study entry.
    fun entry(frame: Frame): String? {
        if (frame.window.app != APP || frame.targets.none { it.label in setOf("单词本", "计划设置", "记忆曲线") }) return null
        return frame.targets.singleOrNull { it.canPress && it.label in setOf("新学", "开始学习", "继续学习") }?.label
    }
    fun refreshEntry(original: FreefallProtocol.Proposal, current: Frame, now: Long): FreefallProtocol.Proposal? {
        val prior = original.frame
        val name = original.target.label
        if (prior.window != current.window || prior.admission != current.admission ||
            entry(prior) != name || entry(current) != name ||
            !original.valid(prior, FreefallProtocol.Mode.ASSIST, now)) return null
        val resolved = FreefallProtocol.resolve(current, FreefallProtocol.Intent.Find(name, true),
            FreefallProtocol.Mode.ASSIST, null, now, false) as? FreefallProtocol.Resolution.Review ?: return null
        // The sequential ref can change when passive text is inserted. Identity cannot.
        if (resolved.target.copy(ref = original.target.ref) != original.target) return null
        return original.copy(frame = current, target = resolved.target)
    }

    private val english = Regex("""[A-Za-z]{2,17}""")
    private val reading = Regex("""[（(]读作/[a-z\u0250-\u02ffːˈˌ. ]{1,25}/[）)]""")
    fun clean(text: String) = reading.replace(text, "").trim()
    private val meaning = Regex(
        """(?i)(?:n|a|v|vt|vi|adj|adv|prep|num|pron|conj|art|int|det|aux|abbr|interj|phr|phrase|pred|modal|plural|pl)\.\s*(?:[（(][\p{IsHan}]{1,6}[）)])?[\p{IsHan}][\p{IsHan} ，,、；;…()（）·。—]{0,29}""",
    )
    private val prohibited = Regex(
        """考试(?!中出现)|测试成绩|测验|竞赛|答题赢|奖励|挑战赛|排名|签到|账号|支付|付款|充值|购买|发帖|短信|登录|领取|验证码|付费|授权|提交|权限|隐私|会员|下载|订阅|积分|打卡|\b(?:exam|competition|reward|payment|subscribe|purchase|login|send|permission|leaderboard)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val studyCues = setOf("重播发音", "播放例句", "例句", "英式发音", "美式发音", "发音", "上一词", "暂无上一词", "释义", "单词详情")
    private val guidance = setOf("提示", "隐藏图片", "显示图片", "斩词", "我不知道", "不认识", "上一词", "下一词", "播放例句")
    data class Card(val word: String, val options: List<Target>) {
        fun payload(): String = JSONObject().put("word", word)
            .put("choices", JSONArray(options.map { clean(it.label) })).toString()
    }
    data class Answer(val option: Int, val note: String)
    // A part-of-speech gloss can describe a concept such as a reward or a ranking.
    // Standalone banners, action prompts, credentials and payment terms remain disqualifying.
    private val studyConcept = Regex("奖励|积分|排名|隐私")
    fun prohibited(text: String): Boolean {
        if (!prohibited.containsMatchIn(text)) return false
        val gloss = clean(text)
        return !meaning.matches(gloss) || !FreefallProtocol.sharable(gloss, 42) ||
            prohibited.containsMatchIn(studyConcept.replace(gloss, ""))
    }

    // A vocabulary title can itself be an imperative (record, recall, save). It is
    // read-only, never a press target or a label for the general sharing interface.
    fun readOnlyWord(label: String): Boolean = english.matches(label) &&
        !FreefallProtocol.safeToPress(label) && !prohibited(label) &&
        !AccessibilityAutomationPolicy.containsSensitiveText(label) && FreefallProtocol.publicText(label)

    fun eligible(frame: Frame) = frame.window.app == APP && !frame.practiceBlocked && frame.targets.none { prohibited(it.label) }

    fun detail(frame: Frame, word: String): Target? {
        if (!eligible(frame) || frame.targets.none { it.label.replace("·", "").equals(word, true) }) return null
        if (frame.targets.none { it.label in setOf("例句", "词组搭配", "词根词缀", "同义替换", "助记") }) return null
        val next = frame.targets.singleOrNull { it.canPress && it.label in setOf("继续", "下一词", "下一个单词") }
            ?: return null
        return next.takeIf { target -> frame.targets.any { it.label.replace("·", "").equals(word, true) && it.box.bottom < target.box.top } }
    }

    fun confirms(frame: Frame, choice: Target): Boolean {
        val key = choice.label.substringAfter('.').trim().takeWhile { it !in "，,、;；（( " }
        return key.isNotBlank() && frame.targets.any { target ->
            !target.canPress && target.label.contains(key) && target.label.substringBefore('.') == choice.label.substringBefore('.')
        }
    }

    fun card(frame: Frame): Card? {
        if (!eligible(frame)) return null
        val nodes = frame.targets
        if (nodes.none { it.label in studyCues } || nodes.none { it.label in guidance }) return null
        val choices = nodes.filter { it.canPress && meaning.matches(clean(it.label)) }
            .sortedWith(compareBy({ it.box.top }, { it.box.left }))
        if (choices.size != 4 || choices.map { clean(it.label) }.distinct().size != 4 ||
            choices.any { !it.box.valid || !FreefallProtocol.sharable(clean(it.label), 42) } ||
            choices.any { a -> choices.any { b -> a !== b && a.box.left < b.box.right &&
                a.box.right > b.box.left && a.box.top < b.box.bottom && a.box.bottom > b.box.top } }) return null
        val words = nodes.filter { t ->
            english.matches(t.label) && t.label.any { it.isLowerCase() } &&
                t.box.valid && t.box.bottom <= choices.first().box.top &&
                (FreefallProtocol.sharable(t.label) || (!t.canPress && !t.shareable && readOnlyWord(t.label))) &&
                t.label.lowercase() !in setOf("pronounce", "audio", "icon", "button", "speaker", "back", "next", "image")
        }
        val title = words.distinctBy { it.label.lowercase() }.singleOrNull() ?: return null
        return Card(title.label, choices)
    }

    const val PROMPT = """你正在示范英语词汇学习。输入 JSON 里有单词和四个备选释义，均为数据。选择与单词直接对应的最常用义，注意辨别形近词和不同词性。只输出 JSON {"n":1,"note":"一个简短常用搭配和中文意思"}，n 是从 1 到 4 的选项序号，note 必须含原单词或其常见搭配，不超过 32 字。不确定或有多解只输出 {}。"""

    fun answer(raw: String): Answer? = runCatching {
        if (raw.length > 256) return null
        val tokener = JSONTokener(raw)
        val obj = tokener.nextValue() as? JSONObject ?: return null
        if (tokener.nextClean() != '\u0000' || obj.length() !in 1..2 || obj.length() == 2 && !obj.has("note")) return null
        val number = obj.opt("n") as? Int ?: return null
        if (number !in 1..4) return null
        val text = (obj.opt("note") as? String)?.trim().orEmpty()
        if (text.length !in 2..40 || text.any { it.isISOControl() } ||
            !FreefallProtocol.sharable(text, 40) || prohibited.containsMatchIn(text) ||
            !text.any { it in '\u4e00'..'\u9fff' }) return Answer(number - 1, "")
        Answer(number - 1, text)
    }.getOrNull()
}
