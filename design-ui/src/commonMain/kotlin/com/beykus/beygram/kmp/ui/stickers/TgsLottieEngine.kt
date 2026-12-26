package com.beykus.beygram.kmp.ui.stickers

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

// ---------------------------------------------------------------------------
// Minimal zero-dependency JSON parser for Lottie / TGS documents
// ---------------------------------------------------------------------------

private sealed interface JVal {
    data class Obj(val map: Map<String, JVal>) : JVal
    data class Arr(val list: List<JVal>) : JVal
    data class Num(val value: Double) : JVal
    data class Str(val value: String) : JVal
    data class Bool(val value: Boolean) : JVal
    data object Null : JVal
}

private fun JVal?.asObj(): Map<String, JVal>? = (this as? JVal.Obj)?.map
private fun JVal?.asArr(): List<JVal>? = (this as? JVal.Arr)?.list
private fun JVal?.asFloat(default: Float = 0f): Float = (this as? JVal.Num)?.value?.toFloat() ?: default
private fun JVal?.asInt(default: Int = 0): Int = (this as? JVal.Num)?.value?.toInt() ?: default
private fun JVal?.asBool(default: Boolean = false): Boolean = when (this) {
    is JVal.Bool -> value
    is JVal.Num -> value != 0.0
    else -> default
}
private fun JVal?.asStr(): String? = (this as? JVal.Str)?.value

private class JsonReader(private val src: String) {
    private var pos = 0

    fun parse(): JVal {
        skipWs()
        val v = readValue()
        skipWs()
        return v
    }

    private fun skipWs() {
        while (pos < src.length && src[pos].isWhitespace()) pos++
    }

    private fun readValue(): JVal {
        skipWs()
        if (pos >= src.length) error("Unexpected EOF")
        return when (val ch = src[pos]) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> JVal.Str(readString())
            't' -> { expect("true"); JVal.Bool(true) }
            'f' -> { expect("false"); JVal.Bool(false) }
            'n' -> { expect("null"); JVal.Null }
            '-', in '0'..'9' -> readNumber()
            else -> error("Unexpected char '$ch' at $pos")
        }
    }

    private fun readObject(): JVal.Obj {
        pos++ // '{'
        skipWs()
        val map = LinkedHashMap<String, JVal>()
        if (pos < src.length && src[pos] == '}') {
            pos++
            return JVal.Obj(map)
        }
        while (true) {
            skipWs()
            if (pos >= src.length || src[pos] != '"') error("Expected string key at $pos")
            val key = readString()
            skipWs()
            if (pos >= src.length || src[pos] != ':') error("Expected ':' at $pos")
            pos++
            map[key] = readValue()
            skipWs()
            if (pos >= src.length) error("Unterminated object")
            when (src[pos]) {
                ',' -> pos++
                '}' -> { pos++; return JVal.Obj(map) }
                else -> error("Expected ',' or '}' at $pos")
            }
        }
    }

    private fun readArray(): JVal.Arr {
        pos++ // '['
        skipWs()
        val list = ArrayList<JVal>()
        if (pos < src.length && src[pos] == ']') {
            pos++
            return JVal.Arr(list)
        }
        while (true) {
            list.add(readValue())
            skipWs()
            if (pos >= src.length) error("Unterminated array")
            when (src[pos]) {
                ',' -> pos++
                ']' -> { pos++; return JVal.Arr(list) }
                else -> error("Expected ',' or ']' at $pos")
            }
        }
    }

    private fun readString(): String {
        pos++ // '"'
        val sb = StringBuilder()
        while (pos < src.length) {
            val ch = src[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= src.length) error("Unterminated escape")
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) error("Invalid unicode escape")
                            sb.append(src.substring(pos, pos + 4).toInt(16).toChar())
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                }
                else -> sb.append(ch)
            }
        }
        error("Unterminated string")
    }

    private fun readNumber(): JVal.Num {
        val start = pos
        if (src[pos] == '-') pos++
        while (pos < src.length && (src[pos] in '0'..'9' || src[pos] == '.' || src[pos] == 'e' || src[pos] == 'E' || src[pos] == '+' || src[pos] == '-')) {
            if ((src[pos] == '+' || src[pos] == '-') && src[pos - 1] != 'e' && src[pos - 1] != 'E') break
            pos++
        }
        return JVal.Num(src.substring(start, pos).toDouble())
    }

    private fun expect(lit: String) {
        if (!src.startsWith(lit, pos)) error("Expected '$lit' at $pos")
        pos += lit.length
    }
}

