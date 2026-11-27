package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.storage.AppSettings
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.roundToInt

/*
 * The calculator (handoff item 362; the designer, Calculator_Mock_3). Its own file; no other
 * panel's code is shared with it.
 *
 * 1. A toolbar button (between Bookmark and Customize to start; moves and hides in Customize
 *    toolbar) drops a small panel down under the toolbar, its middle under the button; near a
 *    wall it stops 8 dp from it. Its X (top left), a tap on the button, any other toolbar
 *    button or Back closes it. A tap off it no longer does (the designer); the page works as usual.
 * 2. Closing never loses the place: only C (all) or CE (the number being typed) clears it.
 * 3. Basic: 4 x 5 keys. The Scientific switch adds three columns on the left: ( ) DEG, sin cos
 *    tan, ln log √, x² xʸ 1/x, π e n!. Every key the same size.
 * 4. Exact decimals (BigDecimal), so 0.1 + 0.2 is 0.3. Its own reader of the problem; no
 *    library. No sound and no vibration on any key.
 */

/** Every size in one place, so the designer can change the keys later (the designer: maybe less narrow and long). */
private object CalcSize {
    /*
     * One scale for everything in the panel (the designer): key widths and heights, gaps, padding,
     * the screen, the top row and every font grow by the same percentage, 9% over Build 292 (the
     * size of the designer's enlarged Basic picture). Basic and Scientific use the exact same keys and fonts;
     * Scientific only adds its three columns.
     */
    const val S = 1.09f
    val KEY_W = (44 * S).dp
    val KEY_H = (26 * S).dp
    val GAP_X = (5 * S).dp
    val GAP_Y = (6 * S).dp
    val PAD = (9 * S).dp
    val EDGE = 1.5.dp
    // 60 rather than 54 so the bigger typed numbers and the answer both fit.
    val DISPLAY_H = (60 * S).dp

    /*
     * Key words (the designer: the numbers, the symbols and the purple keys were hard to read),
     * the same in both modes. Words such as sin, log, DEG and CE were fine; they only scale.
     */
    val OP_TEXT = 21.sp
    val SYMBOL_TEXT = 18.sp
    val DOT_TEXT = 24.sp
    val DIGIT_TEXT = 17.sp
    val WORD_TEXT = (13 * S).sp

    /** The problem line on the little screen (the designer: the typed numbers were "real small"; white, not gray: the designer). */
    val PROBLEM_TEXT = 18.sp
}

private val CalcFill = Color(0xFF2C2D36)
private val CalcEdge = Color(0xFF4700B5)
private val CalcWords = Color(0xFFEDEDF3)
private val CalcSub = Color(0xFFA9AABB)
private val CalcDisplay = Color(0xFF1E1F24)
private val CalcKeyFill = Color(0xFF43444F)
private val CalcOp = Color(0xFF4700B5)
private val CalcTrack = Color(0xFF5A5B66)
private val CalcSwitchOn = Color(0xFF7F00FF)

private val BASIC = listOf(
    listOf("C", "CE", "%", "÷"),
    listOf("7", "8", "9", "×"),
    listOf("4", "5", "6", "−"),
    listOf("1", "2", "3", "+"),
    listOf("±", "0", ".", "="),
)
private val SCI = listOf(
    listOf("(", ")", "DEG"),
    listOf("sin", "cos", "tan"),
    listOf("ln", "log", "√"),
    listOf("x²", "xʸ", "1/x"),
    listOf("π", "e", "n!"),
)
private val OP_KEYS = setOf("÷", "×", "−", "+", "=")

/** Small symbols drawn bigger so they read as well as the words (the designer). */
private val SYMBOL_KEYS = setOf("%", "±", "π", "e", "√", "x²", "xʸ", "(", ")")

/**
 * The calculator's place: the problem as typed, and whether it was just worked out with =. Kept
 * in the app's memory, so closing the panel, turning the tablet or closing the note keeps it
 * (a starting pick; item 362.8 left open whether it lasts past the note). Gone when the app is closed.
 */
object CalcMemory {
    /** The problem, piece by piece: numbers ("12.5", "-3" when ± was used), operators, functions. */
    val tokens = mutableStateListOf<String>()
    var done by mutableStateOf(false)
    var degrees by mutableStateOf(true)

    /** The answer line after =, or an error message. */
    var result by mutableStateOf("")
}

/** Reads and works out the problem. Errors come back as [CalcError] with a short message. */
internal object CalcMath {
    class CalcError(message: String) : Exception(message)

