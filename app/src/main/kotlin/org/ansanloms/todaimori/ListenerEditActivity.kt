package org.ansanloms.todaimori

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.util.UUID
import org.json.JSONObject

class ListenerEditActivity : Activity() {
    private var original: Listener? = null
    private var busy = false
    private var loadFailed = false

    // 会話の札に今入っている設定を読み込んだ会話の id。新規では null。
    private var loadedId: String? = null

    private lateinit var eventSpinner: Spinner
    private lateinit var promptField: EditText
    private lateinit var idField: EditText
    private lateinit var modelSpinner: Spinner
    private lateinit var effortSpinner: Spinner
    private lateinit var systemPromptField: EditText
    private lateinit var reloadButton: Button
    private lateinit var saveButton: Button
    private lateinit var clearButton: Button
    private lateinit var deleteButton: Button
    private lateinit var message: TextView
    private lateinit var content: LinearLayout
    private lateinit var whenCard: LinearLayout
    private lateinit var conversationCard: LinearLayout
    private var bottom: LinearLayout? = null

    // arrange が作った 2 列のコンテナ。狭いときは null。
    private var columnsView: LinearLayout? = null
    private var wide = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = intent.getStringExtra(EXTRA_KEY)
        if (key != null) {
            original = Listeners.all(this).firstOrNull { it.key == key }
            if (original == null) {
                finish()
                return
            }
        }
        val existing = original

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
            text = "イベントリスナ"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(TEXT)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(4)
        })
        content.addView(header)

        val when_ = card("いつ、何を送るか")
        eventSpinner = Spinner(this).apply {
            adapter = adapterOf(Event.values().map { it.label })
            existing?.let { setSelection(it.event.ordinal) }
        }
        addLabeled(when_, "出来事", eventSpinner)
        promptField = multiLine(4).apply { setText(existing?.prompt ?: "") }
        addLabeled(when_, "出来事が起きたときに送るプロンプト", promptField)
        whenCard = when_

        val conversation = card("会話")
        idField = EditText(this).apply {
            styleField()
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minimumHeight = dp(44)
            setText(existing?.conversationId ?: Listeners.newConversationId())
        }
        addLabeled(conversation, "会話の id", idField)
        conversation.addView(TextView(this).apply {
            text = "自動で発行した値が入っている。既にある会話の id に書き換えてもいい。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(TEXT_HEADING)
        }, fieldParams())
        modelSpinner = Spinner(this)
        effortSpinner = Spinner(this)
        setChoices(modelSpinner, MODELS, "haiku")
        setChoices(effortSpinner, EFFORTS, "low")
        val pair = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pair.addView(labeled("model", modelSpinner), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        pair.addView(labeled("effort", effortSpinner), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(6)
        })
        conversation.addView(pair, fieldParams())
        systemPromptField = multiLine(5)
        addLabeled(conversation, "システムプロンプト", systemPromptField)
        reloadButton = outlineButton("server から読み直す") { reload() }
        if (existing != null) {
            conversation.addView(reloadButton, buttonParams(44))
        }
        conversationCard = conversation

        message = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(WARN)
            visibility = View.GONE
        }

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
        clearButton = textButton("文脈を消す", TEXT_SUB) { confirmClear() }
        deleteButton = textButton("このリスナを削除", 0xFFF2A093.toInt()) { confirmDelete() }
        if (existing != null) {
            bottom = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(clearButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) })
                addView(deleteButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(6) })
            }
        }
        val initialWide = resources.configuration.isWide()
        arrange(initialWide)
        setContentView(ScrollView(this).apply {
            addView(root)
            onWideChanged(initialWide) { arrange(it) }
        })

        refreshEnabled()
        if (existing != null) load(existing.conversationId, opening = true)
    }

    // 見出し行より下の札を、幅に応じて 1 列または 2 列に並べる。view は作り直さず付け替える。
    // 作り直されない Activity なので、入力途中の内容を保つため作ってある view を付け替える。
    private fun arrange(wide: Boolean) {
        this.wide = wide
        // 付け替えで外れるフォーカスを、付け直した後で戻す。
        val focused = currentFocus
        val parts = listOfNotNull(whenCard, conversationCard, message, saveButton, bottom)
        parts.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        columnsView?.let { content.removeView(it) }
        columnsView = null

        val saveParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply {
            topMargin = dp(16)
        }
        val bottomParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        }
        promptField.minLines = if (wide) 8 else 4
        systemPromptField.minLines = if (wide) 10 else 5
        if (wide) {
            content.setPadding(dp(24), dp(24), dp(24), dp(28))
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(whenCard, cardParams())
            left.addView(message, cardParams())
            left.addView(saveButton, saveParams)
            bottom?.let { left.addView(it, bottomParams) }
            right.addView(conversationCard, cardParams())
            columnsView = columns(left, right).also { content.addView(it) }
        } else {
            content.setPadding(dp(16), dp(20), dp(16), dp(28))
            content.addView(whenCard, cardParams())
            content.addView(conversationCard, cardParams())
            content.addView(message, cardParams())
            content.addView(saveButton, saveParams)
            bottom?.let { content.addView(it, bottomParams) }
        }
        focused?.requestFocus()
    }

    private fun adapterOf(items: List<String>) =
        ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    // 候補に無い値は項目に足して選ぶ。保存で server 側の設定を別の値に書き換えないため。
    private fun setChoices(spinner: Spinner, base: List<String>, value: String) {
        val items = if (value in base) base else base + value
        spinner.adapter = adapterOf(items)
        spinner.setSelection(items.indexOf(value))
    }

    private fun EditText.styleField() {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(TEXT)
        background = shape(BACKGROUND, 10, 0xFF3A4A66.toInt(), 1)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun multiLine(lines: Int) = EditText(this).apply {
        styleField()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        minLines = lines
        gravity = Gravity.TOP
    }

    private fun fieldParams() =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(12) }

    private fun buttonParams(height: Int) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(height)).apply {
            topMargin = dp(12)
            bottomMargin = dp(8)
        }

    private fun labeled(label: String, field: View) = LinearLayout(this).apply {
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

    private fun addLabeled(parent: LinearLayout, label: String, field: View) {
        parent.addView(labeled(label, field), fieldParams())
    }

    private fun outlineButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        stateListAnimator = null
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(ACCENT)
        background = shape(0, 22, ACCENT, 1)
        setOnClickListener { onClick() }
    }

    private fun textButton(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        stateListAnimator = null
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(color)
        background = null
        setOnClickListener { onClick() }
    }

    private fun refreshEnabled() {
        val inputs = !busy && !loadFailed
        eventSpinner.isEnabled = !busy
        promptField.isEnabled = !busy
        idField.isEnabled = !busy
        modelSpinner.isEnabled = inputs
        effortSpinner.isEnabled = inputs
        systemPromptField.isEnabled = inputs
        saveButton.isEnabled = inputs
        clearButton.isEnabled = inputs
        reloadButton.isEnabled = !busy
        deleteButton.isEnabled = !busy
    }

    private fun showMessage(text: String?) {
        message.text = text ?: ""
        message.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun setBusy(value: Boolean) {
        busy = value
        refreshEnabled()
    }

    // 画面が閉じられた後の結果は捨てる。
    private fun ui(block: () -> Unit) {
        runOnUiThread {
            if (isDestroyed || isFinishing) return@runOnUiThread
            block()
        }
    }

    private fun idError(id: String): String? = when {
        id.isEmpty() -> "会話の id を入れてくれ"
        !Listeners.isValidConversationId(id) ->
            "会話の id は英数字で始め、英数字と . _ : - だけの 128 文字以内にしてくれ"
        else -> null
    }

    private fun reload() {
        val id = idField.text.toString().trim()
        val error = idError(id)
        if (error != null) return showMessage(error)
        load(id, opening = false)
    }

    private fun load(conversationId: String, opening: Boolean) {
        showMessage(null)
        setBusy(true)
        Thread({
            val result = try {
                Server.getConversation(conversationId)
            } catch (e: IOException) {
                null
            }
            if (result is ConversationResult.NotFound && opening) {
                Listeners.removeByConversation(this, conversationId)
                GuideService.instance?.scheduleHourly()
            }
            ui {
                setBusy(false)
                when (result) {
                    is ConversationResult.Found -> {
                        loadFailed = false
                        loadedId = conversationId
                        applyConfig(result.config)
                        refreshEnabled()
                    }
                    ConversationResult.NotFound -> if (opening) {
                        closeForMissing()
                    } else {
                        loadFailed = false
                        refreshEnabled()
                        showMessage("この id の会話は server に無い。保存すると新しく作る")
                    }
                    else -> {
                        // 無効にするのは開いたときの失敗だけ。読み直しの失敗で id を直せなくしない。
                        if (opening) loadFailed = true
                        refreshEnabled()
                        showMessage("server から読めなかった")
                    }
                }
            }
        }, "todaimori-listener-load").start()
    }

    private fun closeForMissing() {
        Toast.makeText(this, "会話が server に無いので、このリスナを消した", Toast.LENGTH_LONG).show()
        finish()
    }

    private fun applyConfig(config: JSONObject) {
        setChoices(modelSpinner, MODELS, config.optString("model", "haiku"))
        setChoices(effortSpinner, EFFORTS, config.optString("effort", "low"))
        systemPromptField.setText(config.optString("systemPrompt", ""))
    }

    private fun save() {
        val prompt = promptField.text.toString()
        val id = idField.text.toString().trim()
        if (prompt.isBlank()) return showMessage("送るプロンプトを入れてくれ")
        idError(id)?.let { return showMessage(it) }
        val event = Event.values()[eventSpinner.selectedItemPosition]
        val config = JSONObject()
            .put("model", modelSpinner.selectedItem as String)
            .put("effort", effortSpinner.selectedItem as String)
        val systemPrompt = systemPromptField.text.toString()
        if (systemPrompt.isNotBlank()) config.put("systemPrompt", systemPrompt)
        config.put("permissionMode", "dontAsk")
        val key = original?.key ?: UUID.randomUUID().toString()
        val loaded = loadedId
        val appContext = applicationContext

        showMessage(null)
        setBusy(true)
        Thread({
            // 読み込んでいない会話の設定を、札の値で上書きしない。
            if (id != loaded) {
                val got = try {
                    Server.getConversation(id)
                } catch (e: IOException) {
                    null
                }
                when (got) {
                    is ConversationResult.Found -> {
                        ui {
                            setBusy(false)
                            loadedId = id
                            applyConfig(got.config)
                            showMessage("この id の会話は既に server にある。設定を読み込んだ。確かめてから保存し直してくれ")
                        }
                        return@Thread
                    }
                    ConversationResult.NotFound -> {}
                    is ConversationResult.Failed -> {
                        ui {
                            setBusy(false)
                            showMessage("server から会話を確かめられず、保存できなかった (${got.status})")
                        }
                        return@Thread
                    }
                    null -> {
                        ui {
                            setBusy(false)
                            showMessage("server につながらず、保存できなかった")
                        }
                        return@Thread
                    }
                }
            }
            val status = try {
                Server.putConversation(id, config)
            } catch (e: IOException) {
                -1
            }
            // PUT が通ったなら、画面が閉じられていても端末に残す。
            val saved = status == 200 || status == 201
            if (saved) {
                Listeners.save(appContext, Listener(key, id, event, prompt))
                GuideService.instance?.scheduleHourly()
            }
            ui {
                setBusy(false)
                if (saved) {
                    finish()
                } else {
                    showMessage(if (status < 0) "server につながらず、保存できなかった" else "server が保存を受け付けなかった ($status)")
                }
            }
        }, "todaimori-listener-save").start()
    }

    private fun confirmClear() {
        val saved = original ?: return
        if (idField.text.toString().trim() != saved.conversationId) {
            return showMessage("会話の id を変えたときは、先に保存してくれ")
        }
        AlertDialog.Builder(this)
            .setMessage("この会話の文脈を消す。設定は残る")
            .setPositiveButton("消す") { _, _ -> clearContext() }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun clearContext() {
        val saved = original ?: return
        val id = saved.conversationId
        showMessage(null)
        setBusy(true)
        Thread({
            // 失敗した段階を文言に出す。DELETE より後は会話が消えたままになる。
            var failure: String? = null
            var missing = false
            try {
                when (val got = Server.getConversation(id)) {
                    is ConversationResult.Found -> {
                        val deleted = try {
                            Server.deleteConversation(id)
                        } catch (e: IOException) {
                            -1
                        }
                        if (deleted == 204 || deleted < 0) {
                            // 時間切れでも server では消えていることがある。同じ設定の PUT は、消えていなければ何も変えない。
                            val put = try {
                                Server.putConversation(id, got.config)
                            } catch (e: IOException) {
                                -1
                            }
                            val restored = put == 200 || put == 201
                            failure = when {
                                deleted == 204 && !restored ->
                                    "文脈は消えたが、設定を戻せなかった。会話が server から消えたままになっている。保存し直せ"
                                deleted < 0 && restored -> "文脈を消せたか確かめられなかった。開き直して確かめてくれ"
                                deleted < 0 -> "文脈を消せたか確かめられず、会話が server から消えたままかもしれない。保存し直してくれ"
                                else -> null
                            }
                        } else if (deleted == 404) {
                            // GET の後に会話が無くなった。GET が NotFound のときと同じ扱いにする。
                            missing = true
                        } else {
                            failure = "文脈を消せなかった ($deleted)"
                        }
                    }
                    ConversationResult.NotFound -> missing = true
                    is ConversationResult.Failed -> failure = "server から読めなかった"
                }
            } catch (e: IOException) {
                failure = "server につながらず、文脈を消せなかった"
            }
            if (missing) {
                Listeners.removeByConversation(this, id)
                GuideService.instance?.scheduleHourly()
            }
            ui {
                setBusy(false)
                when {
                    missing -> closeForMissing()
                    failure != null -> showMessage(failure)
                    else -> Toast.makeText(this, "文脈を消した", Toast.LENGTH_SHORT).show()
                }
            }
        }, "todaimori-listener-clear").start()
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setMessage("このリスナを削除する。server の会話は消さない")
            .setPositiveButton("削除する") { _, _ ->
                original?.let {
                    Listeners.remove(this, it.key)
                    GuideService.instance?.scheduleHourly()
                }
                finish()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    companion object {
        const val EXTRA_KEY = "key"
        private val MODELS = listOf("haiku", "sonnet", "opus")
        private val EFFORTS = listOf("low", "medium", "high")
    }
}