// ---------------------------------------------------------------------------
// Lottie data model & keyframe interpolation
// ---------------------------------------------------------------------------

class TgsLottieAnimation internal constructor(
    val width: Float,
    val height: Float,
    val frameRate: Float,
    val inPoint: Float,
    val outPoint: Float,
    internal val layers: List<LottieLayer>,
    internal val precomps: Map<String, List<LottieLayer>>,
) {
    // Parent relationships do not change between frames; prepare them once per parsed document.
    internal val drawLayers = prepareLayers(layers)
    internal val drawPrecomps = precomps.mapValues { (_, children) -> prepareLayers(children) }
    val totalFrames: Float get() = (outPoint - inPoint).coerceAtLeast(1f)
    val durationMs: Long get() = ((totalFrames / frameRate.coerceAtLeast(1f)) * 1000f).toLong().coerceAtLeast(16L)
}

internal data class Keyframe<T>(
    val time: Float,
    val start: T,
    val end: T,
    val hold: Boolean,
    val outX: Float,
    val outY: Float,
    val inX: Float,
    val inY: Float,
)

internal sealed interface AnimProp<T> {
    data class Static<T>(val value: T) : AnimProp<T>
    data class Keyframed<T>(val keyframes: List<Keyframe<T>>) : AnimProp<T>
}

internal data class Vec2(val x: Float, val y: Float)

internal data class BezierShape(
    val closed: Boolean,
    val vertices: List<Vec2>,
    val inTangents: List<Vec2>,
    val outTangents: List<Vec2>,
)

internal data class LayerTransform(
    val anchor: AnimProp<Vec2>,
    val position: AnimProp<Vec2>,
    val scale: AnimProp<Vec2>,
    val rotation: AnimProp<Float>,
    val opacity: AnimProp<Float>,
)

internal sealed interface ShapeItem {
    data class Group(val items: List<ShapeItem>, val transform: LayerTransform?) : ShapeItem
    data class PathShape(val shape: AnimProp<BezierShape>) : ShapeItem
    data class RectShape(val position: AnimProp<Vec2>, val size: AnimProp<Vec2>, val radius: AnimProp<Float>) : ShapeItem
    data class EllipseShape(val position: AnimProp<Vec2>, val size: AnimProp<Vec2>) : ShapeItem
    data class Fill(val color: AnimProp<Color>, val opacity: AnimProp<Float>, val evenOdd: Boolean) : ShapeItem
    data class Stroke(
        val color: AnimProp<Color>,
        val opacity: AnimProp<Float>,
        val width: AnimProp<Float>,
        val cap: StrokeCap,
        val join: StrokeJoin,
    ) : ShapeItem
    data class GradientFill(
        val radial: Boolean,
        val startPoint: AnimProp<Vec2>,
        val endPoint: AnimProp<Vec2>,
        val opacity: AnimProp<Float>,
        val colorStopsCount: Int,
        val stops: AnimProp<FloatArray>,
        val evenOdd: Boolean,
    ) : ShapeItem
    data class Trim(val start: AnimProp<Float>, val end: AnimProp<Float>, val offset: AnimProp<Float>) : ShapeItem
}

internal sealed interface LottieLayer {
    val index: Int
    val parent: Int?
    val inPoint: Float
    val outPoint: Float
    val startTime: Float
    val timeStretch: Float
    val hidden: Boolean
    val transform: LayerTransform

    data class ShapeLayer(
        override val index: Int,
        override val parent: Int?,
        override val inPoint: Float,
        override val outPoint: Float,
        override val startTime: Float,
        override val timeStretch: Float,
        override val hidden: Boolean,
        override val transform: LayerTransform,
        val shapes: List<ShapeItem>,
    ) : LottieLayer

    data class PrecompLayer(
        override val index: Int,
        override val parent: Int?,
        override val inPoint: Float,
        override val outPoint: Float,
        override val startTime: Float,
        override val timeStretch: Float,
        override val hidden: Boolean,
        override val transform: LayerTransform,
        val refId: String,
    ) : LottieLayer

    data class NullLayer(
        override val index: Int,
        override val parent: Int?,
        override val inPoint: Float,
        override val outPoint: Float,
        override val startTime: Float,
        override val timeStretch: Float,
        override val hidden: Boolean,
        override val transform: LayerTransform,
    ) : LottieLayer
}