    private val MC = MathContext(34, RoundingMode.HALF_EVEN)
    private val SHOWN = MathContext(15, RoundingMode.HALF_EVEN)
    private val OPS = setOf("+", "−", "×", "÷", "^")
    private val FUNCS = setOf("sin(", "cos(", "tan(", "ln(", "log(", "√(")
    private val POSTFIX = setOf("%", "²", "!", "⁻¹")

    fun isNumber(t: String) = t.isNotEmpty() && (t[0].isDigit() || t[0] == '.' || t[0] == '-')
    fun isOp(t: String) = t in OPS
    fun isFunc(t: String) = t in FUNCS
    fun isPostfix(t: String) = t in POSTFIX

    fun evaluate(tokens: List<String>, degrees: Boolean): BigDecimal {
        if (tokens.isEmpty()) throw CalcError("")
        val p = Reader(tokens, degrees)
        val v = p.expr()
        if (p.i < tokens.size) throw CalcError("Error")
        return v
    }

    private class Reader(val t: List<String>, val degrees: Boolean) {
        var i = 0
        fun peek() = t.getOrNull(i)

        /** The last value read ended in % ([postfix]). */
        var endsInPercent = false

        /** The last term was one number with % and nothing times or over it ([term]). */
        var termIsPercent = false

        fun expr(): BigDecimal {
            var v = term()
            while (true) {
                // Plus or minus a percent is that percent of what comes before it, as on phone
                // calculators: 200 + 10% is 220 (the designer).
                when (peek()) {
                    "+" -> { i++; val r = term(); v = v.add(if (termIsPercent) v.multiply(r, MC) else r, MC) }
                    "−" -> { i++; val r = term(); v = v.subtract(if (termIsPercent) v.multiply(r, MC) else r, MC) }
                    else -> return v
                }
            }
        }

        fun term(): BigDecimal {
            var v = unary()
            var single = endsInPercent
            while (true) {
                val k = peek()
                if (k == null || !(k == "×" || k == "÷" || startsValue(k))) {
                    termIsPercent = single
                    return v
                }
                single = false
                when {
                    k == "×" -> { i++; v = v.multiply(unary(), MC) }
                    k == "÷" -> {
                        i++
                        val d = unary()
                        if (d.signum() == 0) throw CalcError("Can't divide by 0")
                        v = v.divide(d, MC)
                    }
                    // Side by side is times: 2π, 3(4), (2)(3), 2sin(30).
                    else -> v = v.multiply(unary(), MC)
                }
            }
        }

        fun startsValue(k: String) = isNumber(k) || k == "π" || k == "e" || k == "(" || isFunc(k)

        fun unary(): BigDecimal {
            if (peek() == "−") {
                i++
                return unary().negate()
            }
            return power()
        }

        fun power(): BigDecimal {
            val base = postfix()
            if (peek() == "^") {
                i++
                val v = pow(base, unary())
                endsInPercent = false
                return v
            }
            return base
        }

        fun postfix(): BigDecimal {
            var v = primary()
            endsInPercent = false
            while (true) {
                if (peek() != null && isPostfix(peek()!!)) endsInPercent = peek() == "%"
                when (peek()) {
                    "%" -> { i++; v = v.divide(BigDecimal(100), MC) }
                    "²" -> { i++; v = v.multiply(v, MC) }
                    "⁻¹" -> {
                        i++
                        if (v.signum() == 0) throw CalcError("Can't divide by 0")
                        v = BigDecimal.ONE.divide(v, MC)
                    }
                    "!" -> { i++; v = factorial(v) }
                    else -> return v
                }
            }
        }

        fun primary(): BigDecimal {
            val k = peek() ?: throw CalcError("")
            i++
            return when {
                isNumber(k) -> {
                    val s = k.trimEnd('.')
                    if (s == "-" || s.isEmpty()) throw CalcError("") else BigDecimal(s)
                }
                k == "π" -> BigDecimal("3.141592653589793238462643383279503")
                k == "e" -> BigDecimal("2.718281828459045235360287471352662")
                k == "(" -> inside()
                isFunc(k) -> func(k, inside())
                else -> throw CalcError("")
            }
        }

        /** What is inside a bracket; a bracket left open at the end counts as closed. */
        fun inside(): BigDecimal {
            val v = expr()
            if (peek() == ")") i++ else if (peek() != null) throw CalcError("Error")
            return v
        }

