package org.ansanloms.todaimori

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class Event(val label: String) {
    BLUETOOTH_CONNECTED("Bluetooth の音声機器をつないだ"),
    HOURLY("時報"),
}

data class Listener(val key: String, val conversationId: String, val event: Event, val prompt: String)

// 会話 android:set-event に投稿されたリスナの操作。
sealed class ListenerCommand {
    class Upsert(val listener: Listener, val config: JSONObject?) : ListenerCommand()
    class Remove(val key: String) : ListenerCommand()

    companion object {
        private const val MAX_LENGTH = 128

        // 検証に外れたら null。Context も通信も使わない。
        fun parse(text: String): ListenerCommand? {
            val obj = try {
                JSONObject(text.trim())
            } catch (e: org.json.JSONException) {
                return null
            }
            val key = obj.opt("key") as? String ?: return null
            if (key.isEmpty() || key.length > MAX_LENGTH) return null
            return when (obj.opt("op")) {
                "remove" -> Remove(key)
                "upsert" -> {
                    val conversationId = obj.opt("conversationId") as? String ?: return null
                    if (!Listeners.isValidConversationId(conversationId)) return null
                    val eventName = obj.opt("event") as? String ?: return null
                    val event = Event.values().firstOrNull { it.name == eventName } ?: return null
                    val prompt = obj.opt("prompt") as? String ?: return null
                    if (prompt.isBlank()) return null
                    val config = if (obj.has("config")) obj.opt("config") as? JSONObject ?: return null else null
                    Upsert(Listener(key, conversationId, event, prompt), config)
                }
                else -> null
            }
        }
    }
}

// 出来事が起きたときに会話へ送るプロンプトを SharedPreferences に持つ。
object Listeners {
    private const val NAME = "settings"
    private const val KEY_LISTENERS = "listeners"
    private val ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]*$")

    fun isValidConversationId(id: String): Boolean = id.length <= 128 && ID_PATTERN.matches(id)

    private fun prefs(context: Context) = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun all(context: Context): List<Listener> = read(context)

    @Synchronized
    fun save(context: Context, listener: Listener) {
        val list = read(context).toMutableList()
        val index = list.indexOfFirst { it.key == listener.key }
        if (index >= 0) list[index] = listener else list.add(listener)
        write(context, list)
    }

    @Synchronized
    fun remove(context: Context, key: String): Boolean {
        val list = read(context)
        val kept = list.filter { it.key != key }
        if (kept.size == list.size) return false
        write(context, kept)
        return true
    }

    @Synchronized
    fun removeByConversation(context: Context, conversationId: String) {
        val list = read(context)
        val kept = list.filter { it.conversationId != conversationId }
        if (kept.size != list.size) write(context, kept)
    }

    fun newConversationId(): String = "android:listener-" + "%08x".format((Math.random() * 0x1_0000_0000L).toLong())

    private fun read(context: Context): List<Listener> {
        val text = prefs(context).getString(KEY_LISTENERS, null) ?: return emptyList()
        val array = try {
            JSONArray(text)
        } catch (e: org.json.JSONException) {
            return emptyList()
        }
        val result = mutableListOf<Listener>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val event = Event.values().firstOrNull { it.name == item.optString("event") } ?: continue
            val key = item.optString("key")
            val conversationId = item.optString("conversationId")
            if (key.isEmpty() || conversationId.isEmpty()) continue
            result.add(Listener(key, conversationId, event, item.optString("prompt")))
        }
        return result
    }

    private fun write(context: Context, list: List<Listener>) {
        val array = JSONArray()
        list.forEach {
            array.put(
                JSONObject()
                    .put("key", it.key)
                    .put("conversationId", it.conversationId)
                    .put("event", it.event.name)
                    .put("prompt", it.prompt),
            )
        }
        prefs(context).edit().putString(KEY_LISTENERS, array.toString()).apply()
    }
}
