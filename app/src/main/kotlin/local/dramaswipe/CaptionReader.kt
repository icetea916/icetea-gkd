package local.dramaswipe

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

// Both regions come from the same screenshot. No full frame leaves the callback.
data class Band(val width: Int, val height: Int, val pixels: IntArray)
data class Frame(val bottom: Band, val entrance: Band)

fun regions(w: Int, h: Int, crop: (Int, Int, Int, Int) -> Band): Frame {
    val bottom = h * 17 / 100
    // Exclude the animated equalizer to the left of the live preview label.
    return Frame(crop(0, h - bottom, w, bottom),
        crop(w * 365 / 1000, h * 55 / 100, w * 36 / 100, h * 26 / 100))
}
data class Reading(val text: String, val confidence: Float) {
    val ready get() = confidence >= .86f && Rules.ready(text)
}
private data class Line(val left: Int, val top: Int, val right: Int, val bottom: Int)

private fun gray(rgb: Int) =
    ((rgb shr 16 and 255) * 77 + (rgb shr 8 and 255) * 150 + (rgb and 255) * 29) shr 8

// Find compact rows of bright lettering. Use width-relative glyph sizes since the
// status and navigation bars change the vertical location across devices.
private fun Band.labelRows(screen: Int, footer: Boolean): List<Line> {
    val left = if (footer) screen * 117 / 1000 else 0
    val right = if (footer) screen * 198 / 1000 else width
    val span = right - left
    val threshold = if (footer) 178 else 232
    fun white(i: Int): Boolean {
        val c = pixels[i]
        return minOf(c and 255, (c shr 8) and 255, (c shr 16) and 255) >= threshold
    }
    val rows = mutableListOf<Line>()
    var first = -1
    var last = -1
    fun finish() {
        val h = last - first + 1
        if (first < 0 || h !in (screen * .019).toInt()..(screen * .064).toInt()) return
        var l = right
        var r = left
        for (x in left until right) {
            var ink = 0
            for (y in first..last) if (white(y * width + x)) ink++
            if (ink >= 2) {
                l = minOf(l, x)
                r = maxOf(r, x)
            }
        }
        if (r - l < span * .58) return
        val ratio = (r - l + 1).toFloat() / h
        if (footer && ratio !in 1.45f..2.85f || !footer && ratio !in 5f..9.6f) return
        val pad = maxOf(2, h / 5)
        rows += Line(maxOf(0,l-pad),maxOf(0,first-pad),minOf(width,r+pad+1),minOf(height,last+pad+1))
    }
    for (y in (if (footer) height / 3 else 0) until height) {
        var ink = 0
        var dark = 0
        for (x in left until right) {
            val i = y * width + x
            if (white(i)) ink++
            if (footer && gray(pixels[i]) < 105) dark++
        }
        if (ink >= maxOf(3,span / 28) && ink < span * .84 && (!footer || dark >= span / 4)) {
            if (first == -1) first = y
            last = y
        } else if (first >= 0 && y - last > maxOf(2,screen / 300)) {
            finish()
            first = -1
        }
    }
    finish()
    return rows.sortedBy { abs((it.top + it.bottom) / 2 - height * (if (footer) .68 else .5)) }.take(2)
}

