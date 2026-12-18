package com.autobrowser.car

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Bàn phím lớn của Auto Browser, vẽ thẳng trên màn xe (gõ tiếng Việt kiểu Telex).
 * Chỉ mở khi xe đứng yên; xe chạy thì tự đóng (do BrowserScreen điều khiển).
 */
class CarKeyboard(
    private val onSubmit: (String) -> Unit,
    private val onClose: () -> Unit,
) {
    companion object {
        private const val PREFS = "auto_browser"
        private const val KEY_ENABLED = "big_keyboard"

        fun isEnabled(ctx: Context) =
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

        fun setEnabled(ctx: Context, value: Boolean) =
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()

        private val ROWS = listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")
    }

    private var panel: LinearLayout? = null
    private var field: TextView? = null
    private val text = StringBuilder()
    private var hint = ""

    val isShown: Boolean get() = panel != null

    fun show(root: FrameLayout, area: Rect, initial: String, hintText: String) {
        hide()
        text.setLength(0)
        text.append(initial)
        hint = hintText
        val ctx = root.context
        val d = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()

        val p = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F20E1114"))
            setPadding(px(10), px(8), px(10), px(8))
            isClickable = true
        }

        // Ô hiện chữ đang gõ
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val f = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setTextColor(Color.parseColor("#12161A"))
            setPadding(px(16), 0, px(16), 0)
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            background = rounded(Color.WHITE, px(12).toFloat())
        }
        top.addView(f, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        top.addView(key(ctx, "Xoá hết", "#3A4148", 18f) { text.setLength(0); refresh() },
            LinearLayout.LayoutParams(px(110), ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = px(8) })
        top.addView(key(ctx, "Đóng", "#3A4148", 18f) { onClose() },
            LinearLayout.LayoutParams(px(90), ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = px(8) })
        p.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.1f))

        // Các hàng phím
        ROWS.forEachIndexed { i, row ->
            val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            if (i == 2) r.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 0.5f))
            row.forEach { c ->
                r.addView(key(ctx, c.toString(), "#2B3138", 26f) { type(c) }, keyLp(px(3)))
            }
            if (i == 2) r.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 0.5f))
            if (i == 3) {
                r.addView(key(ctx, "⌫", "#3A4148", 26f) { backspace() }, keyLp(px(3), 1.6f))
            }
            p.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = px(4) })
        }

        // Hàng cuối: dấu chấm, gạch, dấu cách, Tìm
        val last = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        last.addView(key(ctx, ".", "#3A4148", 26f) { text.append('.'); refresh() }, keyLp(px(3), 1f))
        last.addView(key(ctx, "-", "#3A4148", 26f) { text.append('-'); refresh() }, keyLp(px(3), 1f))
        last.addView(key(ctx, "dấu cách", "#2B3138", 20f) { text.append(' '); refresh() }, keyLp(px(3), 5f))
        last.addView(key(ctx, "Tìm", "#1A73E8", 22f) { onSubmit(text.toString().trim()) }, keyLp(px(3), 2.5f))
        p.addView(last, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = px(4) })

        val lp = FrameLayout.LayoutParams(area.width(), area.height()).apply {
            leftMargin = area.left
            topMargin = area.top
        }
        root.addView(p, lp)
        p.bringToFront()
        panel = p
        field = f
        refresh()
    }

    fun hide() {
        panel?.let { (it.parent as? ViewGroup)?.removeView(it) }
        panel = null
        field = null
    }

    /** Chuyển một lần chạm trên màn xe vào bàn phím. Trả về true nếu bàn phím đang mở. */
    fun dispatchClick(x: Float, y: Float): Boolean {
        val p = panel ?: return false
        val lx = x - p.left
        val ly = y - p.top
        if (lx < 0 || ly < 0 || lx > p.width || ly > p.height) return true
        val t = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { a ->
            val ev = MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, lx, ly, 0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            p.dispatchTouchEvent(ev)
            ev.recycle()
        }
        return true
    }

    private fun refresh() {
        val f = field ?: return
        if (text.isEmpty()) {
            f.text = hint
            f.setTextColor(Color.parseColor("#80868B"))
        } else {
            f.text = text.toString() + "▏"
            f.setTextColor(Color.parseColor("#12161A"))
        }
    }

    private fun keyLp(margin: Int, weight: Float = 1f) =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
            leftMargin = margin; rightMargin = margin
        }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius
    }

    private fun key(ctx: Context, label: String, bg: String, sp: Float, onTap: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(Color.parseColor(bg), 10 * ctx.resources.displayMetrics.density)
            isClickable = true
            setOnClickListener { onTap() }
        }

    private fun backspace() {
        if (text.isNotEmpty()) text.setLength(text.length - 1)
        refresh()
    }

    // --------------------------------------------------------------- Telex

    private fun type(c: Char) {
        val start = text.lastIndexOf(" ") + 1
        val word = text.substring(start)
        val replaced = if (c.isLetter()) Telex.apply(word, c) else null
        if (replaced != null) {
            text.setLength(start)
            text.append(replaced)
        } else {
            text.append(c)
        }
        refresh()
    }
}

