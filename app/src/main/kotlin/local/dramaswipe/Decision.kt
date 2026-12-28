package local.dramaswipe

import li.gkd.selector.NodeAdapter
import li.gkd.selector.Selector

const val DOUYIN = "com.ss.android.ugc.aweme"
const val CONFIRM_MS = 650L
const val COOLDOWN_MS = 12_000L

// Match detached, visible text only. No reference to a live Android node leaves the scan.
private object LabelAdapter : NodeAdapter<String>() {
    override fun getAttr(target: Any, name: String) = if (name == "text") target as String else null
    override fun getName(node: String) = "Label"
    override fun getNodeKey(node: String) = node
    override fun getParent(node: String): String? = null
    override fun getChildCount(node: String) = 0
    override fun getChild(node: String, index: Int): String? = null
}

object Rules {
    private val prompt = Selector.compile(
        "[text='上滑继续观看短剧'||text='上滑继续看短剧'||text='上滑继续看剧']"
    ).value
    private val heading = Selector.compile("[text='退出短剧'||text*='全剧免广告']").value
    private val episode = Selector.compile("[text='短剧'||text^='短剧·'||text^='短剧，']").value
    private val preview = Selector.compile("[text='点击进入直播间'||text='点击进入直播']").value
    private val waiting = Selector.compile(
        "[text*='倒计时'||text*='秒后'||text*='秒可'||text*='观看广告解锁']"
    ).value

    fun normalize(s: String) = s.filterNot { it.isWhitespace() || it == '\u200b' }
        .trimStart('↑', '⌃', '︽', '∧', '^', '⇧', '《', '〈', '▲')
    fun ready(s: String) = prompt.match(normalize(s), LabelAdapter) != null
    fun header(s: String) = heading.match(normalize(s), LabelAdapter) != null
    fun episode(s: String) = episode.match(normalize(s), LabelAdapter) != null
    fun live(s: String) = preview.match(normalize(s), LabelAdapter) != null
    fun countdown(s: String) = waiting.match(normalize(s), LabelAdapter) != null
}

data class Page(val id: Int, val width: Int, val height: Int)
data class Scan(
    val page: Page,
    var header: Boolean = false,
    var prompt: Boolean = false,
    var blocked: Boolean = false,
    var footer: Boolean = false,
    var entrance: Boolean = false
) {
    val drama get() = header || footer
    fun add(label: CharSequence?, relativeY: Float, relativeX: Float = .5f) {
        if (label.isNullOrBlank() || label.length > 70) return
        val s = label.toString()
        if (relativeY < .23f && Rules.header(s)) header = true
        if (relativeY >= .82f && Rules.ready(s)) prompt = true
        if (relativeY >= .88f && Rules.episode(s)) footer = true
        if (relativeY in .48f.. .82f && relativeX in .32f.. .68f && Rules.live(s)) entrance = true
        if (Rules.countdown(s)) blocked = true
    }

    fun signal(image: Visual = Visual()): Signal = when {
        blocked -> Signal.UNCERTAIN
        prompt -> Signal.NODES
        image.prompt -> Signal.IMAGE
        (drama || image.footer) && (entrance || image.entrance) -> Signal.LIVE
        else -> Signal.NONE
    }
}

data class Visual(val prompt: Boolean = false, val footer: Boolean = false, val entrance: Boolean = false)
enum class Signal { NONE, NODES, IMAGE, LIVE, UNCERTAIN }
enum class Step { IDLE, CONFIRM, SWIPE, HOLD }

// A decision is only a proposal. A final window recheck may still veto it.
class SwipeGate {
    private var candidate: Page? = null
    private var candidateLive = false
    private var first = 0L
    private var attemptedPage: Page? = null
    private var attemptedLive = false
    private var attempts = 0
    private var lastSwipe = -COOLDOWN_MS
    private var absentSince: Long? = null

    val tries get() = attempts

    fun interrupt() {
        candidate = null
        absentSince = null
    }

    fun dispatched(page: Page, signal: Signal, now: Long) {
        val live = signal == Signal.LIVE
        attempts = if (page == attemptedPage && live == attemptedLive) attempts + 1 else 1
        attemptedPage = page
        attemptedLive = live
        lastSwipe = now
        interrupt()
    }

    fun see(page: Page, signal: Signal, now: Long): Step {
        if (signal == Signal.UNCERTAIN) {
            interrupt()
            return Step.IDLE
        }
        if (signal == Signal.NONE) {
            candidate = null
            if (attempts > 0) {
                val since = absentSince
                if (since == null) absentSince = now
                else if (now - since >= 1500) {
                    attempts = 0
                    attemptedPage = null
                }
            }
            return Step.IDLE
        }
        absentSince = null
        // If Douyin bounced back, allow one freshly confirmed retry after the cooldown.
        val same = page == attemptedPage && (signal == Signal.LIVE) == attemptedLive
        if (now - lastSwipe < COOLDOWN_MS || (same && attempts >= 2)) return Step.HOLD
        if (candidate != page || candidateLive != (signal == Signal.LIVE) || now - first > 3500L) {
            candidate = page
            candidateLive = signal == Signal.LIVE
            first = now
            return Step.CONFIRM
        }
        if (now - first < CONFIRM_MS) return Step.CONFIRM
        candidate = null
        return Step.SWIPE
    }
}
