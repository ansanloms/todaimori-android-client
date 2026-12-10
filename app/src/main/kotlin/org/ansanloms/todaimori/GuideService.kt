package org.ansanloms.todaimori

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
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

    override fun onCreate() {
        super.onCreate()
        speaker = Speaker(this)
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

        if (worker == null) {
            // 再起動後も残っている案内の ID と重ならないよう、その次から採番する。
            nextMessageId = messageNotifications(manager).maxOfOrNull { it.id + 1 } ?: FIRST_MESSAGE_ID
            worker = Thread({ run() }, "todaimori-receiver").also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        // keep-alive で readLine が timeout せず、HTTP 実装が割り込みの flag を消すこともあるため、停止は flag で伝える。
        synchronized(notifyLock) {
            stopping = true
            getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            current = null
        }
        listener?.invoke()
        speaker.close()
        worker?.interrupt()
        // 読み取りで止まっている thread は interrupt では抜けないため、接続を閉じて例外で抜けさせる。
        connection?.disconnect()
        worker = null
        super.onDestroy()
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
        val url = "${BuildConfig.SERVER_URL}/conversations/${BuildConfig.CONVERSATION_ID}"
        val conn = URL(url).openConnection() as HttpURLConnection
        connection = conn
        try {
            if (stopping) return
            conn.requestMethod = "PUT"
            conn.connectTimeout = CONNECT_TIMEOUT_MILLIS
            conn.readTimeout = CONNECT_TIMEOUT_MILLIS
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use {
                it.write("""{"config":{"model":"haiku","effort":"low"}}""".toByteArray())
            }
            val code = conn.responseCode
            if (code != 200 && code != 201) throw java.io.IOException("PUT conversation: $code")
        } finally {
            conn.disconnect()
            connection = null
        }
    }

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
            conn.disconnect()
            connection = null
        }
    }

    private fun handle(data: String) {
        val text = try {
            val event = JSONObject(data)
            if (event.getString("type") != "message.posted") return
            if (event.getJSONObject("conversation").getString("id") != BuildConfig.CONVERSATION_ID) return
            event.getJSONObject("message").getString("text")
        } catch (e: org.json.JSONException) {
            return
        }
        val display = Reading.displayText(text)
        Log.i(TAG, display)
        postMessage(display)
        speaker.say(Reading.readingText(text))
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

        // 起動を拒まれたとき true。onDestroy が current を null に戻すので、current とは別に持つ。
        @Volatile var startRefused: Boolean = false

        private const val TAG = "todaimori"
        private const val CHANNEL_ID = "guide"
        private const val NOTIFICATION_ID = 1
        private const val MESSAGE_CHANNEL_ID = "guide-messages"
        private const val GROUP_MESSAGES = "guide-messages"
        private const val SUMMARY_ID = 2
        private const val FIRST_MESSAGE_ID = 100
        private const val MAX_MESSAGES = 20
        private const val ACTION_STOP = "org.ansanloms.todaimori.STOP"
        private const val CONNECT_TIMEOUT_MILLIS = 10_000
        private const val READ_TIMEOUT_MILLIS = 45_000
        private const val RETRY_MILLIS = 5_000L
        // server の keep-alive は 15 秒ごと。1 回分の遅れが見えるよう 20 秒にする。
        private const val GAP_LOG_MILLIS = 20_000L
    }
}
