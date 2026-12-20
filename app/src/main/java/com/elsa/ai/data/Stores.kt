package com.elsa.ai.data

import org.json.JSONArray
import org.json.JSONObject

/** Small JSON lists for notes, reminders and memories. */
class ListStore(private val prefs: Prefs, private val key: String) {
    fun all(): List<JSONObject> = synchronized(LOCK) {
        val arr = JSONArray(prefs.str(key, "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }
    }
    fun add(item: JSONObject) = synchronized(LOCK) { save(all() + item) }
    fun remove(id: Long) = synchronized(LOCK) { save(all().filter { it.optLong("id") != id }) }
    fun clear() = synchronized(LOCK) { save(emptyList()) }
    private fun save(items: List<JSONObject>) = prefs.put(key, JSONArray(items).toString())
    companion object { private val LOCK = Any() }
}
