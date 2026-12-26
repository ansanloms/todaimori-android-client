package org.ansanloms.todaimori

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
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

    // 前の再生が終わった時刻。todaimori-speaker thread だけが触る。
    private var lastPlayEndedAt: Long? = null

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
        val base = Settings.voicevoxUrl(context)
        if (base.isEmpty()) throw IOException("VOICEVOX の URL が未設定")
        val conn = URL(base + path).openConnection() as HttpURLConnection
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
            // 合成にかかる時間も無音に数えるため、鳴らす直前に判定する。
            val last = lastPlayEndedAt
            if ((last == null || SystemClock.elapsedRealtime() - last > CHIME_GAP_MILLIS) &&
                playChime(attributes, done)
            ) {
                return
            }
            // チャイムと間の待ちの間に Bluetooth が切れる場合がある。
            if (!hasBluetoothOutput(audioManager)) {
                Log.w(TAG, "Bluetooth の出力が無いため捨てた")
                return
            }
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
            lastPlayEndedAt = SystemClock.elapsedRealtime()
            playbackDone = null
            try {
                player?.release()
            } catch (e: Exception) {
                Log.w(TAG, "MediaPlayer を解放できなかった", e)
            }
            audioManager.abandonAudioFocusRequest(request)
        }
    }

    // close() で止められたら true を返す。チャイムの失敗は読み上げを妨げないため、false で先へ進む。
    private fun playChime(attributes: AudioAttributes, done: CountDownLatch): Boolean {
        val samples = CHIME
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setSampleRate(SAMPLE_RATE)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples.size * 2)
                .build()
            // static mode は write の後に play を呼ぶ。
            val written = track.write(samples, 0, samples.size)
            if (written < 0) {
                Log.w(TAG, "チャイムを書き込めなかった: $written")
                return false
            }
            track.play()
            // Bluetooth の出力が待機から復帰する間は再生位置が進まないため、末尾に届くまで待つ。
            val deadline = SystemClock.elapsedRealtime() + CHIME_WAIT_LIMIT_MILLIS
            while (track.playbackHeadPosition < written) {
                if (done.await(CHIME_POLL_MILLIS, TimeUnit.MILLISECONDS)) return true
                if (SystemClock.elapsedRealtime() >= deadline) {
                    Log.w(TAG, "チャイムの再生が末尾に届かず先へ進んだ")
                    return false
                }
            }
            // 声がチャイムに詰まって聞こえないよう、間をあける。
            return done.await(CHIME_PAUSE_MILLIS, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "チャイムを鳴らせなかった", e)
            return false
        } finally {
            try {
                track?.release()
            } catch (e: Exception) {
                Log.w(TAG, "AudioTrack を解放できなかった", e)
            }
        }
    }

    companion object {
        private const val TAG = "todaimori"
        private const val CONNECT_TIMEOUT_MILLIS = 10_000
        private const val READ_TIMEOUT_MILLIS = 30_000
        private const val DEFAULT_PLAY_LIMIT_MILLIS = 60_000
        private const val PLAY_MARGIN_MILLIS = 5_000

        // 前の再生が終わってからこれを超えて黙っていたときだけ、読み上げの前にチャイムを鳴らす。
        private const val CHIME_GAP_MILLIS = 5_000L
        private const val CHIME_POLL_MILLIS = 20L
        private const val CHIME_WAIT_LIMIT_MILLIS = 1_500L
        private const val CHIME_PAUSE_MILLIS = 300L
        private const val SAMPLE_RATE = 44_100
        private const val CHIME_MAX_AMPLITUDE = 0.30
        private const val CHIME_ATTACK_SECONDS = 0.015
        private const val CHIME_RELEASE_SECONDS = 0.02
        private const val CHIME_TOTAL_SECONDS = 0.48

        // 周波数 (Hz)・開始・長さ・減衰の時定数 (秒)。下がる 2 音 (A5 -> F5)。
        private const val CHIME_1_FREQUENCY = 880.00
        private const val CHIME_1_START = 0.00
        private const val CHIME_1_DURATION = 0.24
        private const val CHIME_1_DECAY = 0.10
        private const val CHIME_2_FREQUENCY = 698.46
        private const val CHIME_2_START = 0.18
        private const val CHIME_2_DURATION = 0.30
        private const val CHIME_2_DECAY = 0.12

        private val CHIME: ShortArray by lazy {
            val wave = DoubleArray((SAMPLE_RATE * CHIME_TOTAL_SECONDS).toInt())
            addTone(wave, CHIME_1_FREQUENCY, CHIME_1_START, CHIME_1_DURATION, CHIME_1_DECAY)
            addTone(wave, CHIME_2_FREQUENCY, CHIME_2_START, CHIME_2_DURATION, CHIME_2_DECAY)
            val peak = wave.maxOf { abs(it) }
            val scale = Short.MAX_VALUE * CHIME_MAX_AMPLITUDE / peak
            ShortArray(wave.size) { (wave[it] * scale).toInt().toShort() }
        }

        private fun addTone(
            wave: DoubleArray,
            frequency: Double,
            start: Double,
            duration: Double,
            decay: Double,
        ) {
            val first = (start * SAMPLE_RATE).toInt()
            val count = min((duration * SAMPLE_RATE).toInt(), wave.size - first)
            for (i in 0 until count) {
                val t = i.toDouble() / SAMPLE_RATE
                val envelope = min(1.0, t / CHIME_ATTACK_SECONDS) *
                    exp(-max(0.0, t - CHIME_ATTACK_SECONDS) / decay)
                val tail = min(1.0, (duration - t) / CHIME_RELEASE_SECONDS)
                wave[first + i] += sin(2 * PI * frequency * t) * envelope * tail
            }
        }

        fun hasBluetoothOutput(audioManager: AudioManager): Boolean =
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            }
    }
}
