package org.ansanloms.todaimori

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class Event(val label: String) {
    BLUETOOTH_CONNECTED("Bluetooth の音声機器をつないだ"),
    HOURLY("時報"),
}

data class Listener(val key: String, val conversationId: String, val event: Event, val prompt: String)

// 出来事が起きたときに会話へ送るプロンプトを SharedPreferences に持つ。
object Listeners {
    private const val NAME = "settings"
    private const val KEY_LISTENERS = "listeners"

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
    fun remove(context: Context, key: String) {
        val list = read(context)
        val kept = list.filter { it.key != key }
        if (kept.size != list.size) write(context, kept)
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
