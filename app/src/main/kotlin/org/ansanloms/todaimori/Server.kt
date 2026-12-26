package org.ansanloms.todaimori

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

sealed class ConversationResult {
    class Found(val config: JSONObject) : ConversationResult()

    object NotFound : ConversationResult()

    class Failed(val status: Int) : ConversationResult()
}

sealed class InputResult {
    object Accepted : InputResult()

    object NotFound : InputResult()

    class Failed(val status: Int) : InputResult()
}

object Server {
    private const val TIMEOUT_MILLIS = 10_000

    private fun url(context: Context, path: String): URL {
        val base = Settings.serverUrl(context)
        if (base.isEmpty()) throw IOException("server の URL が未設定")
        return URL(base + path)
    }

    fun putConversation(context: Context, id: String, config: JSONObject, onOpen: (HttpURLConnection) -> Unit = {}): Int {
        val conn = url(context, "/conversations/$id").openConnection() as HttpURLConnection
        try {
            onOpen(conn)
            conn.requestMethod = "PUT"
            conn.connectTimeout = TIMEOUT_MILLIS
            conn.readTimeout = TIMEOUT_MILLIS
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use {
                it.write(JSONObject().put("config", config).toString().toByteArray())
            }
            return conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    fun getConversation(context: Context, id: String): ConversationResult {
        val conn = url(context, "/conversations/$id").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = TIMEOUT_MILLIS
            conn.readTimeout = TIMEOUT_MILLIS
            return when (val status = conn.responseCode) {
                200 -> try {
                    val body = conn.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
                    ConversationResult.Found(JSONObject(body).getJSONObject("config"))
                } catch (e: org.json.JSONException) {
                    ConversationResult.Failed(status)
                }
                // 経路の無い server の 404 を「会話が無い」と読んでリスナを消さないよう、detail を持つ 404 だけを会話が無いとみなす。
                404 -> if (hasDetail(conn)) ConversationResult.NotFound else ConversationResult.Failed(status)
                else -> ConversationResult.Failed(status)
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun hasDetail(conn: HttpURLConnection): Boolean = try {
        val body = conn.errorStream?.use { it.readBytes() }?.toString(Charsets.UTF_8) ?: ""
        (JSONObject(body).opt("detail") as? String).orEmpty().isNotEmpty()
    } catch (e: org.json.JSONException) {
        false
    }

    fun postInput(context: Context, id: String, text: String): InputResult {
        val conn = url(context, "/conversations/$id/inputs").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_MILLIS
            conn.readTimeout = TIMEOUT_MILLIS
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use {
                it.write(JSONObject().put("text", text).put("synthetic", true).toString().toByteArray())
            }
            return when (val status = conn.responseCode) {
                202 -> InputResult.Accepted
                // getConversation と同じく、detail を持つ 404 だけを会話が無いとみなす。
                404 -> if (hasDetail(conn)) InputResult.NotFound else InputResult.Failed(status)
                else -> InputResult.Failed(status)
            }
        } finally {
            conn.disconnect()
        }
    }

    fun deleteConversation(context: Context, id: String): Int {
        val conn = url(context, "/conversations/$id").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "DELETE"
            conn.connectTimeout = TIMEOUT_MILLIS
            conn.readTimeout = TIMEOUT_MILLIS
            return conn.responseCode
        } finally {
            conn.disconnect()
        }
    }
}
