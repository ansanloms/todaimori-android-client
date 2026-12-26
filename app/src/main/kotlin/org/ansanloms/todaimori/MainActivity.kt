package org.ansanloms.todaimori

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.json.JSONArray

class MainActivity : Activity() {
    private class Row(val mark: TextView, val value: TextView, val action: Button?)

    private lateinit var previewSpeaker: Speaker
    private lateinit var audioManager: AudioManager
    private lateinit var guideCard: LinearLayout
    private lateinit var guideLabel: TextView
    private lateinit var guideState: TextView
    private lateinit var guideSwitch: Switch
    private lateinit var serverRow: Row
    private lateinit var voicevoxRow: Row
    private lateinit var serverHost: TextView
    private lateinit var voicevoxHost: TextView
    private lateinit var bluetoothRow: Row
    private lateinit var bluetoothPermissionRow: Row
    private lateinit var notificationRow: Row
    private lateinit var batteryRow: Row
    private lateinit var listenerRows: LinearLayout

    private lateinit var content: LinearLayout
    private lateinit var checkCard: LinearLayout
    private lateinit var listenersCard: LinearLayout
    private lateinit var voiceCard: LinearLayout
    private lateinit var connectionCard: LinearLayout
    private lateinit var previewButton: Button
    private lateinit var resetButton: Button

    // arrange が作った 2 列と声の札のボタンの横並びのコンテナ。狭いときは null。
    private var columnsView: LinearLayout? = null
    private var buttonsView: LinearLayout? = null

