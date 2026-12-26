package org.ansanloms.todaimori

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

val BACKGROUND = 0xFF0E1726.toInt()
val CARD = 0xFF16233A.toInt()
val DIVIDER = 0xFF26354F.toInt()
val ACCENT = 0xFFE3B274.toInt()
val TEXT = 0xFFE8ECF2.toInt()
val TEXT_SUB = 0xFFC3CCDA.toInt()
val TEXT_HEADING = 0xFFA9B5C7.toInt()
val GOOD = 0xFF8FD3A8.toInt()
val WARN = 0xFFF0B55A.toInt()
val OFF_MARK = 0xFF8E99AA.toInt()
val ON_ACCENT = 0xFF1A1206.toInt()
val THUMB_ON = 0xFFF9EDD5.toInt()
val ERROR = 0xFFF2A093.toInt()
val FIELD_STROKE = 0xFF3A4A66.toInt()

fun Context.dp(value: Int) = Math.round(value * resources.displayMetrics.density)

fun Context.shape(fill: Int, radius: Int, strokeColor: Int = 0, strokeWidth: Int = 0, dashed: Boolean = false) =
    GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (strokeWidth > 0) {
            if (dashed) setStroke(dp(strokeWidth), strokeColor, dp(6).toFloat(), dp(4).toFloat())
            else setStroke(dp(strokeWidth), strokeColor)
        }
    }

fun Context.cardParams() =
    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(16) }

const val WIDE_MIN_DP = 600

fun Configuration.isWide() = screenWidthDp >= WIDE_MIN_DP

// 配置された幅で広い・狭いの区分を見て、変わったときだけ block を呼ぶ。折りたたみ端末では、作り直されない Activity の幅も変わる。
fun View.onWideChanged(initial: Boolean, block: (Boolean) -> Unit) {
    var current = initial
    addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
        val width = right - left
        if (width == 0) return@addOnLayoutChangeListener
        val wide = width / resources.displayMetrics.density >= WIDE_MIN_DP
        if (wide == current) return@addOnLayoutChangeListener
        current = wide
        // 配置の途中で view を付け替えないよう、終わってから呼ぶ。
        post { block(wide) }
    }
}

fun Context.columns(left: LinearLayout, right: LinearLayout) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(32)
    })
}

fun Context.card(title: String) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = shape(CARD, 20)
    setPadding(dp(16), dp(16), dp(16), dp(8))
    addView(TextView(context).apply {
        text = title
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(TEXT_HEADING)
    })
}

fun Context.addDivider(parent: LinearLayout) {
    parent.addView(View(this).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(1),
    ))
}

fun EditText.styleField(strokeColor: Int = FIELD_STROKE) {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    setTextColor(TEXT)
    background = context.shape(BACKGROUND, 10, strokeColor, 1)
    setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
}

fun Context.fieldParams() =
    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(12) }

fun Context.labeled(label: String, field: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    addView(TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(TEXT_SUB)
    })
    addView(field, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(4)
    })
}

fun Context.addLabeled(parent: LinearLayout, label: String, field: View) {
    parent.addView(labeled(label, field), fieldParams())
}