        fun func(f: String, x: BigDecimal): BigDecimal {
            val d = x.toDouble()
            val rad = if (degrees) Math.toRadians(d) else d
            val out = when (f) {
                "sin(" -> Math.sin(rad)
                "cos(" -> Math.cos(rad)
                "tan(" -> {
                    if (Math.abs(Math.cos(rad)) < 1e-12) throw CalcError("Not a number")
                    Math.tan(rad)
                }
                "ln(" -> {
                    if (d <= 0) throw CalcError("Not a number")
                    Math.log(d)
                }
                "log(" -> {
                    if (d <= 0) throw CalcError("Not a number")
                    Math.log10(d)
                }
                "√(" -> {
                    if (d < 0) throw CalcError("Not a number")
                    Math.sqrt(d)
                }
                else -> throw CalcError("Error")
            }
            if (out.isNaN() || out.isInfinite()) throw CalcError("Not a number")
            // Rounded to 15 places, so sin(30) is exactly 0.5.
            return BigDecimal(out).round(SHOWN)
        }
    }

    fun pow(base: BigDecimal, exp: BigDecimal): BigDecimal {
        val whole = exp.stripTrailingZeros().scale() <= 0
        if (whole && exp.abs() <= BigDecimal(999)) {
            val n = exp.toInt()
            if (base.signum() == 0 && n < 0) throw CalcError("Can't divide by 0")
            return base.pow(n, MC)
        }
        val out = Math.pow(base.toDouble(), exp.toDouble())
        if (out.isNaN() || out.isInfinite()) throw CalcError("Not a number")
        return BigDecimal(out).round(SHOWN)
    }

    fun factorial(v: BigDecimal): BigDecimal {
        val whole = v.signum() >= 0 && v.stripTrailingZeros().scale() <= 0
        if (!whole || v > BigDecimal(1000)) throw CalcError("Not a number")
        var f = BigInteger.ONE
        for (k in 2..v.toInt()) f = f.multiply(BigInteger.valueOf(k.toLong()))
        return BigDecimal(f)
    }

    /** An answer for the screen: 15 places at most, commas in the whole part, E for very big or small. */
    fun show(v: BigDecimal): String {
        if (v.signum() == 0) return "0"
        val r = v.round(SHOWN).stripTrailingZeros()
        val abs = r.abs()
        if (abs >= BigDecimal("1E15") || abs < BigDecimal("1E-9")) {
            val s = String.format(java.util.Locale.US, "%.9E", r)
            val (m, e) = s.split("E")
            return m.trimEnd('0').trimEnd('.').replace("-", "−") + "E" + e.toInt()
        }
        return grouped(r.toPlainString())
    }

    /** Commas in a number's whole part, as typed (a trailing point or zeros stay). */
    fun grouped(s: String): String {
        val neg = s.startsWith("-")
        val body = if (neg) s.drop(1) else s
        val dot = body.indexOf('.')
        val whole = if (dot < 0) body else body.substring(0, dot)
        val rest = if (dot < 0) "" else body.substring(dot)
        val g = whole.reversed().chunked(3).joinToString(",").reversed()
        return (if (neg) "−" else "") + g + rest
    }

    /** The problem line. */
    fun problem(tokens: List<String>): String = tokens.joinToString("") { k ->
        when {
            isNumber(k) -> grouped(k)
            else -> k
        }
    }
}

/** What each key does to the place. */
internal object CalcKeys {
    private val m get() = CalcMemory