// The product CTA sits above the episode bar, entirely inside the existing bottom
// crop. Look for a wide red button with a centred white label, not red video pixels.
private fun Band.productLabel(): Line? {
    val stride = maxOf(1, width / 150)
    val limit = height * 3 / 5
    var top = -1
    var end = -1
    for (y in 0 until limit) {
        var red = 0
        var left = width
        var right = 0
        for (x in 0 until width * 4 / 5 step stride) {
            val c = pixels[y * width + x]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            if (r >= 180 && r - g >= 90 && r - b >= 65 && b >= g - 12) {
                red++
                left = minOf(left,x)
                right = x
            }
        }
        if (red * stride >= width * .48 && left in (width * .025).toInt()..(width * .12).toInt() &&
            right in (width * .63).toInt()..(width * .75).toInt()) {
            if (top < 0) top = y
            end = y + 1
        } else if (top >= 0 && y - end > width / 160) {
            if (end - top >= width * .068) break
            top = -1
        }
    }
    if (top < 0 || end - top !in (width * .068).toInt()..(width * .14).toInt()) return null
    var l = width
    var r = 0
    var t = end
    var b = top
    for (y in top until end) for (x in width / 4 until width * 52 / 100) {
        val c = pixels[y * width + x]
        if (minOf(c and 255, (c shr 8) and 255, (c shr 16) and 255) < 205) continue
        l = minOf(l,x)
        r = maxOf(r,x)
        t = minOf(t,y)
        b = maxOf(b,y)
    }
    val h = b - t + 1
    if (h <= 0 || h < width * .026 || h > width * .055 || (r - l).toFloat() / h !in 3.2f..5.3f ||
        abs((l + r) / 2 - width * .38) > width * .035 || abs((t + b) - (top + end)) > h) return null
    val pad = maxOf(2,h / 6)
    return Line(maxOf(0,l-pad),maxOf(top,t-pad),minOf(width,r+pad+1),minOf(end,b+pad+1))
}

private fun Band.lines(): List<Line> {
    val unit = width / 1000f
    val from = width / 10
    val to = width - from
    val lit = IntArray(height)
    val dark = IntArray(height)
    for (y in 0 until height) {
        var bright = 0
        var black = 0
        for (x in from until to) {
            val luminance = gray(pixels[y * width + x])
            if (luminance > 138) bright++
            if (luminance < 70) black++
        }
        lit[y] = bright
        dark[y] = black
    }

    // Locate a single centred line on a dark band, independent of navigation-bar padding.
    val matches = mutableListOf<Line>()
    var first = -1
    var last = -1
    fun finish() {
        val h = last - first + 1
        if (first < 0 || h < 15 * unit || h > 66 * unit) return
        val columns = IntArray(width)
        for (y in first..last) for (x in from until to) {
            if (gray(pixels[y * width + x]) > 130) columns[x]++
        }
        val l = columns.indexOfFirst { it >= 2 }
        val r = columns.indexOfLast { it >= 2 }
        if (l < 0 || (r - l) !in (width * .17).toInt()..(width * .62).toInt()) return
        if (abs((l + r) / 2 - width / 2) > width * .09) return
        if ((r - l).toFloat() / h !in 5.2f..14.5f) return
        // The double-chevron glyph is separated from the first Han character by a wide gap.
        var start = l
        var blank = 0
        for (i in l..minOf(r, l + (h * 1.8).toInt())) {
            if (columns[i] == 0) blank++
            else {
                if (blank >= h * .36 && i - blank - l > h * .38) {
                    start = i
                    break
                }
                blank = 0
            }
        }
        val pad = maxOf(2, (h * .13f).roundToInt())
        matches.add(Line(start - pad, maxOf(0, first - pad), minOf(width, r + pad + 1), minOf(height, last + pad + 1)))
    }
    for (y in 0 until height) {
        if (lit[y] >= maxOf(3, width / 180) && dark[y] > (to - from) * .60) {
            if (first == -1) first = y
            last = y
        } else if (first != -1 && y - last > maxOf(2, (unit * 3).toInt())) {
            finish()
            first = -1
        }
    }
    finish()
    return matches.asReversed().take(2)
}

class CaptionReader(private val load: (String) -> ByteArray) : Closeable {
    private var session: OrtSession? = null
    private var alphabet: List<String> = emptyList()