fun parseTgsLottie(jsonText: String): TgsLottieAnimation? = try {
    val root = JsonReader(jsonText).parse().asObj() ?: return null
    val w = root["w"].asFloat(512f).coerceAtLeast(1f)
    val h = root["h"].asFloat(512f).coerceAtLeast(1f)
    val fr = root["fr"].asFloat(60f).coerceAtLeast(1f)
    val ip = root["ip"].asFloat(0f)
    val op = root["op"].asFloat(60f).coerceAtLeast(ip + 1f)
    val precomps = LinkedHashMap<String, List<LottieLayer>>()
    root["assets"].asArr()?.forEach { assetVal ->
        val obj = assetVal.asObj() ?: return@forEach
        val id = obj["id"].asStr() ?: return@forEach
        val assetLayers = obj["layers"].asArr()?.mapNotNull(::parseLayer).orEmpty()
        if (assetLayers.isNotEmpty()) precomps[id] = assetLayers
    }
    val layers = root["layers"].asArr()?.mapNotNull(::parseLayer).orEmpty()
    TgsLottieAnimation(w, h, fr, ip, op, layers, precomps)
} catch (_: Exception) {
    null
}

private fun parseLayer(node: JVal): LottieLayer? {
    val obj = node.asObj() ?: return null
    val ty = obj["ty"].asInt(-1)
    val ind = obj["ind"].asInt(0)
    val parent = obj["parent"]?.let { (it as? JVal.Num)?.value?.toInt() }
    val ip = obj["ip"].asFloat(0f)
    val op = obj["op"].asFloat(9999f)
    val st = obj["st"].asFloat(0f)
    val sr = obj["sr"].asFloat(1f).let { if (it == 0f) 1f else it }
    val hd = obj["hd"].asBool(false)
    val ks = parseTransform(obj["ks"])
    return when (ty) {
        0 -> obj["refId"].asStr()?.let { refId ->
            LottieLayer.PrecompLayer(ind, parent, ip, op, st, sr, hd, ks, refId)
        }
        3 -> LottieLayer.NullLayer(ind, parent, ip, op, st, sr, hd, ks)
        4 -> LottieLayer.ShapeLayer(
            ind, parent, ip, op, st, sr, hd, ks,
            obj["shapes"].asArr()?.mapNotNull(::parseShapeItem).orEmpty(),
        )
        else -> null
    }
}

private fun parseTransform(node: JVal?): LayerTransform {
    val obj = node.asObj() ?: emptyMap()
    return LayerTransform(
        anchor = parseVec2Prop(obj["a"], Vec2(0f, 0f)),
        position = parseVec2Prop(obj["p"], Vec2(0f, 0f)),
        scale = parseVec2Prop(obj["s"], Vec2(100f, 100f)),
        rotation = parseScalarProp(obj["r"], 0f),
        opacity = parseScalarProp(obj["o"], 100f),
    )
}

private fun parseShapeItem(node: JVal): ShapeItem? {
    val obj = node.asObj() ?: return null
    if (obj["hd"].asBool(false)) return null
    return when (obj["ty"].asStr()) {
        "gr" -> {
            val raw = obj["it"].asArr().orEmpty()
            var tr: LayerTransform? = null
            val children = ArrayList<ShapeItem>()
            for (item in raw) {
                val itemObj = item.asObj() ?: continue
                if (itemObj["ty"].asStr() == "tr") tr = parseTransform(item)
                else parseShapeItem(item)?.let(children::add)
            }
            ShapeItem.Group(children, tr)
        }
        "sh" -> ShapeItem.PathShape(parseBezierProp(obj["ks"]))
        "rc" -> ShapeItem.RectShape(
            position = parseVec2Prop(obj["p"], Vec2(0f, 0f)),
            size = parseVec2Prop(obj["s"], Vec2(0f, 0f)),
            radius = parseScalarProp(obj["r"], 0f),
        )
        "el" -> ShapeItem.EllipseShape(
            position = parseVec2Prop(obj["p"], Vec2(0f, 0f)),
            size = parseVec2Prop(obj["s"], Vec2(0f, 0f)),
        )
        "fl" -> ShapeItem.Fill(
            color = parseColorProp(obj["c"]),
            opacity = parseScalarProp(obj["o"], 100f),
            evenOdd = obj["r"].asInt(1) == 2,
        )
        "st" -> ShapeItem.Stroke(
            color = parseColorProp(obj["c"]),
            opacity = parseScalarProp(obj["o"], 100f),
            width = parseScalarProp(obj["w"], 1f),
            cap = when (obj["lc"].asInt(2)) {
                1 -> StrokeCap.Butt
                3 -> StrokeCap.Square
                else -> StrokeCap.Round
            },
            join = when (obj["lj"].asInt(2)) {
                1 -> StrokeJoin.Miter
                3 -> StrokeJoin.Bevel
                else -> StrokeJoin.Round
            },
        )
        "gf" -> {
            val g = obj["g"].asObj() ?: emptyMap()
            val count = g["p"].asInt(2).coerceAtLeast(1)
            ShapeItem.GradientFill(
                radial = obj["t"].asInt(1) == 2,
                startPoint = parseVec2Prop(obj["s"], Vec2(0f, 0f)),
                endPoint = parseVec2Prop(obj["e"], Vec2(0f, 0f)),
                opacity = parseScalarProp(obj["o"], 100f),
                colorStopsCount = count,
                stops = parseFloatArrayProp(g["k"]),
                evenOdd = obj["r"].asInt(1) == 2,
            )
        }
        "tm" -> ShapeItem.Trim(
            start = parseScalarProp(obj["s"], 0f),
            end = parseScalarProp(obj["e"], 100f),
            offset = parseScalarProp(obj["o"], 0f),
        )
        else -> null
    }
}

