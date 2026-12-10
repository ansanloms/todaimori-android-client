package org.ansanloms.todaimori

import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

object Server {
    private const val TIMEOUT_MILLIS = 10_000

    fun putConversation(id: String, config: JSONObject, onOpen: (HttpURLConnection) -> Unit = {}): Int {
        val conn = URL("${BuildConfig.SERVER_URL}/conversations/$id").openConnection() as HttpURLConnection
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
}