/** Gõ tiếng Việt kiểu Telex: aa=â, aw=ă, ee=ê, oo=ô, ow=ơ, uw=ư, dd=đ; s f r x j = sắc huyền hỏi ngã nặng; z = bỏ dấu. */
object Telex {
    private val GROUPS = listOf(
        "aáàảãạ", "ăắằẳẵặ", "âấầẩẫậ", "eéèẻẽẹ", "êếềểễệ", "iíìỉĩị",
        "oóòỏõọ", "ôốồổỗộ", "ơớờởỡợ", "uúùủũụ", "ưứừửữự", "yýỳỷỹỵ",
    )
    private const val TONES = "sfrxj"

    private fun find(c: Char): Pair<Int, Int>? {
        GROUPS.forEachIndexed { g, s -> val i = s.indexOf(c); if (i >= 0) return g to i }
        return null
    }

    private fun base(c: Char): Char = find(c)?.let { GROUPS[it.first][0] } ?: c
    private fun tone(c: Char): Int = find(c)?.second ?: 0
    private fun isVowel(c: Char) = find(c) != null
    private fun withTone(c: Char, t: Int): Char = find(c)?.let { GROUPS[it.first][t] } ?: c
    private fun change(c: Char, newBase: Char): Char {
        val t = tone(c)
        return GROUPS.first { it[0] == newBase }[t]
    }

    /** Trả về từ mới nếu phím [k] là phím Telex áp dụng được, null nếu chỉ cần thêm ký tự. */
    fun apply(word: String, k: Char): String? {
        if (word.isEmpty()) return if (k == 'w') "ư" else null
        val w = StringBuilder(word)

        // dd → đ
        if (k == 'd') {
            if (w[0] == 'd') { w.setCharAt(0, 'đ'); return w.toString() }
            return null
        }

        // aa ee oo → â ê ô (với nguyên âm cùng loại gần nhất)
        if (k == 'a' || k == 'e' || k == 'o') {
            for (i in w.indices.reversed()) {
                val c = w[i]
                if (!isVowel(c)) continue
                if (base(c) == k) { w.setCharAt(i, change(c, if (k == 'a') 'â' else if (k == 'e') 'ê' else 'ô')); return w.toString() }
                break
            }
            return null
        }

        // w → ă ơ ư (uo → ươ)
        if (k == 'w') {
            val iu = w.indexOfLast { base(it) == 'u' }
            val io = w.indexOfLast { base(it) == 'o' }
            if (iu >= 0 && io == iu + 1) {
                w.setCharAt(iu, change(w[iu], 'ư')); w.setCharAt(io, change(w[io], 'ơ')); return w.toString()
            }
            for (i in w.indices.reversed()) {
                val b = base(w[i])
                when (b) {
                    'a' -> { w.setCharAt(i, change(w[i], 'ă')); return w.toString() }
                    'o' -> { w.setCharAt(i, change(w[i], 'ơ')); return w.toString() }
                    'u' -> { w.setCharAt(i, change(w[i], 'ư')); return w.toString() }
                }
                if (isVowel(w[i])) break
            }
            return null
        }

        // Dấu thanh
        val t = when (k) { 'z' -> 0; else -> TONES.indexOf(k) + 1 }
        if (k != 'z' && t == 0) return null
        val pos = tonePosition(w) ?: return null
        val current = tone(w[pos])
        if (k == 'z') {
            if (current == 0) return null
            w.setCharAt(pos, withTone(w[pos], 0)); return w.toString()
        }
        if (current == t) { // gõ lại cùng dấu → bỏ dấu và giữ chữ cái
            w.setCharAt(pos, withTone(w[pos], 0)); w.append(k); return w.toString()
        }
        // bỏ dấu cũ ở chỗ khác (nếu có) rồi đặt dấu mới
        for (i in w.indices) if (tone(w[i]) != 0) w.setCharAt(i, withTone(w[i], 0))
        w.setCharAt(pos, withTone(w[pos], t))
        return w.toString()
    }

    /** Chọn nguyên âm đặt dấu (kiểu mới: hoà → hòa vẫn đặt ở nguyên âm chính). */
    private fun tonePosition(w: CharSequence): Int? {
        var start = 0
        val lower = w.toString()
        if (lower.startsWith("qu") || (lower.startsWith("gi") && lower.length > 2 && isVowel(lower[2]))) start = 2
        val idx = (start until w.length).filter { isVowel(w[it]) }
        if (idx.isEmpty()) return if (start == 2 && w.length > 1) 1 else null
        // nguyên âm có mũ/móc được ưu tiên (ươ → ơ)
        idx.lastOrNull { base(w[it]) in "ăâêôơư" }?.let { return it }
        if (idx.size == 1) return idx[0]
        val hasFinal = idx.last() < w.length - 1
        if (hasFinal) return idx.last()
        val pair = "" + base(w[idx[idx.size - 2]]) + base(w[idx.last()])
        return if (pair == "oa" || pair == "oe" || pair == "uy") idx.last() else idx[idx.size - 2]
    }
}