private fun <T> parseAnimProp(node: JVal?, default: T, decodeValue: (JVal?) -> T): AnimProp<T> {
    val obj = node.asObj() ?: return AnimProp.Static(default)
    val k = obj["k"] ?: return AnimProp.Static(default)
    val animated = obj["a"].asBool(false) || (k is JVal.Arr && k.list.firstOrNull()?.asObj()?.containsKey("t") == true)
    if (!animated) return AnimProp.Static(decodeValue(k))
    val arr = k.asArr() ?: return AnimProp.Static(default)
    val frames = ArrayList<Keyframe<T>>(arr.size)
    for (idx in arr.indices) {
        val kf = arr[idx].asObj() ?: continue
        val t = kf["t"].asFloat(0f)
        val sVal = kf["s"]?.let(decodeValue) ?: default
        val nextStart = arr.getOrNull(idx + 1)?.asObj()?.get("s")?.let(decodeValue)
        val eVal = kf["e"]?.let(decodeValue) ?: nextStart ?: sVal
        val hold = kf["h"].asBool(false)
        val (ox, oy) = parseEasingPoint(kf["o"], 0f, 0f)
        val (ix, iy) = parseEasingPoint(kf["i"], 1f, 1f)
        frames.add(Keyframe(t, sVal, eVal, hold, ox, oy, ix, iy))
    }
    return if (frames.isEmpty()) AnimProp.Static(default) else AnimProp.Keyframed(frames)
}

private fun parseEasingPoint(node: JVal?, defX: Float, defY: Float): Pair<Float, Float> {
    val obj = node.asObj() ?: return defX to defY
    val x = obj["x"].let { if (it is JVal.Arr) it.list.firstOrNull().asFloat(defX) else it.asFloat(defX) }
    val y = obj["y"].let { if (it is JVal.Arr) it.list.firstOrNull().asFloat(defY) else it.asFloat(defY) }
    return x to y
}

private fun parseScalarProp(node: JVal?, default: Float): AnimProp<Float> =
    parseAnimProp(node, default) { v ->
        when (v) {
            is JVal.Num -> v.value.toFloat()
            is JVal.Arr -> v.list.firstOrNull().asFloat(default)
            else -> default
        }
    }

private fun parseVec2Prop(node: JVal?, default: Vec2): AnimProp<Vec2> {
    // Handle separate-dimensions position { "s": true, "x": ..., "y": ... } safely
    val obj = node.asObj()
    if (obj != null && obj["s"].asBool(false) && (obj.containsKey("x") || obj.containsKey("y"))) {
        val xProp = parseScalarProp(obj["x"], default.x)
        val yProp = parseScalarProp(obj["y"], default.y)
        if (xProp is AnimProp.Static && yProp is AnimProp.Static) {
            return AnimProp.Static(Vec2(xProp.value, yProp.value))
        }
        val times = (
            (xProp as? AnimProp.Keyframed)?.keyframes?.map { it.time }.orEmpty() +
                (yProp as? AnimProp.Keyframed)?.keyframes?.map { it.time }.orEmpty()
            ).distinct().sorted()
        if (times.isNotEmpty()) {
            val frames = times.indices.map { idx ->
                val t0 = times[idx]
                val t1 = times.getOrNull(idx + 1) ?: t0
                Keyframe(
                    time = t0,
                    start = Vec2(evalScalar(xProp, t0), evalScalar(yProp, t0)),
                    end = Vec2(evalScalar(xProp, t1), evalScalar(yProp, t1)),
                    hold = false,
                    outX = 0f,
                    outY = 0f,
                    inX = 1f,
                    inY = 1f,
                )
            }
            return AnimProp.Keyframed(frames)
        }
    }
    return parseAnimProp(node, default) { v ->
        val arr = v.asArr() ?: return@parseAnimProp default
        Vec2(arr.getOrNull(0).asFloat(default.x), arr.getOrNull(1).asFloat(default.y))
    }
}

