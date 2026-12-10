package org.ansanloms.todaimori

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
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
