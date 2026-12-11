package org.ansanloms.todaimori

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import org.json.JSONObject

class GuideService : Service() {
    private val notifyLock = Any()
    @Volatile private var worker: Thread? = null
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var stopping = false
    @Volatile private var state = "接続中"
    // 案内の通知の ID。worker の thread からだけ進める。
    private var nextMessageId = FIRST_MESSAGE_ID
    private lateinit var speaker: Speaker

    // sender thread と receive / onStartCommand の間で共有する。pendingEvents と connected は senderLock の中でだけ読み書きする。
    private val senderLock = Object()
    private val pendingEvents = LinkedHashSet<Event>()
    private var connected = false
    private val sender = Thread({ runSender() }, "todaimori-sender")

    // android:set-event の反映。SSE の受信 thread で PUT を待つと受信が止まるため別 thread にし、届いた順を保つ。
    private val registrar = Executors.newSingleThreadExecutor { Thread(it, "todaimori-registrar") }

    // 時報の alarm の設定・取り消しと stopping の判定を直列にする。onDestroy の後に alarm が残らないようにする。
    private val alarmLock = Any()
    // 入れてある alarm の時刻。入れていなければ null。alarmLock の中でだけ読み書きする。
    private var hourlyAt: Long? = null
    private lateinit var hourlyWakeLock: PowerManager.WakeLock
    private val hourlyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // onReceive が戻ると AlarmManager の wake lock が外れるため、送信の thread が動くあいだ CPU を起こしておく。
            // 送信の完了は伝わらないので、解放は時間切れに任せる。
            hourlyWakeLock.acquire(WAKE_LOCK_MILLIS)
            // fire が例外を投げても hourlyAt が古いまま残らないよう、入れ直しを先に行う。
            synchronized(alarmLock) {
                hourlyAt = null
                // 受けた直後に時計が少し戻っていても同じ正時を入れ直さないよう、1 分後を基準にする。
                scheduleHourly(System.currentTimeMillis() + 60_000)
            }
            fire(Event.HOURLY)
        }
    }
    // 時計やタイムゾーンが変わったら、入れてある alarm を捨てて入れ直す。
    private val timeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            synchronized(alarmLock) {
                hourlyAt = null
                scheduleHourly()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        speaker = Speaker(this)
        hourlyWakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "todaimori:hourly")
            .also { it.setReferenceCounted(false) }
        registerReceiver(hourlyReceiver, IntentFilter(ACTION_HOURLY), Context.RECEIVER_NOT_EXPORTED)
        // system の broadcast は、特権 app 由来のものが NOT_EXPORTED では届かない。この 2 つは保護された broadcast で、system しか送れない。
        registerReceiver(
            timeChangeReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            },
            Context.RECEIVER_EXPORTED,
        )
        sender.start()
        instance = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Settings.setEnabled(this, false)
            stopSelf()
            return START_NOT_STICKY
        }

        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "案内の受信", NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(MESSAGE_CHANNEL_ID, "案内", NotificationManager.IMPORTANCE_LOW),
        )
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
            startRefused = false
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Log.w(TAG, "前面で起動できない", e)
            startRefused = true
            listener?.invoke()
            stopSelf()
            return START_NOT_STICKY
        }

        scheduleHourly()

        if (intent?.action == ACTION_EVENT) {
            Event.values().firstOrNull { it.name == intent.getStringExtra(EXTRA_EVENT) }?.let { fire(it) }
        }

        if (worker == null) {
            // 再起動後も残っている案内の ID と重ならないよう、その次から採番する。
            nextMessageId = messageNotifications(manager).maxOfOrNull { it.id + 1 } ?: FIRST_MESSAGE_ID
            worker = Thread({ run() }, "todaimori-receiver").also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        // keep-alive で readLine が timeout せず、HTTP 実装が割り込みの flag を消すこともあるため、停止は flag で伝える。
        synchronized(notifyLock) {
            stopping = true
            getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            current = null
        }
        // stopping を立てた後に取り消すので、これ以後の scheduleHourly は alarm を入れない。
        synchronized(alarmLock) {
            getSystemService(AlarmManager::class.java).cancel(hourlyPendingIntent())
            hourlyAt = null
        }
        unregisterReceiver(hourlyReceiver)
        unregisterReceiver(timeChangeReceiver)
        if (hourlyWakeLock.isHeld) hourlyWakeLock.release()
        listener?.invoke()
        speaker.close()
        synchronized(senderLock) {
            pendingEvents.clear()
            senderLock.notifyAll()
        }
        sender.interrupt()
        registrar.shutdownNow()
        worker?.interrupt()
        // 読み取りで止まっている thread は interrupt では抜けないため、接続を閉じて例外で抜けさせる。
        connection?.disconnect()
        worker = null
        super.onDestroy()
    }

    // 出来事を溜めるだけで、送るのは sender thread。SSE がつながるまでは送らない。
    // StartReceiver の thread からも呼ばれる。stopping と pendingEvents は senderLock の中で見る。
    fun fire(event: Event) {
        synchronized(senderLock) {
            if (stopping) return
            pendingEvents.add(event)
            senderLock.notifyAll()
        }
    }

    // どの thread からも呼べる。入れてある alarm は動かさない。遅れて届いていない alarm を次の正時へ置き換えると、時報が 1 回飛ぶ。
    // base は次の正時を数え始める時刻。
    fun scheduleHourly(base: Long = System.currentTimeMillis()) {
        synchronized(alarmLock) {
            if (stopping) return
            val alarmManager = getSystemService(AlarmManager::class.java)
            val pendingIntent = hourlyPendingIntent()
            if (Listeners.all(this).none { it.event == Event.HOURLY }) {
                alarmManager.cancel(pendingIntent)
                hourlyAt = null
                return
            }
            if (hourlyAt != null) return
            val at = ZonedDateTime.ofInstant(Instant.ofEpochMilli(base), ZoneId.systemDefault())
                .truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
            if (alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pendingIntent)
            } else {
                Log.w(TAG, "正確な alarm が許可されていない。時報は正時からずれることがある")
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pendingIntent)
            }
            hourlyAt = at
        }
    }

    private fun hourlyPendingIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            this,
            0,
            Intent(ACTION_HOURLY).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun runSender() {
        while (true) {
            val event = synchronized(senderLock) {
                try {
                    while (!stopping && !(connected && pendingEvents.isNotEmpty())) senderLock.wait()
                } catch (e: InterruptedException) {
                    return
                }
                if (stopping) return
                val first = pendingEvents.first()
                pendingEvents.remove(first)
                first
            }
            for (listener in Listeners.all(this).filter { it.event == event }) {
                if (stopping) return
                try {
                    when (val result = Server.postInput(listener.conversationId, listener.prompt)) {
                        InputResult.Accepted -> {}
                        InputResult.NotFound -> {
                            if (stopping) return
                            Listeners.removeByConversation(this, listener.conversationId)
                            scheduleHourly()
                            GuideService.listener?.invoke()
                        }
                        is InputResult.Failed ->
                            Log.w(TAG, "入力を送れなかった: ${listener.conversationId} ${result.status}")
                    }
                } catch (e: InterruptedException) {
                    return
                } catch (e: Exception) {
                    if (stopping) return
                    Log.w(TAG, "入力を送れなかった: ${listener.conversationId}", e)
                }
            }
        }
    }

    private fun run() {
        while (!stopping) {
            try {
                update("接続中")
                ensureConversation()
                receive()
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                if (stopping) return
                Log.w(TAG, "受信が切れた", e)
            }
            update("再接続待ち")
            if (stopping) return
            Log.i(TAG, "SSE: ${RETRY_MILLIS / 1000} 秒後に張り直す")
            try {
                Thread.sleep(RETRY_MILLIS)
            } catch (e: InterruptedException) {
                return
            }
        }
    }

    // 会話が無いと messages が 404 になる。この会話では実行を起こさないので config の値は使われない。
    private fun ensureConversation() {
        val config = JSONObject().put("model", "haiku").put("effort", "low")
        try {
            for (id in listOf(BuildConfig.CONVERSATION_ID, SET_EVENT_CONVERSATION_ID)) {
                val code = Server.putConversation(id, config) {
                    connection = it
                    // PUT を出す前に止まっていたら、onOpen から例外で抜ける。
                    if (stopping) throw StoppedException()
                }
                if (code != 200 && code != 201) {
                    // set-event の失敗で GET /events と android:guide の通知を止めない。
                    if (id == SET_EVENT_CONVERSATION_ID) {
                        Log.w(TAG, "PUT conversation を受け付けなかった: $id $code")
                    } else {
                        throw java.io.IOException("PUT conversation: $code")
                    }
                }
            }
        } catch (e: StoppedException) {
            return
        } finally {
            connection = null
        }
    }

    private class StoppedException : RuntimeException()

    private fun receive() {
        val conn = URL("${BuildConfig.SERVER_URL}/events").openConnection() as HttpURLConnection
        connection = conn
        try {
            // onDestroy が connection を見る前に stopping を立てた場合は、ここで自分で閉じる。
            if (stopping) return
            conn.connectTimeout = CONNECT_TIMEOUT_MILLIS
            // server の keep-alive は 15 秒ごと。届かなければ切れたとみなす。
            conn.readTimeout = READ_TIMEOUT_MILLIS
            conn.setRequestProperty("Accept", "text/event-stream")
            if (conn.responseCode != 200) throw java.io.IOException("GET events: ${conn.responseCode}")
            update("")
            Log.i(TAG, "SSE: 接続した")
            // 応答を得た後に送るため、この時点から溜めた出来事を流す。
            synchronized(senderLock) {
                connected = true
                senderLock.notifyAll()
            }
            var lastElapsed = SystemClock.elapsedRealtime()
            var lastUptime = SystemClock.uptimeMillis()
            // 経過は眠っている間も進み、動いていた時間は止まる。差で眠っていたかを見分ける。
            fun sinceLast() =
                "最後の行から経過 ${(SystemClock.elapsedRealtime() - lastElapsed) / 1000} 秒、" +
                    "うち動いていた時間 ${(SystemClock.uptimeMillis() - lastUptime) / 1000} 秒"
            try {
                conn.inputStream.bufferedReader().use { reader ->
                    while (!stopping) {
                        val line = reader.readLine()
                        if (line == null) {
                            Log.i(TAG, "SSE: 接続が閉じた (EOF): ${sinceLast()}")
                            break
                        }
                        val elapsed = SystemClock.elapsedRealtime()
                        val uptime = SystemClock.uptimeMillis()
                        if (elapsed - lastElapsed > GAP_LOG_MILLIS) {
                            Log.i(TAG, "SSE: 受信の間が空いた: ${sinceLast()}")
                        }
                        lastElapsed = elapsed
                        lastUptime = uptime
                        if (line.startsWith("data:")) handle(line.removePrefix("data:").trim())
                    }
                }
            } catch (e: java.io.IOException) {
                if (!stopping) Log.i(TAG, "SSE: 読み込みが例外で切れた: ${sinceLast()}")
                throw e
            }
        } finally {
            synchronized(senderLock) { connected = false }
            conn.disconnect()
            connection = null
        }
    }

    private fun handle(data: String) {
        val text = try {
            val event = JSONObject(data)
            val id = event.getJSONObject("conversation").getString("id")
            when (event.getString("type")) {
                "message.posted" -> when (id) {
                    BuildConfig.CONVERSATION_ID -> {}
                    SET_EVENT_CONVERSATION_ID -> {
                        // 通知も読み上げもしない。
                        val command = ListenerCommand.parse(event.getJSONObject("message").getString("text"))
                        if (command == null) {
                            Log.w(TAG, "set-event: 形式が合わないので捨てた")
                        } else {
                            try {
                                registrar.execute { apply(command) }
                            } catch (e: RejectedExecutionException) {
                                // 停止中。
                            }
                        }
                        return
                    }
                    else -> return
                }
                "message.created" -> if (Listeners.all(this).none { it.conversationId == id }) return
                "failure" -> {
                    if (Listeners.all(this).any { it.conversationId == id }) {
                        val failure = event.getJSONObject("failure")
                        val detail = failure.optString("detail").ifEmpty { failure.optString("title") }
                        Log.w(TAG, "会話の実行が失敗した: $id $detail")
                    }
                    return
                }
                else -> return
            }
            event.getJSONObject("message").getString("text")
        } catch (e: org.json.JSONException) {
            return
        }
        val display = Reading.displayText(text)
        Log.i(TAG, display)
        postMessage(display)
        speaker.say(Reading.readingText(text))
    }

    // registrar の thread で動く。connection は触らない (onOpen を渡さない)。
    private fun apply(command: ListenerCommand) {
        if (stopping) return
        when (command) {
            is ListenerCommand.Upsert -> {
                val listener = command.listener
                val config = command.config
                if (config != null) {
                    // 手動登録 (ListenerEditActivity) と揃える。
                    if (!config.has("permissionMode")) config.put("permissionMode", "dontAsk")
                    try {
                        val code = Server.putConversation(listener.conversationId, config)
                        if (code != 200 && code != 201) {
                            Log.w(TAG, "set-event: 会話を作れなかったので保存しない: ${listener.conversationId} $code")
                            return
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "set-event: 会話を作れなかったので保存しない: ${listener.conversationId}", e)
                        return
                    }
                }
                Listeners.save(this, listener)
                Log.i(TAG, "set-event: 保存した: ${listener.key} ${listener.conversationId} ${listener.event}")
            }
            is ListenerCommand.Remove -> {
                if (Listeners.remove(this, command.key)) {
                    Log.i(TAG, "set-event: 消した: ${command.key}")
                } else {
                    Log.w(TAG, "set-event: 該当するリスナが無い: ${command.key}")
                }
            }
        }
        scheduleHourly()
        GuideService.listener?.invoke()
    }

    private fun messageNotifications(manager: NotificationManager) =
        manager.activeNotifications.filter {
            it.notification.group == GROUP_MESSAGES &&
                it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
        }

    private fun postMessage(display: String) {
        val manager = getSystemService(NotificationManager::class.java)
        // notify の反映の時期が決まっていないため、ID は active から引き直さず counter で振る。
        val active = messageNotifications(manager).sortedBy { it.postTime }
        active.take(maxOf(0, active.size - (MAX_MESSAGES - 1))).forEach { manager.cancel(it.id) }
        manager.notify(
            nextMessageId++,
            Notification.Builder(this, MESSAGE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_anchor)
                .setContentTitle("todaimori")
                .setContentText(display)
                .setStyle(Notification.BigTextStyle().bigText(display))
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true)
                .setGroup(GROUP_MESSAGES)
                .build(),
        )
        manager.notify(
            SUMMARY_ID,
            Notification.Builder(this, MESSAGE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_anchor)
                .setContentTitle("todaimori")
                .setGroup(GROUP_MESSAGES)
                .setGroupSummary(true)
                // 重要度を上げたときに summary が重ねて鳴らないようにする。
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .build(),
        )
    }

    private fun update(newState: String) {
        state = newState
        synchronized(notifyLock) {
            // onDestroy が null に戻した後に worker が書き戻さないよう、同じ lock で見る。空文字は接続済みで待っている状態。
            if (stopping) return
            current = newState.ifEmpty { STATE_WAITING }
        }
        refresh()
        listener?.invoke()
    }

    private fun refresh() {
        // 判定と notify の間に onDestroy が割り込むと、消した通知が戻る。onDestroy の cancel と同じ lock で直列にする。
        synchronized(notifyLock) {
            if (stopping) return
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, GuideService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_anchor)
            .setContentTitle(if (state.isEmpty()) "todaimori" else "todaimori: $state")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
    }

    companion object {
        const val STATE_WAITING = "受信待ち"

        // 動いていないとき null。画面が読む。listener は worker の thread からも呼ばれる。
        @Volatile var current: String? = null
        @Volatile var listener: (() -> Unit)? = null

        // 動いている service。onCreate で入れ、onDestroy で外す。
        @Volatile var instance: GuideService? = null

        // 起動を拒まれたとき true。onDestroy が current を null に戻すので、current とは別に持つ。
        @Volatile var startRefused: Boolean = false

        private const val TAG = "todaimori"
        private const val SET_EVENT_CONVERSATION_ID = "android:set-event"
        private const val CHANNEL_ID = "guide"
        private const val NOTIFICATION_ID = 1
        private const val MESSAGE_CHANNEL_ID = "guide-messages"
        private const val GROUP_MESSAGES = "guide-messages"
        private const val SUMMARY_ID = 2
        private const val FIRST_MESSAGE_ID = 100
        private const val MAX_MESSAGES = 20
        const val ACTION_EVENT = "org.ansanloms.todaimori.EVENT"
        const val EXTRA_EVENT = "event"
        private const val ACTION_HOURLY = "org.ansanloms.todaimori.HOURLY"
        private const val ACTION_STOP = "org.ansanloms.todaimori.STOP"
        private const val CONNECT_TIMEOUT_MILLIS = 10_000
        private const val READ_TIMEOUT_MILLIS = 45_000
        private const val RETRY_MILLIS = 5_000L
        private const val WAKE_LOCK_MILLIS = 30_000L
        // server の keep-alive は 15 秒ごと。1 回分の遅れが見えるよう 20 秒にする。
        private const val GAP_LOG_MILLIS = 20_000L
    }
}