    fun press(key: String) {
        val t = m.tokens
        // After =, a new number starts a new problem; an operator goes on from the answer.
        if (m.done) {
            val answer = m.result
            val ok = answer.isNotEmpty() && answer.first().let { it.isDigit() || it == '−' }
            val goesOn = key in setOf("+", "−", "×", "÷", "%", "x²", "xʸ", "1/x", "n!", "±")
            m.done = false
            t.clear()
            m.result = ""
            if (goesOn && ok && !answer.contains('E')) {
                t += answer.replace(",", "").replace("−", "-")
            }
            if (key == "C" || key == "CE") return
            if (key == "±" && t.isNotEmpty()) {
                flipSign()
                return
            }
        }
        // Read after the lines above, which may have started the problem over.
        val last = t.lastOrNull()
        when (key) {
            "C" -> {
                t.clear()
                m.result = ""
            }
            "CE" -> {
                // The number being typed goes; with none, the last piece.
                if (t.isNotEmpty()) t.removeAt(t.lastIndex)
                m.result = ""
            }
            in listOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9") -> {
                if (last != null && CalcMath.isNumber(last)) {
                    t[t.lastIndex] = when (last) {
                        "0" -> key
                        "-0" -> "-$key"
                        else -> last + key
                    }
                } else {
                    t += key
                }
            }
            "." -> {
                if (last != null && CalcMath.isNumber(last)) {
                    if ('.' !in last) t[t.lastIndex] = if (last == "-") "-0." else "$last."
                } else {
                    t += "0."
                }
            }
            "±" -> flipSign()
            "+", "×", "÷" -> operator(key)
            "−" -> {
                // A minus at the start or after a bracket is a sign; after an operator it replaces it.
                if (last == null || last == "(" || CalcMath.isFunc(last)) t += "−" else operator(key)
            }
            "xʸ" -> operator("^")
            "%" -> postfix("%")
            "x²" -> postfix("²")
            "1/x" -> postfix("⁻¹")
            "n!" -> postfix("!")
            "(" -> t += "("
            ")" -> {
                val open = t.count { it == "(" || CalcMath.isFunc(it) } - t.count { it == ")" }
                if (open > 0 && last != null && !CalcMath.isOp(last) && last != "(" && !CalcMath.isFunc(last) && last != "−") t += ")"
            }
            "π" -> t += "π"
            "e" -> t += "e"
            "sin", "cos", "tan", "ln", "log" -> t += "$key("
            "√" -> t += "√("
            "DEG" -> m.degrees = !m.degrees
            "=" -> {
                if (t.isEmpty()) return
                m.result = try {
                    CalcMath.show(CalcMath.evaluate(t, m.degrees))
                } catch (e: CalcMath.CalcError) {
                    e.message?.takeIf { it.isNotEmpty() } ?: "Error"
                } catch (e: ArithmeticException) {
                    "Error"
                }
                m.done = true
            }
        }
    }

    private fun operator(op: String) {
        val t = CalcMemory.tokens
        val last = t.lastOrNull() ?: return
        when {
            CalcMath.isOp(last) || last == "−" -> {
                // A second operator takes the place of the first, unless it follows a bracket's sign.
                val before = t.getOrNull(t.lastIndex - 1)
                if (last == "−" && (before == null || before == "(" || CalcMath.isFunc(before))) return
                t[t.lastIndex] = op
            }
            last == "(" || CalcMath.isFunc(last) -> return
            else -> t += op
        }
    }

    private fun postfix(p: String) {
        val t = CalcMemory.tokens
        val last = t.lastOrNull() ?: return
        if (CalcMath.isOp(last) || last == "(" || CalcMath.isFunc(last) || last == "−") return
        t += p
    }

    private fun flipSign() {
        val t = CalcMemory.tokens
        val last = t.lastOrNull()
        if (last != null && CalcMath.isNumber(last)) {
            t[t.lastIndex] = if (last.startsWith("-")) last.drop(1).ifEmpty { "0" } else "-$last"
        } else if (last == null || CalcMath.isOp(last) || last == "(" || CalcMath.isFunc(last)) {
            t += "-"
        }
    }
}

/**
 * The calculator panel under the toolbar (Calculator_Mock_3): its middle under [under], 8 dp from
 * a wall at most. A tap on it is its own. It closes on its X, its button, Back and other toolbar
 * buttons, not on a tap off (the designer).
 */