private fun parseColorProp(node: JVal?): AnimProp<Color> =
    parseAnimProp(node, Color.Transparent) { v ->
        val arr = v.asArr() ?: return@parseAnimProp Color.Transparent
        val rRaw = arr.getOrNull(0).asFloat(0f)
        val gRaw = arr.getOrNull(1).asFloat(0f)
        val bRaw = arr.getOrNull(2).asFloat(0f)
        val aRaw = arr.getOrNull(3).asFloat(1f)
        val scale = if (rRaw > 1f || gRaw > 1f || bRaw > 1f) 1f / 255f else 1f
        val alphaScale = if (aRaw > 1f) 1f / 255f else 1f
        Color(
            red = (rRaw * scale).coerceIn(0f, 1f),
            green = (gRaw * scale).coerceIn(0f, 1f),
            blue = (bRaw * scale).coerceIn(0f, 1f),
            alpha = (aRaw * alphaScale).coerceIn(0f, 1f),
        )
    }

private fun parseFloatArrayProp(node: JVal?): AnimProp<FloatArray> =
    parseAnimProp(node, FloatArray(0)) { v ->
        val arr = v.asArr() ?: return@parseAnimProp FloatArray(0)
        FloatArray(arr.size) { i -> arr[i].asFloat(0f) }
    }

private fun parseBezierProp(node: JVal?): AnimProp<BezierShape> {
    val empty = BezierShape(false, emptyList(), emptyList(), emptyList())
    return parseAnimProp(node, empty) { v ->
        val target = (v.asArr()?.firstOrNull() ?: v).asObj() ?: return@parseAnimProp empty
        val closed = target["c"].asBool(false)
        val vertices = parseVecList(target["v"])
        val inT = parseVecList(target["i"])
        val outT = parseVecList(target["o"])
        BezierShape(closed, vertices, inT, outT)
    }
}

private fun parseVecList(node: JVal?): List<Vec2> =
    node.asArr()?.map { pair ->
        val p = pair.asArr()
        Vec2(p?.getOrNull(0).asFloat(0f), p?.getOrNull(1).asFloat(0f))
    }.orEmpty()

// ---------------------------------------------------------------------------
// Evaluation & rendering
// ---------------------------------------------------------------------------

private fun <T> evalProp(prop: AnimProp<T>, frame: Float, lerp: (T, T, Float) -> T): T = when (prop) {
    is AnimProp.Static -> prop.value
    is AnimProp.Keyframed -> {
        val frames = prop.keyframes
        if (frames.isEmpty()) error("Empty keyframes")
        if (frame <= frames.first().time) frames.first().start
        else if (frame >= frames.last().time) frames.last().start
        else {
            var idx = 0
            while (idx < frames.lastIndex && frame >= frames[idx + 1].time) idx++
            val kf = frames[idx]
            val nextTime = frames.getOrNull(idx + 1)?.time ?: kf.time
            if (kf.hold || nextTime <= kf.time) kf.start
            else {
                val rawT = ((frame - kf.time) / (nextTime - kf.time)).coerceIn(0f, 1f)
                val eased = solveCubicBezierY(rawT, kf.outX, kf.outY, kf.inX, kf.inY)
                lerp(kf.start, kf.end, eased)
            }
        }
    }
}

private fun evalScalar(prop: AnimProp<Float>, frame: Float): Float =
    evalProp(prop, frame) { a, b, t -> a + (b - a) * t }

private fun evalVec2(prop: AnimProp<Vec2>, frame: Float): Vec2 =
    evalProp(prop, frame) { a, b, t -> Vec2(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t) }