    private val guideToggled = android.widget.CompoundButton.OnCheckedChangeListener { _, checked ->
        if (checked) {
            GuideService.start(this)
        } else {
            Settings.setEnabled(this, false)
            stopService(Intent(this, GuideService::class.java))
        }
        render()
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = render()

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_CONNECT), 0)
        previewSpeaker = Speaker(this)
        audioManager = getSystemService(AudioManager::class.java)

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
        header.addView(ImageView(this).apply {
            setImageDrawable(packageManager.getApplicationIcon(packageName))
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        header.addView(TextView(this).apply {
            text = "todaimori"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(TEXT)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(12)
        })
        content.addView(header)

        guideCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val guideText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        guideLabel = TextView(this).apply {
            text = "案内"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        guideState = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        guideText.addView(guideLabel)
        guideText.addView(guideState)
        guideCard.addView(guideText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        guideSwitch = Switch(this).apply {
            val checkedState = intArrayOf(android.R.attr.state_checked)
            thumbTintList = ColorStateList(arrayOf(checkedState, intArrayOf()), intArrayOf(THUMB_ON, OFF_MARK))
            trackTintList = ColorStateList(arrayOf(checkedState, intArrayOf()), intArrayOf(ON_ACCENT, BACKGROUND))
            // 回転などで作り直されたときに案内を始め直さないよう、初期値を入れてから listener を付ける。
            isChecked = Settings.enabled(this@MainActivity)
            setOnCheckedChangeListener(guideToggled)
        }
        guideCard.addView(guideSwitch)

        val check = card("走行の前に確かめる")
        serverRow = addRow(check, "server", "設定") { openConnection() }
        serverRow.action?.contentDescription = "server の URL を設定する"
        addDivider(check)
        voicevoxRow = addRow(check, "VOICEVOX", "設定") { openConnection() }
        voicevoxRow.action?.contentDescription = "VOICEVOX の URL を設定する"
        addDivider(check)
        bluetoothRow = addRow(check, "Bluetooth の出力", null, null)
        addDivider(check)
        bluetoothPermissionRow = addRow(check, "Bluetooth の許可", "許可する") {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 0)
        }
        addDivider(check)
        notificationRow = addRow(check, "通知の許可", "許可する") {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
        addDivider(check)
        batteryRow = addRow(check, "電池の最適化", "外す") {
            startActivity(
                Intent(
                    AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName"),
                ),
            )
        }
        checkCard = check

        val listeners = card("イベントリスナ")
        listenerRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listeners.addView(listenerRows)
        listeners.addView(Button(this).apply {
            text = "追加"
            isAllCaps = false
            stateListAnimator = null
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ACCENT)
            background = shape(0, 22, ACCENT, 1)
            setOnClickListener { startActivity(Intent(this@MainActivity, ListenerEditActivity::class.java)) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })
        listenersCard = listeners

        val voice = card("声")
        addSpeakerPicker(voice)
        addSlider(
            voice, "音量", VOLUME_MIN, 0.1f, 20, 1,
            { Settings.volumeScale(this) }, { Settings.setVolumeScale(this, it) },
        )
        addSlider(
            voice, "話速", 0.5f, 0.1f, 15, 1,
            { Settings.speedScale(this) }, { Settings.setSpeedScale(this, it) },
        )
        addSlider(
            voice, "音高", -0.15f, 0.01f, 30, 2,
            { Settings.pitchScale(this) }, { Settings.setPitchScale(this, it) },
        )
        addSlider(
            voice, "抑揚", 0.0f, 0.1f, 20, 1,
            { Settings.intonationScale(this) }, { Settings.setIntonationScale(this, it) },
        )
        previewButton = Button(this).apply {
            text = "試しに鳴らす"
            isAllCaps = false
            stateListAnimator = null
            setTextColor(ON_ACCENT)
            background = shape(ACCENT, 24)
            setOnClickListener { previewSpeaker.say(Reading.readingText(PREVIEW_TEXT)) }
        }
        resetButton = Button(this).apply {
            text = "声を初期値に戻す"
            isAllCaps = false
            stateListAnimator = null
            setTextColor(TEXT_SUB)
            background = null
            setOnClickListener {
                Settings.resetVoice(this@MainActivity)
                recreate()
            }
        }
        voiceCard = voice

        val connection = card("接続先")
        serverHost = addHostRow(connection, "server")
        addDivider(connection)
        voicevoxHost = addHostRow(connection, "VOICEVOX")
        addDivider(connection)
        connection.addView(Button(this).apply {
            text = "変更"
            isAllCaps = false
            stateListAnimator = null
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ACCENT)
            background = shape(0, 22, ACCENT, 1)
            setOnClickListener { openConnection() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })
        connectionCard = connection

        val initialWide = resources.configuration.isWide()
        arrange(initialWide)
        setContentView(ScrollView(this).apply {
            addView(root)
            onWideChanged(initialWide) { arrange(it) }
        })

        // 回転や折りたたみで作り直されたときは始めない。「停止」した service が勝手に戻るため。
        if (savedInstanceState == null && Settings.enabled(this)) {
            GuideService.start(this)
        }
    }

    // 見出し行より下の札を、幅に応じて 1 列または 2 列に並べる。view は作り直さず付け替える。
    private fun arrange(wide: Boolean) {
        // 付け替えで外れるフォーカスを、付け直した後で戻す。
        val focused = currentFocus
        val cards = listOf(guideCard, checkCard, listenersCard, voiceCard, connectionCard)
        (cards + previewButton + resetButton).forEach { (it.parent as? ViewGroup)?.removeView(it) }
        columnsView?.let { content.removeView(it) }
        columnsView = null
        buttonsView?.let { voiceCard.removeView(it) }
        buttonsView = null

        if (wide) {
            content.setPadding(dp(24), dp(24), dp(24), dp(28))
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(guideCard, cardParams())
            left.addView(checkCard, cardParams())
            left.addView(connectionCard, cardParams())
            right.addView(listenersCard, cardParams())
            right.addView(voiceCard, cardParams())
            columnsView = columns(left, right).also { content.addView(it) }

            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            buttons.addView(resetButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
            buttons.addView(previewButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
            voiceCard.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            })
            buttonsView = buttons
        } else {
            content.setPadding(dp(16), dp(20), dp(16), dp(28))
            cards.forEach { content.addView(it, cardParams()) }
            voiceCard.addView(previewButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(14) })
            voiceCard.addView(resetButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
        }
        focused?.requestFocus()
    }

    private fun addRow(parent: LinearLayout, label: String, actionText: String?, onAction: (() -> Unit)?): Row {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
        }
        val mark = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        row.addView(mark, LinearLayout.LayoutParams(dp(22), LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(TEXT)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        val value = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(TEXT_SUB)
        }
        row.addView(value)
        val action = actionText?.let {
            Button(this).apply {
                text = it
                isAllCaps = false
                stateListAnimator = null
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ACCENT)
                background = shape(0, 22, ACCENT, 1)
                setPadding(dp(16), 0, dp(16), 0)
                minHeight = dp(44)
                minimumHeight = dp(44)
                setOnClickListener { onAction?.invoke() }
            }
        }
        if (action != null) {
            row.addView(action, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(12) })
        }
        parent.addView(row)
        return Row(mark, value, action)
    }

    private fun addHostRow(parent: LinearLayout, label: String): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
        }
        row.addView(TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(TEXT)
        })
        val value = TextView(this).apply {
            gravity = Gravity.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(TEXT_SUB)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        row.addView(value, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        parent.addView(row)
        return value
    }

    private fun openConnection() = startActivity(Intent(this, ConnectionActivity::class.java))

    // showAction を省くと、text が null のときだけ action の button を出す。
    private fun setRow(row: Row, mark: String, color: Int, text: String?, showAction: Boolean = text == null) {
        row.mark.text = mark
        row.mark.setTextColor(color)
        row.value.text = text ?: ""
        row.value.visibility = if (text != null) View.VISIBLE else View.GONE
        row.action?.visibility = if (showAction) View.VISIBLE else View.GONE
    }

    private fun render() {
        val enabled = Settings.enabled(this)
        // 通知の「停止」で無効になったときに、listener が stop/start を走らせないよう外して書き換える。
        if (guideSwitch.isChecked != enabled) {
            guideSwitch.setOnCheckedChangeListener(null)
            guideSwitch.isChecked = enabled
            guideSwitch.setOnCheckedChangeListener(guideToggled)
        }
        if (enabled) {
            guideCard.background = shape(ACCENT, 20)
            guideCard.setPadding(dp(20), dp(20), dp(20), dp(20))
            guideLabel.setTextColor(ON_ACCENT)
            guideState.setTextColor(ON_ACCENT)
            guideState.text = "有効"
        } else {
            guideCard.background = shape(0xFF1B2230.toInt(), 20, 0xFF5A6679.toInt(), 2, dashed = true)
            guideCard.setPadding(dp(18), dp(18), dp(18), dp(18))
            guideLabel.setTextColor(TEXT_SUB)
            guideState.setTextColor(TEXT)
            guideState.text = "無効"
        }

        val serverUrl = Settings.serverUrl(this)
        val voicevoxUrl = Settings.voicevoxUrl(this)
        serverHost.text = hostText(serverUrl)
        voicevoxHost.text = hostText(voicevoxUrl)
        if (voicevoxUrl.isEmpty()) {
            setRow(voicevoxRow, "!", WARN, "未設定", showAction = true)
        } else {
            setRow(voicevoxRow, "✓", GOOD, "設定済み", showAction = false)
        }
        val server = GuideService.current
        when {
            serverUrl.isEmpty() -> setRow(serverRow, "!", WARN, "未設定", showAction = true)
            !enabled -> setRow(serverRow, "–", OFF_MARK, "つないでない")
            GuideService.startRefused && server == null -> setRow(serverRow, "!", WARN, "起動できなかった")
            server == GuideService.STATE_WAITING -> setRow(serverRow, "✓", GOOD, server)
            else -> setRow(serverRow, "!", WARN, server ?: "接続中")
        }
        if (Speaker.hasBluetoothOutput(audioManager)) {
            setRow(bluetoothRow, "✓", GOOD, "あり")
        } else {
            setRow(bluetoothRow, "!", WARN, "なし")
        }
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            setRow(bluetoothPermissionRow, "✓", GOOD, "あり")
        } else {
            setRow(bluetoothPermissionRow, "!", WARN, null)
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            setRow(notificationRow, "✓", GOOD, "あり")
        } else {
            setRow(notificationRow, "!", WARN, null)
        }
        val power = getSystemService(POWER_SERVICE) as PowerManager
        if (power.isIgnoringBatteryOptimizations(packageName)) {
            setRow(batteryRow, "✓", GOOD, "外した")
        } else {
            setRow(batteryRow, "!", WARN, null)
        }
    }

    private fun hostText(url: String): String = if (url.isEmpty()) "未設定" else URI(url).host

    // 前回描いた一覧。同じなら作り直さない (押している途中の操作を取り消さないため)。
    private var renderedListeners: List<Listener>? = null

    private fun renderListeners() {
        val listeners = Listeners.all(this)
        if (listeners == renderedListeners) return
        renderedListeners = listeners
        listenerRows.removeAllViews()
        if (listeners.isEmpty()) {
            listenerRows.addView(TextView(this).apply {
                text = "まだ無い。出来事が起きたときに server へ送るプロンプトを登録すると、返ってきた文を読み上げる。"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(TEXT_SUB)
                setLineSpacing(0f, 1.3f)
                setPadding(0, dp(8), 0, dp(4))
            })
            return
        }
        listeners.forEachIndexed { index, listener ->
            if (index > 0) addDivider(listenerRows)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(68)
                setOnClickListener {
                    startActivity(
                        Intent(this@MainActivity, ListenerEditActivity::class.java)
                            .putExtra(ListenerEditActivity.EXTRA_KEY, listener.key),
                    )
                }
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = listener.event.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(TEXT)
            })
            texts.addView(TextView(this).apply {
                text = listener.prompt.trim().lines().firstOrNull() ?: ""
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(TEXT_SUB)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = "›"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTextColor(OFF_MARK)
            })
            listenerRows.addView(row)
        }
    }

    @Volatile
    private var pruning = false

    // server に無い会話のリスナは消す。404 以外の失敗では消さない。
    private fun pruneListeners() {
        if (pruning) return
        pruning = true
        val appContext = applicationContext
        Thread({
            var removed = false
            try {
                Listeners.all(this).map { it.conversationId }.distinct().forEach { id ->
                    val result = try {
                        Server.getConversation(appContext, id)
                    } catch (e: IOException) {
                        null
                    }
                    if (result is ConversationResult.NotFound) {
                        Listeners.removeByConversation(this, id)
                        removed = true
                    }
                }
            } finally {
                pruning = false
            }
            if (removed) {
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    renderListeners()
                }
            }
        }, "todaimori-listener-prune").start()
    }

    // SeekBar は整数なので、0〜steps を min + 段 * step に写す。保存する値は step の桁で丸め、加算の誤差を残さない。
    private fun addSlider(
        root: LinearLayout,
        name: String,
        min: Float,
        step: Float,
        steps: Int,
        decimals: Int,
        read: () -> Float,
        write: (Float) -> Unit,
    ) {
        val label = TextView(this).apply { setPadding(0, dp(14), 0, 0) }
        val format = "%s: %.${decimals}f"
        val factor = Math.pow(10.0, decimals.toDouble()).toFloat()
        root.addView(label)
        root.addView(SeekBar(this).apply {
            max = steps
            val current = read()
            progress = Math.round((current - min) / step).coerceIn(0, steps)
            label.text = format.format(name, current)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    val scale = Math.round((min + value * step) * factor) / factor
                    label.text = format.format(name, scale)
                    if (fromUser) write(scale)
                }

                override fun onStartTrackingTouch(bar: SeekBar) {}

                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        })
    }

    private class Style(val name: String, val id: Int)

    private class Character(val name: String, val styles: List<Style>)

    // 話者一覧の取得に使った URL。
    private var speakersUrl = ""

    private fun addSpeakerPicker(root: LinearLayout) {
        val current = Settings.speaker(this)
        val label = TextView(this).apply {
            text = "話者: ID $current (一覧を取得中)"
            setPadding(0, dp(14), 0, 0)
        }
        val characterSpinner = Spinner(this).apply { isEnabled = false }
        val styleSpinner = Spinner(this).apply { isEnabled = false }
        root.addView(label)
        root.addView(characterSpinner)
        root.addView(styleSpinner)

        speakersUrl = Settings.voicevoxUrl(this)
        Thread({
            val characters = try {
                fetchSpeakers()
            } catch (e: Exception) {
                Log.w("todaimori", "話者の一覧を取得できなかった", e)
                null
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (characters.isNullOrEmpty()) {
                    label.text = "話者: ID $current (一覧を取得できない)"
                    return@runOnUiThread
                }
                label.text = "話者"
                bindSpeakers(characters, current, characterSpinner, styleSpinner)
            }
        }, "todaimori-speakers").start()
    }

    private fun fetchSpeakers(): List<Character> {
        if (speakersUrl.isEmpty()) throw IOException("VOICEVOX の URL が未設定")
        val conn = URL(speakersUrl + "/speakers").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 30_000
            if (conn.responseCode != 200) throw IOException("GET /speakers: ${conn.responseCode}")
            val array = JSONArray(conn.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
            return List(array.length()) { i ->
                val c = array.getJSONObject(i)
                val styles = c.getJSONArray("styles")
                Character(
                    c.getString("name"),
                    List(styles.length()) { j ->
                        val s = styles.getJSONObject(j)
                        Style(s.getString("name"), s.getInt("id"))
                    },
                )
            }
        } finally {
            conn.disconnect()
        }
    }

    // Spinner は中身を入れた直後にも onItemSelected を呼ぶ。今の選択と同じ位置は利用者の操作ではないので保存しない。
    private fun bindSpeakers(characters: List<Character>, current: Int, characterSpinner: Spinner, styleSpinner: Spinner) {
        var characterIndex = characters.indexOfFirst { c -> c.styles.any { it.id == current } }.coerceAtLeast(0)
        var styleIndex = characters[characterIndex].styles.indexOfFirst { it.id == current }.coerceAtLeast(0)
        // 保存済みの ID が無い engine では合成に失敗する。表示する位置は選び直しても保存されないので、ここで保存する。
        if (characters.none { c -> c.styles.any { it.id == current } }) {
            Settings.setSpeaker(this, characters[characterIndex].styles[styleIndex].id)
        }

        fun adapter(names: List<String>) =
            ArrayAdapter(this, android.R.layout.simple_spinner_item, names).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }

        fun fillStyles() {
            styleSpinner.adapter = adapter(characters[characterIndex].styles.map { it.name })
            styleSpinner.setSelection(styleIndex)
        }

        characterSpinner.adapter = adapter(characters.map { it.name })
        characterSpinner.setSelection(characterIndex)
        fillStyles()
        characterSpinner.isEnabled = true
        styleSpinner.isEnabled = true

        characterSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                if (position == characterIndex) return
                characterIndex = position
                styleIndex = 0
                fillStyles()
                Settings.setSpeaker(this@MainActivity, characters[position].styles[0].id)
            }

            override fun onNothingSelected(parent: AdapterView<*>) {}
        }
        styleSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                if (position == styleIndex) return
                styleIndex = position
                Settings.setSpeaker(this@MainActivity, characters[characterIndex].styles[position].id)
            }

            override fun onNothingSelected(parent: AdapterView<*>) {}
        }
    }

    override fun onDestroy() {
        previewSpeaker.close()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // 話者一覧は onCreate でしか取得しないので、VOICEVOX の URL が変わったら作り直す。
        if (Settings.voicevoxUrl(this) != speakersUrl) {
            recreate()
            return
        }
        // listener は worker の thread から呼ばれる。
        GuideService.listener = {
            runOnUiThread {
                render()
                renderListeners()
            }
        }
        audioManager.registerAudioDeviceCallback(deviceCallback, null)
        render()
        renderListeners()
        pruneListeners()
    }

    override fun onPause() {
        GuideService.listener = null
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    private companion object {
        const val VOLUME_MIN = 1.0f
        const val PREVIEW_TEXT = "音量の確認です。次の{SA|サービスエリア}まで5キロ。"
    }
}
