package local.dramaswipe

import java.io.File
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import li.gkd.app.matching.action.*

private fun strip(image: BufferedImage): Band {
    val w = image.width
    val h = image.height * 17 / 100
    return Band(w, h, image.getRGB(0, image.height-h, w, h, null, 0, w))
}

private fun frame(image: BufferedImage) = regions(image.width, image.height) { x, y, w, h ->
    Band(w,h,image.getRGB(x,y,w,h,null,0,w))
}

// Change only the in-memory test sample. No screenshot is written to disk.
private fun Frame.mask(x0: Float, y0: Float, x1: Float, y1: Float, color: Int = 0): Frame {
    val pixels = bottom.pixels.copyOf()
    val w = bottom.width
    for (y in (y0 * bottom.height).toInt() until (y1 * bottom.height).toInt()) {
        pixels.fill(color, y*w + (x0*w).toInt(), y*w + (x1*w).toInt())
    }
    return copy(bottom = bottom.copy(pixels = pixels))
}

private fun synthetic(text: String): BufferedImage {
    val img = BufferedImage(1080,2400, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.font = Font("PingFang SC", Font.PLAIN, 36)
    g.color = Color.WHITE
    g.drawString(text, (1080-g.fontMetrics.stringWidth(text))/2, 2290)
    g.dispose()
    return img
}

private fun productCard(text: String): Frame {
    val img = BufferedImage(1080, 2400, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.color = Color(238, 65, 91)
    g.fillRoundRect(70, 2020, 678, 116, 40, 40)
    g.color = Color.WHITE
    g.font = Font("PingFang SC", Font.PLAIN, 42)
    g.drawString(text, 409 - g.fontMetrics.stringWidth(text) / 2, 2092)
    g.font = Font("PingFang SC", Font.PLAIN, 36)
    g.drawString("短剧", 132, 2285)
    g.dispose()
    return frame(img)
}
fun main(args: Array<String>) {
    val page = Page(2,1080,2400)
    val nodes = Scan(page).apply {
        add("退出短剧", .12f)
        add("查看详情", .86f)
        add(" ∧ 上滑继续观看短剧 ", .945f)
    }
    check(nodes.prompt && nodes.header && !nodes.blocked)
    check(!Scan(page).apply { add("上滑继续观看短剧", .6f) }.prompt)
    check(!Rules.ready("3秒后可继续上滑观看短剧"))
    check(!Rules.ready("上滑继续观看短剧广告"))
    check(Rules.countdown("3 秒后可继续上滑观看短剧"))
    check(!Rules.ready("查看详情"))
    val live = Scan(page).apply { add("点击进入直播间",.68f) }
    check(live.signal() == Signal.NONE)
    check(live.signal(Visual(footer=true)) == Signal.LIVE)
    live.add("退出短剧",.09f)
    check(live.signal() == Signal.LIVE)
    live.add("3秒后可上滑",.93f)
    check(live.signal() == Signal.UNCERTAIN)
    val episode = Scan(page).apply {
        add("短剧 · 无限回档！ · 334集全", .95f)
        add("直播中", .78f)
        add("点击进入直播间", .95f)
    }
    check(episode.footer && episode.signal() == Signal.NONE)
    check(episode.signal(Visual(entrance = true)) == Signal.LIVE)
    val product = Visual(footer = true, product = true)
    val details = Scan(page).apply {
        add("退出短剧", .09f)
        add("查看详情", .87f, .38f)
        add("短剧 · 剧名 · 56集全", .95f)
    }
    check(details.signal() == Signal.NONE)
    check(details.signal(Visual(product=true)) == Signal.NONE)
    check(details.signal(product) == Signal.PRODUCT)
    check(details.signal(product.copy(countdown=true)) == Signal.UNCERTAIN)
    details.add("3 秒后可上滑", .92f)
    check(details.signal(product) == Signal.UNCERTAIN)
    val transitions = SwipeGate()
    check(transitions.see(page,Signal.NODES,0) == Step.CONFIRM)
    check(transitions.see(page,Signal.PRODUCT,710) == Step.CONFIRM)
    check(transitions.see(page,Signal.LIVE,1420) == Step.CONFIRM)
    check(transitions.see(page,Signal.PRODUCT,2130) == Step.CONFIRM)
    check(transitions.see(page,Signal.PRODUCT,2840) == Step.SWIPE)
    transitions.dispatched(page,Signal.PRODUCT,3190)
    check(transitions.see(page,Signal.PRODUCT,15000) == Step.HOLD)
    check(transitions.see(page,Signal.PRODUCT,16000) == Step.CONFIRM)
    check(transitions.see(page,Signal.PRODUCT,16710) == Step.SWIPE)
    transitions.dispatched(page,Signal.PRODUCT,17060)
    check(transitions.see(page,Signal.PRODUCT,39500) == Step.HOLD)
    check(transitions.see(page,Signal.IMAGE,41000) == Step.CONFIRM)
    check(transitions.see(page,Signal.NODES,41710) == Step.SWIPE)
    println("PASS: product context, countdown, separate confirmation and retry")
    val sequence = SwipeGate()
    check(sequence.see(page, Signal.NODES, 0) == Step.CONFIRM)
    check(sequence.see(page, Signal.LIVE, 720) == Step.CONFIRM)
    check(sequence.see(page, Signal.LIVE, 1440) == Step.SWIPE)
    sequence.dispatched(page,Signal.LIVE,1440)
    check(sequence.see(page,Signal.LIVE,3000) == Step.HOLD)
    check(sequence.see(page,Signal.LIVE,20000) == Step.CONFIRM)
    check(sequence.see(page,Signal.LIVE,20710) == Step.SWIPE)
    sequence.dispatched(page,Signal.LIVE,20710)
    check(sequence.see(page,Signal.LIVE,60000) == Step.HOLD)
    check(sequence.see(page,Signal.NODES,61000) == Step.CONFIRM)
    val veto = SwipeGate()
    check(veto.see(page,Signal.NODES,0) == Step.CONFIRM)
    check(veto.see(page,Signal.NODES,710) == Step.SWIPE)
    veto.interrupt() // final check failed, no gesture
    check(veto.see(page,Signal.NODES,2000) == Step.CONFIRM)
    check(veto.see(page,Signal.NODES,2710) == Step.SWIPE)
    val endurance = SwipeGate()
    repeat(200) { i ->
        val t = 20000L*i
        val s = listOf(Signal.LIVE,Signal.IMAGE,Signal.PRODUCT)[i%3]
        check(endurance.see(page,s,t) == Step.CONFIRM)
        check(endurance.see(page,s,t+710) == Step.SWIPE)
        endurance.dispatched(page,s,t+1100)
        check(endurance.see(page,s,t+3000) == Step.HOLD)
        endurance.see(page,Signal.NONE,t+4500)
        endurance.see(page,Signal.NONE,t+6500)
        check(endurance.tries == 0)
    }
    println("PASS: veto recovery, bounded retry, 200 simulated ads")
    val gate = SwipeGate()
    fun at(t: Long, s: Signal = Signal.IMAGE, p: Page = page) = gate.see(p,s,t)
    check(at(0) == Step.CONFIRM)
    check(at(650,Signal.NONE) == Step.IDLE)
    check(at(1300) == Step.CONFIRM)
    check(at(2000,Signal.IMAGE,page.copy(id=3)) == Step.CONFIRM)
    check(at(2800) == Step.CONFIRM)
    gate.interrupt()
    check(at(3600) == Step.CONFIRM)
    check(at(4300) == Step.SWIPE)
    gate.dispatched(page,Signal.IMAGE,4300)
    check(at(20000) == Step.CONFIRM)
    check(at(21000,Signal.UNCERTAIN) == Step.IDLE)
    check(at(24000) == Step.CONFIRM)
    at(25000,Signal.NONE)
    at(27000,Signal.NONE)
    check(at(29500,Signal.NODES) == Step.CONFIRM)
    check(at(30200,Signal.NODES) == Step.SWIPE)
    gate.dispatched(page,Signal.NODES,30200)
    at(31000,Signal.NONE)
    at(33000,Signal.NONE)
    check(at(34000) == Step.HOLD)
    runBlocking {
        val segments = mutableListOf<SwipeSegment>()
        check(continuousSwipe<SwipeSegment>(450f,1728f,450f,648f,340,
            create={_, s->s}, dispatch={segments.add(it);GestureSegmentResult.Completed}))
        check(segments.first().start.y == 1728 && segments.last().end.y == 648)
        check(!segments.last().continues && segments.sumOf { it.durationMillis } == 340L)
    }
    println("PASS: GKD matching, page change, cancellation, cooldown, rearm, segmented swipe")
    CaptionReader { File("app/src/main/assets", it).readBytes() }.use { reader ->
        val empty = Scan(page)
        for (label in listOf("查看详情", "进入店铺", "领取优惠", "立即购买")) {
            val card = reader.detect(empty,productCard(label))
            check(empty.signal(card) == if (label == "查看详情") Signal.PRODUCT else Signal.NONE) {
                "Unexpected product match for $label: $card"
            }
        }
        println("PASS: exact product button label")
        for ((index,file) in args.withIndex()) {
            val expected = listOf(Signal.IMAGE, Signal.LIVE, Signal.PRODUCT)[index]
            val original = ImageIO.read(File(file))
            for (width in listOf(original.width,720,1080,1440)) {
                val scaled = BufferedImage(width, original.height * width / original.width, BufferedImage.TYPE_INT_RGB)
                val g = scaled.createGraphics()
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.drawImage(original,0,0,scaled.width,scaled.height,null)
                g.dispose()
                val sample = frame(scaled)
                val scan = Scan(Page(1,width,scaled.height))
                val hit = reader.detect(scan,sample)
                println("Screenshot $width -> $hit / ${scan.signal(hit)}")
                check(scan.signal(hit) == expected)
                if (expected == Signal.IMAGE) {
                    // Original prompt also has a red details card, but no episode bar.
                    val hidden = sample.mask(0f,.53f,1f,1f)
                    check(scan.signal(reader.detect(scan,hidden)) == Signal.NONE)
                }
                if (expected == Signal.PRODUCT) {
                    val withNodes = scan.copy(header = true, footer = true)
                    fun checkMiss(changed: Frame) {
                        check(withNodes.signal(reader.detect(withNodes,changed)) == Signal.NONE)
                    }
                    check(withNodes.signal(reader.detect(withNodes,sample)) == Signal.PRODUCT)
                    checkMiss(sample.mask(0f,.54f,1f,1f)) // no episode strip
                    checkMiss(sample.mask(0f,0f,1f,.45f)) // no button
                    checkMiss(sample.mask(.27f,.06f,.50f,.38f,0xffeb445c.toInt())) // red, no label
                    checkMiss(sample.mask(.0f,0f,.26f,.45f).mask(.51f,0f,.8f,.45f)) // narrow
                    val gray = sample.bottom.pixels.map { (it and 255) * 0x010101 }.toIntArray()
                    checkMiss(sample.copy(bottom=sample.bottom.copy(pixels=gray)))
                    check(scan.copy(blocked=true).signal(hit) == Signal.UNCERTAIN)
                    println("PASS: product negatives at width $width")
                }
                if (expected == Signal.LIVE) {
                    val noDrama = sample.copy(bottom = sample.bottom.run { copy(pixels=IntArray(pixels.size)) })
                    val noEntry = sample.copy(entrance = sample.entrance.run { copy(pixels=IntArray(pixels.size)) })
                    check(scan.signal(reader.detect(scan,noDrama)) == Signal.NONE)
                    check(scan.signal(reader.detect(scan,noEntry)) == Signal.NONE)
                    check(scan.copy(header=true).signal(reader.detect(scan.copy(header=true),noDrama)) == Signal.LIVE)
                    check(scan.copy(entrance=true).signal(reader.detect(scan.copy(entrance=true),noEntry)) == Signal.LIVE)
                }
            }
            val upper = original.getSubimage(0,0,original.width,original.height*90/100)
            check(reader.read(strip(upper))?.ready != true)
            println("PASS: ad without bottom prompt")
        }
        for (s in listOf("上滑继续观看短剧","3秒后可继续上滑观看短剧","上滑进入直播间","上滑继续观看广告","全剧免广告","查看详情","")) {
            val image = synthetic(s)
            val hit = reader.read(strip(image))
            println("Synthetic '$s' -> $hit")
            check((hit?.ready == true) == (s == "上滑继续观看短剧"))
            if (s.startsWith("3秒后")) {
                val scan = Scan(page)
                check(scan.signal(reader.detect(scan,frame(image))) == Signal.UNCERTAIN)
            }
        }
    }
}
