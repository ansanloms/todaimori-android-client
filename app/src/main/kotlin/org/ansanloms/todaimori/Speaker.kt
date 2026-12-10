package org.ansanloms.todaimori

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONObject

// 受けた文を VOICEVOX で音声にし、Bluetooth の出力があるときだけ 1 件ずつ鳴らす。
class Speaker(private val context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val queue = LinkedBlockingQueue<String>()
    private val thread = Thread({ run() }, "todaimori-speaker")

    // interrupt の flag は HTTP の実装に消されることがあるため、停止は flag でも伝える。
    @Volatile private var stopping = false
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var playbackDone: CountDownLatch? = null

    init {
        thread.start()
    }

    fun say(text: String) {
        if (!stopping) queue.offer(text)
    }

    // main thread から呼ばれる。thread の終了は待たず、待ちを解いて後始末は thread 側に任せる。
    fun close() {
        stopping = true
        queue.clear()
        connection?.disconnect()
        playbackDone?.countDown()
        thread.interrupt()
    }

    private fun run() {
        while (!stopping) {
            val text = try {
                queue.poll(1, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                null
            } ?: continue
            try {
                speak(text)
            } catch (e: Exception) {
                if (!stopping) Log.w(TAG, "鳴らせなかった", e)
            }
        }
    }

    private fun speak(text: String) {
        if (!hasBluetoothOutput(audioManager)) {
            Log.w(TAG, "Bluetooth の出力が無いため捨てた")
            return
        }
        val file = File.createTempFile("guide", ".wav", context.cacheDir)
        try {
            file.writeBytes(synthesize(text))
            if (stopping) return
            // 合成の最中に Bluetooth が切れた場合に、端末のスピーカーから鳴らさない。
            if (!hasBluetoothOutput(audioManager)) {
                Log.w(TAG, "Bluetooth の出力が無いため捨てた")
                return
            }
            play(file)
        } finally {
            file.delete()
        }
    }

    private fun synthesize(text: String): ByteArray {
        val speaker = Settings.speaker(context)
        val query = JSONObject(
            post(
                "/audio_query?text=${URLEncoder.encode(text, "UTF-8")}&speaker=$speaker",
                null,
            ).toString(Charsets.UTF_8),
        )
        query.put("speedScale", Settings.speedScale(context).toDouble())
        query.put("pitchScale", Settings.pitchScale(context).toDouble())
        query.put("intonationScale", Settings.intonationScale(context).toDouble())
        query.put("volumeScale", Settings.volumeScale(context).toDouble())
        return post("/synthesis?speaker=$speaker", query.toString().toByteArray())
    }

    private fun post(path: String, body: ByteArray?): ByteArray {
        val conn = URL(BuildConfig.VOICEVOX_URL + path).openConnection() as HttpURLConnection
        connection = conn
        try {
            // close が connection を見る前に stopping を立てた場合は、ここで自分で抜ける。
            if (stopping) throw IOException("停止中")
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_TIMEOUT_MILLIS
            conn.readTimeout = READ_TIMEOUT_MILLIS
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body) }
            }
            if (conn.responseCode != 200) throw IOException("POST $path: ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
            connection = null
        }
    }

    private fun play(file: File) {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .build()
        val granted = audioManager.requestAudioFocus(request)
        if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.w(TAG, "audio focus が取れず捨てた: $granted")
            return
        }
        var player: MediaPlayer? = null
        try {
            val done = CountDownLatch(1)
            playbackDone = done
            if (stopping) return
            // この thread は Looper を持たないので、listener は main looper に届く。main thread は待たせない。
            player = MediaPlayer().apply {
                setAudioAttributes(attributes)
                setDataSource(file.path)
                setOnCompletionListener { done.countDown() }
                setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "再生が失敗した: $what $extra")
                    done.countDown()
                    true
                }
                prepare()
            }
            val limit = (if (player.duration > 0) player.duration else DEFAULT_PLAY_LIMIT_MILLIS) +
                PLAY_MARGIN_MILLIS
            player.start()
            if (!done.await(limit.toLong(), TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "再生の完了が来ず先へ進んだ")
            }
        } finally {
            playbackDone = null
            try {
                player?.release()
            } catch (e: Exception) {
                Log.w(TAG, "MediaPlayer を解放できなかった", e)
            }
            audioManager.abandonAudioFocusRequest(request)
        }
    }

    companion object {
        private const val TAG = "todaimori"
        private const val CONNECT_TIMEOUT_MILLIS = 10_000
        private const val READ_TIMEOUT_MILLIS = 30_000
        private const val DEFAULT_PLAY_LIMIT_MILLIS = 60_000
        private const val PLAY_MARGIN_MILLIS = 5_000

        fun hasBluetoothOutput(audioManager: AudioManager): Boolean =
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            }
    }
}