@Composable
fun CalculatorPanel(
    settings: AppSettings,
    under: Rect,
    origin: Offset,
    onClose: () -> Unit,
) {
    var scientific by remember { mutableStateOf(settings.calcScientific) }
    BackHandler { onClose() }
    val keyW = CalcSize.KEY_W
    val cols = if (scientific) 7 else 4
    val width = keyW * cols + CalcSize.GAP_X * (cols - 1) + CalcSize.PAD * 2 + CalcSize.EDGE * 2
    Column(
        modifier = Modifier
            .layout { measurable, constraints ->
                val edge = 8.dp.roundToPx()
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val y = (under.bottom - origin.y).roundToInt() + 4.dp.roundToPx()
                val wanted = (under.center.x - origin.x).roundToInt() - placeable.width / 2
                val x = wanted.coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .width(width)
            .clip(RoundedCornerShape((12f * CalcSize.S).dp))
            .background(CalcFill)
            .border(CalcSize.EDGE, CalcEdge, RoundedCornerShape((12f * CalcSize.S).dp))
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(CalcSize.EDGE + CalcSize.PAD),
    ) {
        // Top row (the designer): an X on the left closes it; the switch on the right, its words (Basic or Scientific) on its left.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size((24f * CalcSize.S).dp)
                    .clip(CircleShape)
                    .clickable { onClose() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.Close, contentDescription = "Close", tint = CalcWords, modifier = Modifier.size((18f * CalcSize.S).dp))
            }
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier
                    .height((24f * CalcSize.S).dp)
                    .clip(RoundedCornerShape((12f * CalcSize.S).dp))
                    .clickable {
                        scientific = !scientific
                        settings.calcScientific = scientific
                    }
                    .padding(start = (6f * CalcSize.S).dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Its words on the left of the switch, saying the mode it is in (the designer).
                Text(if (scientific) "Scientific" else "Basic", color = CalcWords, fontSize = (12f * CalcSize.S).sp, modifier = Modifier.padding(end = (7f * CalcSize.S).dp))
                Box(
                    modifier = Modifier
                        .size((34f * CalcSize.S).dp, (19f * CalcSize.S).dp)
                        .clip(RoundedCornerShape((10f * CalcSize.S).dp))
                        .background(if (scientific) CalcSwitchOn else CalcTrack),
                ) {
                    Box(
                        modifier = Modifier
                            .offset(x = if (scientific) (17f * CalcSize.S).dp else (3f * CalcSize.S).dp, y = (3f * CalcSize.S).dp)
                            .size((13f * CalcSize.S).dp)
                            .clip(CircleShape)
                            .background(Color.White),
                    )
                }
            }
        }
        CalcDisplayBox()
        val rows = if (scientific) SCI.zip(BASIC) { s, b -> s + b } else BASIC
        Column(
            modifier = Modifier.padding(top = (8f * CalcSize.S).dp),
            verticalArrangement = Arrangement.spacedBy(CalcSize.GAP_Y),
        ) {
            for (row in rows) {
                Row(horizontalArrangement = Arrangement.spacedBy(CalcSize.GAP_X)) {
                    for (k in row) CalcKey(k, keyW)
                }
            }
        }
    }
}

@Composable
private fun CalcDisplayBox() {
    val problem = CalcMath.problem(CalcMemory.tokens)
    // The answer shows only after = (the designer: not while typing).
    val answer = if (CalcMemory.done) CalcMemory.result else ""
    val scroll = rememberScrollState()
    // A long problem slides so the end being typed stays in view.
    LaunchedEffect(problem) { scroll.scrollTo(scroll.maxValue) }
    Column(
        modifier = Modifier
            .padding(top = (8f * CalcSize.S).dp)
            .fillMaxWidth()
            .height(CalcSize.DISPLAY_H)
            .clip(RoundedCornerShape((6f * CalcSize.S).dp))
            .background(CalcDisplay)
            .padding(horizontal = (9f * CalcSize.S).dp, vertical = (5f * CalcSize.S).dp),
        horizontalAlignment = Alignment.End,
    ) {
        Box(modifier = Modifier.fillMaxWidth().horizontalScroll(scroll), contentAlignment = Alignment.CenterEnd) {
            Text(problem, color = CalcWords, fontSize = CalcSize.PROBLEM_TEXT, maxLines = 1, softWrap = false, textAlign = TextAlign.End)
        }
        val size = when {
            answer.length <= 11 -> (24f * CalcSize.S).sp
            answer.length <= 15 -> (19f * CalcSize.S).sp
            else -> (15f * CalcSize.S).sp
        }
        Text(
            answer,
            color = CalcWords,
            fontSize = size,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun CalcKey(key: String, width: Dp) {
    val label = if (key == "DEG") (if (CalcMemory.degrees) "DEG" else "RAD") else key
    Box(
        modifier = Modifier
            .size(width, CalcSize.KEY_H)
            .clip(RoundedCornerShape((5f * CalcSize.S).dp))
            .background(if (key in OP_KEYS) CalcOp else CalcKeyFill)
            .clickable { CalcKeys.press(key) },
        contentAlignment = Alignment.Center,
    ) {
        val size = when {
            key in OP_KEYS -> CalcSize.OP_TEXT
            key == "." -> CalcSize.DOT_TEXT
            key.length == 1 && key[0].isDigit() -> CalcSize.DIGIT_TEXT
            key in SYMBOL_KEYS -> CalcSize.SYMBOL_TEXT
            else -> CalcSize.WORD_TEXT
        }
        Text(label, color = CalcWords, fontSize = size, lineHeight = size, maxLines = 1)
    }
}
