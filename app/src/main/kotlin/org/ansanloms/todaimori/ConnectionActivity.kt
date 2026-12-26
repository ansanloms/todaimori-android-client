package org.ansanloms.todaimori

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class ConnectionActivity : Activity() {
    private class Field(val card: LinearLayout, val input: EditText, val error: TextView)

    private lateinit var content: LinearLayout
    private lateinit var server: Field
    private lateinit var voicevox: Field
    private lateinit var saveButton: Button

    // arrange が作った 2 列のコンテナ。狭いときは null。
    private var columnsView: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "←"
            contentDescription = "戻る"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(TEXT)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = -dp(10) })
        header.addView(TextView(this).apply {
            text = "接続先"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(TEXT)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(4)
        })
        content.addView(header)

        server = urlCard("server", "server の URL", Settings.serverUrl(this), "別の server に変えると、そこに会話が無いイベントリスナは消える。")
        voicevox = urlCard("VOICEVOX", "VOICEVOX の URL", Settings.voicevoxUrl(this))

        saveButton = Button(this).apply {
            text = "保存"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            stateListAnimator = null
            setTextColor(ON_ACCENT)
            background = shape(ACCENT, 24)
            setOnClickListener { save() }
        }
        val initialWide = resources.configuration.isWide()
        arrange(initialWide)
        setContentView(ScrollView(this).apply {
            addView(root)
            onWideChanged(initialWide) { arrange(it) }
        })
    }

    // 作り直されない Activity なので、入力途中の内容を保つため作ってある view を付け替える。
    private fun arrange(wide: Boolean) {
        // 付け替えで外れるフォーカスを、付け直した後で戻す。
        val focused = currentFocus
        listOf(server.card, voicevox.card, saveButton).forEach { (it.parent as? ViewGroup)?.removeView(it) }
        columnsView?.let { content.removeView(it) }
        columnsView = null

        val saveParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply {
            topMargin = dp(16)
        }
        if (wide) {
            content.setPadding(dp(24), dp(24), dp(24), dp(28))
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(server.card, cardParams())
            left.addView(saveButton, saveParams)
            right.addView(voicevox.card, cardParams())
            columnsView = columns(left, right).also { content.addView(it) }
        } else {
            content.setPadding(dp(16), dp(20), dp(16), dp(28))
            content.addView(server.card, cardParams())
            content.addView(voicevox.card, cardParams())
            content.addView(saveButton, saveParams)
        }
        focused?.requestFocus()
    }

    private fun urlCard(title: String, label: String, value: String, warning: String? = null): Field {
        val card = card(title)
        val input = EditText(this).apply {
            styleField()
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            minimumHeight = dp(44)
            setText(value)
        }
        addLabeled(card, label, input)
        val error = note("https:// で始まる URL を入力する", 13f, ERROR).apply { visibility = View.GONE }
        card.addView(error, fieldParams())
        val notes = listOfNotNull("https:// で始まる URL を入れる。空にして保存すると未設定に戻る。", warning)
        notes.forEach { card.addView(note(it, 12f, TEXT_HEADING), fieldParams()) }
        // card の下の余白 8dp と合わせて、他の辺と同じ 16dp にする。
        (card.getChildAt(card.childCount - 1).layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(8)
        return Field(card, input, error)
    }

    private fun note(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        setLineSpacing(0f, 1.3f)
    }

    private fun validate(field: Field): String? {
        val url = Settings.normalizeUrl(field.input.text.toString())
        field.input.styleField(if (url == null) ERROR else FIELD_STROKE)
        field.error.visibility = if (url == null) View.VISIBLE else View.GONE
        return url
    }

    private fun save() {
        val serverUrl = validate(server)
        val voicevoxUrl = validate(voicevox)
        if (serverUrl == null || voicevoxUrl == null) return
        val serverChanged = serverUrl != Settings.serverUrl(this)
        Settings.setServerUrl(this, serverUrl)
        Settings.setVoicevoxUrl(this, voicevoxUrl)
        // 起動中の service への start では繋ぎ直さないので、作り直す。
        if (serverChanged && Settings.enabled(this)) {
            stopService(Intent(this, GuideService::class.java))
            GuideService.start(this)
        }
        finish()
    }
}