private fun evalColor(prop: AnimProp<Color>, frame: Float): Color =
    evalProp(prop, frame) { a, b, t ->
        Color(
            red = (a.red + (b.red - a.red) * t).coerceIn(0f, 1f),
            green = (a.green + (b.green - a.green) * t).coerceIn(0f, 1f),
            blue = (a.blue + (b.blue - a.blue) * t).coerceIn(0f, 1f),
            alpha = (a.alpha + (b.alpha - a.alpha) * t).coerceIn(0f, 1f),
        )
    }

private fun evalBezier(prop: AnimProp<BezierShape>, frame: Float): BezierShape =
    evalProp(prop, frame) { a, b, t ->
        if (a.vertices.size != b.vertices.size) if (t < 0.5f) a else b
        else BezierShape(
            closed = a.closed,
            vertices = a.vertices.indices.map { i -> lerpVec2(a.vertices[i], b.vertices[i], t) },
            inTangents = a.inTangents.indices.map { i -> lerpVec2(a.inTangents[i], b.inTangents.getOrElse(i) { Vec2(0f, 0f) }, t) },
            outTangents = a.outTangents.indices.map { i -> lerpVec2(a.outTangents[i], b.outTangents.getOrElse(i) { Vec2(0f, 0f) }, t) },
        )
    }

private fun evalFloatArray(prop: AnimProp<FloatArray>, frame: Float): FloatArray =
    evalProp(prop, frame) { a, b, t ->
        if (a.size != b.size) a
        else FloatArray(a.size) { i -> a[i] + (b[i] - a[i]) * t }
    }