    private fun open(): OrtSession {
        session?.let { return it }
        val ort = OrtEnvironment.getEnvironment()
        val created = OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(2)
            opts.setInterOpNumThreads(1)
            ort.createSession(load("ppocrv4.onnx"), opts)
        }
        try {
            // JNI's modified UTF-8 conversion can truncate supplementary Han characters.
            val keys = load("alphabet.txt").toString(Charsets.UTF_8)
            alphabet = listOf("") + keys.split('\n') + " "
            session = created
            return created
        } catch (e: Exception) {
            created.close()
            throw e
        }
    }

    fun read(band: Band): Reading? {
        var last: Reading? = null
        for (line in band.lines()) {
            last = recognize(band, line)
            if (last.ready || Rules.countdown(last.text)) break
        }
        return last
    }

    fun detect(scan: Scan, frame: Frame): Visual {
        if (scan.blocked) return Visual()
        val bottom = read(frame.bottom)
        if (bottom != null && Rules.countdown(bottom.text)) return Visual(countdown = true)
        if (bottom?.ready == true) return Visual(prompt = true)
        val width = frame.bottom.width
        val entry = !scan.entrance && frame.entrance.labelRows(width, false).any { line ->
            val text = recognize(frame.entrance, line, true)
            text.confidence >= .90f && Rules.live(text.text)
        }
        val live = entry || scan.entrance
        val button = if (live) null else frame.bottom.productLabel() ?: return Visual()
        val bar = (!live || !scan.drama) && frame.bottom.labelRows(width, true).any { line ->
            if (button != null && line.top <= button.bottom) return@any false
            val text = recognize(frame.bottom, line)
            text.confidence >= .92f && Rules.normalize(text.text) == "短剧"
        }
        if (button == null) return Visual(footer = bar, entrance = entry)
        if (!bar) return Visual()
        val text = recognize(frame.bottom, button, true)
        return Visual(footer = true, product = text.confidence >= .93f && Rules.normalize(text.text) == "查看详情")
    }

    private fun recognize(band: Band, line: Line, translucent: Boolean = false): Reading {
        val sess = open()
        val w = line.right - line.left
        val h = line.bottom - line.top
        val target = ((48f * w / h).roundToInt()).coerceIn(48, 768)
        val stride = ((target + 7) / 8) * 8
        val plane = stride * 48
        val input = FloatArray(plane * 3)
        // PP-OCR expects normalized CHW. Invert the white-on-black label to dark-on-white.
        for (y in 0 until 48) {
            val src = (line.top + y * h / 48) * band.width + line.left
            for (x in 0 until target) {
                val rgb = band.pixels[src + x * w / target]
                val value = if (translucent) {
                    val white = minOf(rgb and 255, (rgb shr 8) and 255, (rgb shr 16) and 255)
                    ((white - 226) * 12 + 100).coerceIn(0,255)
                } else gray(rgb)
                val v = 1f - value / 127.5f
                val j = y * stride + x
                input[j] = v
                input[j + plane] = v
                input[j + 2 * plane] = v
            }
        }
        val shape = longArrayOf(1, 3, 48, stride.toLong())
        OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(input), shape).use { tensor ->
            sess.run(mapOf(sess.inputNames.first() to tensor)).use { result ->
                val scores = result[0] as OnnxTensor
                val sizes = scores.info.shape
                val classes = sizes.last().toInt()
                check(classes == alphabet.size) { "Model alphabet mismatch" }
                val values = scores.floatBuffer
                var previous = -1
                val label = StringBuilder()
                var total = 0f
                var count = 0
                repeat(sizes[1].toInt()) {
                    var best = 0
                    var score = -Float.MAX_VALUE
                    for (j in 0 until classes) {
                        val p = values.get()
                        if (p > score) {
                            score = p
                            best = j
                        }
                    }
                    if (best != 0 && best != previous) {
                        label.append(alphabet[best])
                        total += score
                        count++
                    }
                    previous = best
                }
                return Reading(label.toString(), total / maxOf(count, 1))
            }
        }
    }

    override fun close() {
        session?.close()
        session = null
        alphabet = emptyList()
    }
}