private fun lerpVec2(a: Vec2, b: Vec2, t: Float) = Vec2(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

private fun solveCubicBezierY(x: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
    if (x <= 0f) return 0f
    if (x >= 1f) return 1f
    if (x1 == y1 && x2 == y2) return x
    var t = x
    for (iter in 0 until 6) {
        val currentX = cubic(t, x1, x2) - x
        val deriv = cubicDeriv(t, x1, x2)
        if (abs(deriv) < 1e-5f) break
        t = (t - currentX / deriv).coerceIn(0f, 1f)
    }
    return cubic(t, y1, y2).coerceIn(0f, 1f)
}

private fun cubic(t: Float, p1: Float, p2: Float): Float {
    val u = 1f - t
    return 3f * u * u * t * p1 + 3f * u * t * t * p2 + t * t * t
}

private fun cubicDeriv(t: Float, p1: Float, p2: Float): Float {
    val u = 1f - t
    return 3f * u * u * p1 + 6f * u * t * (p2 - p1) + 3f * t * t * (1f - p2)
}

fun DrawScope.drawTgsFrame(animation: TgsLottieAnimation, frame: Float) {
    val scale = minOf(size.width / animation.width, size.height / animation.height)
    val dx = (size.width - animation.width * scale) / 2f
    val dy = (size.height - animation.height * scale) / 2f
    withTransform({
        translate(dx, dy)
        scale(scale, scale, Offset.Zero)
    }) {
        drawLayers(animation.drawLayers, animation.drawPrecomps, frame, 1f, 0)
    }
}

internal data class DrawLayer(val layer: LottieLayer, val parentChain: List<LottieLayer>)

private fun prepareLayers(layers: List<LottieLayer>): List<DrawLayer> {
    val byIndex = layers.associateBy { it.index }
    return layers.map { layer -> DrawLayer(layer, collectParentChain(layer, byIndex)) }
}

private fun DrawScope.drawLayers(
    layers: List<DrawLayer>,
    precomps: Map<String, List<DrawLayer>>,
    frame: Float,
    parentAlpha: Float,
    depth: Int,
) {
    // Untrusted precomp graphs may reference themselves. Bound traversal even for malformed TGS.
    if (depth >= 32) return
    for (i in layers.lastIndex downTo 0) {
        val prepared = layers[i]
        val layer = prepared.layer
        if (layer.hidden || frame < layer.inPoint || frame >= layer.outPoint) continue
        val chain = prepared.parentChain
        var alphaAcc = parentAlpha
        val matrix = Matrix()
        for (node in chain) {
            val anchor = evalVec2(node.transform.anchor, frame)
            val pos = evalVec2(node.transform.position, frame)
            val scl = evalVec2(node.transform.scale, frame)
            val rot = evalScalar(node.transform.rotation, frame)
            val op = (evalScalar(node.transform.opacity, frame) / 100f).coerceIn(0f, 1f)
            alphaAcc *= op
            matrix.translate(pos.x, pos.y, 0f)
            if (rot != 0f) matrix.rotateZ(rot)
            matrix.scale(scl.x / 100f, scl.y / 100f, 1f)
            matrix.translate(-anchor.x, -anchor.y, 0f)
        }
        if (alphaAcc <= 0.001f) continue
        withTransform({ transform(matrix) }) {
            when (layer) {
                is LottieLayer.NullLayer -> Unit
                is LottieLayer.PrecompLayer -> {
                    val subLayers = precomps[layer.refId].orEmpty()
                    val localFrame = (frame - layer.startTime) / layer.timeStretch
                    drawLayers(subLayers, precomps, localFrame, alphaAcc, depth + 1)
                }
                is LottieLayer.ShapeLayer -> drawShapeItems(layer.shapes, frame, alphaAcc)
            }
        }
    }
}

private fun collectParentChain(layer: LottieLayer, byIndex: Map<Int, LottieLayer>): List<LottieLayer> {
    val result = ArrayList<LottieLayer>(4)
    var cur: LottieLayer? = layer
    var guard = 0
    while (guard++ < 32) {
        val current = cur ?: break
        if (result.any { it === current }) break
        result.add(current)
        cur = current.parent?.let(byIndex::get)
    }
    result.reverse()
    return result
}

private fun DrawScope.drawShapeItems(items: List<ShapeItem>, frame: Float, parentAlpha: Float) {
    val paths = ArrayList<Path>()
    var trim: ShapeItem.Trim? = null
    for (item in items) {
        when (item) {
            is ShapeItem.Trim -> trim = item
            is ShapeItem.PathShape -> paths.add(evalBezier(item.shape, frame).toComposePath())
            is ShapeItem.RectShape -> paths.add(rectPath(evalVec2(item.position, frame), evalVec2(item.size, frame), evalScalar(item.radius, frame)))
            is ShapeItem.EllipseShape -> paths.add(ellipsePath(evalVec2(item.position, frame), evalVec2(item.size, frame)))
            is ShapeItem.Group -> {
                val tr = item.transform
                if (tr == null) {
                    drawShapeItems(item.items, frame, parentAlpha)
                } else {
                    val anchor = evalVec2(tr.anchor, frame)
                    val pos = evalVec2(tr.position, frame)
                    val scl = evalVec2(tr.scale, frame)
                    val rot = evalScalar(tr.rotation, frame)
                    val op = (evalScalar(tr.opacity, frame) / 100f).coerceIn(0f, 1f)
                    val grpAlpha = parentAlpha * op
                    if (grpAlpha > 0.001f) {
                        withTransform({
                            translate(pos.x, pos.y)
                            if (rot != 0f) rotate(rot, Offset.Zero)
                            scale(scl.x / 100f, scl.y / 100f, Offset.Zero)
                            translate(-anchor.x, -anchor.y)
                        }) {
                            drawShapeItems(item.items, frame, grpAlpha)
                        }
                    }
                }
            }
            is ShapeItem.Fill -> {
                val color = evalColor(item.color, frame)
                val alpha = (parentAlpha * (evalScalar(item.opacity, frame) / 100f)).coerceIn(0f, 1f)
                val combined = combinePaths(paths, item.evenOdd)
                drawPath(combined, color.copy(alpha = color.alpha * alpha), style = Fill)
            }
            is ShapeItem.Stroke -> {
                val color = evalColor(item.color, frame)
                val alpha = (parentAlpha * (evalScalar(item.opacity, frame) / 100f)).coerceIn(0f, 1f)
                val width = evalScalar(item.width, frame).coerceAtLeast(0f)
                if (width > 0f) {
                    val combined = combinePaths(paths, evenOdd = false)
                    val targetPath = applyTrim(combined, trim, frame)
                    drawPath(
                        targetPath,
                        color.copy(alpha = color.alpha * alpha),
                        style = Stroke(width = width, cap = item.cap, join = item.join),
                    )
                }
            }
            is ShapeItem.GradientFill -> {
                val start = evalVec2(item.startPoint, frame)
                val end = evalVec2(item.endPoint, frame)
                val alpha = (parentAlpha * (evalScalar(item.opacity, frame) / 100f)).coerceIn(0f, 1f)
                val stopValues = evalFloatArray(item.stops, frame)
                val brush = buildGradientBrush(item.radial, start, end, item.colorStopsCount, stopValues)
                if (brush != null) {
                    val combined = combinePaths(paths, item.evenOdd)
                    drawPath(combined, brush = brush, alpha = alpha, style = Fill)
                }
            }
        }
    }
}

private fun buildGradientBrush(
    radial: Boolean,
    start: Vec2,
    end: Vec2,
    count: Int,
    raw: FloatArray,
): Brush? {
    if (count < 2 || raw.size < count * 4) return null
    val stops = ArrayList<Pair<Float, Color>>(count)
    for (i in 0 until count) {
        val base = i * 4
        val pos = raw[base].coerceIn(0f, 1f)
        val r = raw[base + 1].coerceIn(0f, 1f)
        val g = raw[base + 2].coerceIn(0f, 1f)
        val b = raw[base + 3].coerceIn(0f, 1f)
        stops.add(pos to Color(r, g, b, 1f))
    }
    val sorted = stops.sortedBy { it.first }.toTypedArray()
    return if (radial) {
        val radius = kotlin.math.hypot(end.x - start.x, end.y - start.y).coerceAtLeast(1f)
        Brush.radialGradient(*sorted, center = Offset(start.x, start.y), radius = radius)
    } else {
        Brush.linearGradient(*sorted, start = Offset(start.x, start.y), end = Offset(end.x, end.y))
    }
}

private fun combinePaths(paths: List<Path>, evenOdd: Boolean): Path = Path().apply {
    fillType = if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero
    for (p in paths) addPath(p)
}

private fun applyTrim(path: Path, trim: ShapeItem.Trim?, frame: Float): Path {
    if (trim == null) return path
    val s = (evalScalar(trim.start, frame) / 100f).coerceIn(0f, 1f)
    val e = (evalScalar(trim.end, frame) / 100f).coerceIn(0f, 1f)
    val o = ((evalScalar(trim.offset, frame) % 360f) / 360f)
    if (abs(s - 0f) < 1e-4f && abs(e - 1f) < 1e-4f) return path
    val measure = PathMeasure()
    measure.setPath(path, false)
    val len = measure.length
    if (len <= 0f) return path
    val startPct = ((minOf(s, e) + o) % 1f + 1f) % 1f
    val endPct = ((maxOf(s, e) + o) % 1f + 1f) % 1f
    val out = Path()
    if (startPct <= endPct) {
        measure.getSegment(startPct * len, endPct * len, out, true)
    } else {
        measure.getSegment(startPct * len, len, out, true)
        measure.getSegment(0f, endPct * len, out, true)
    }
    return out
}

private fun BezierShape.toComposePath(): Path = Path().apply {
    if (vertices.isEmpty()) return@apply
    moveTo(vertices[0].x, vertices[0].y)
    for (i in 1 until vertices.size) {
        val prev = vertices[i - 1]
        val curr = vertices[i]
        val o = outTangents.getOrElse(i - 1) { Vec2(0f, 0f) }
        val inp = inTangents.getOrElse(i) { Vec2(0f, 0f) }
        if (o.x == 0f && o.y == 0f && inp.x == 0f && inp.y == 0f) {
            lineTo(curr.x, curr.y)
        } else {
            cubicTo(prev.x + o.x, prev.y + o.y, curr.x + inp.x, curr.y + inp.y, curr.x, curr.y)
        }
    }
    if (closed && vertices.size > 1) {
        val last = vertices.last()
        val first = vertices.first()
        val o = outTangents.getOrElse(vertices.lastIndex) { Vec2(0f, 0f) }
        val inp = inTangents.getOrElse(0) { Vec2(0f, 0f) }
        if (o.x == 0f && o.y == 0f && inp.x == 0f && inp.y == 0f) {
            lineTo(first.x, first.y)
        } else {
            cubicTo(last.x + o.x, last.y + o.y, first.x + inp.x, first.y + inp.y, first.x, first.y)
        }
        close()
    }
}

private fun rectPath(center: Vec2, size: Vec2, radius: Float): Path = Path().apply {
    val left = center.x - size.x / 2f
    val top = center.y - size.y / 2f
    val r = radius.coerceIn(0f, minOf(size.x, size.y) / 2f)
    if (r > 0f) addRoundRect(RoundRect(left, top, left + size.x, top + size.y, CornerRadius(r, r)))
    else addRect(Rect(left, top, left + size.x, top + size.y))
}

private fun ellipsePath(center: Vec2, size: Vec2): Path = Path().apply {
    addOval(Rect(center.x - size.x / 2f, center.y - size.y / 2f, center.x + size.x / 2f, center.y + size.y / 2f))
}
