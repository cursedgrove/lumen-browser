package com.lumen.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Small persistent store for bookmarks, history and settings (SharedPreferences + JSON). */
class Store(context: Context) {
    data class Entry(val title: String, val url: String)

    private val prefs = context.getSharedPreferences("lumen", Context.MODE_PRIVATE)

    var home: String
        get() = prefs.getString("home", DEFAULT_HOME) ?: DEFAULT_HOME
        set(v) = prefs.edit().putString("home", v).apply()

    var desktopMode: Boolean
        get() = prefs.getBoolean("desktop", true)
        set(v) = prefs.edit().putBoolean("desktop", v).apply()

    var claudeOpen: Boolean
        get() = prefs.getBoolean("claudeOpen", true)
        set(v) = prefs.edit().putBoolean("claudeOpen", v).apply()

    var claudeWide: Boolean
        get() = prefs.getBoolean("claudeWide", false)
        set(v) = prefs.edit().putBoolean("claudeWide", v).apply()

    var savedTabs: List<String>
        get() {
            val arr = JSONArray(prefs.getString("tabs", "[]"))
            return (0 until arr.length()).map { arr.getString(it) }
        }
        set(v) = prefs.edit().putString("tabs", JSONArray(v).toString()).apply()

    var savedTabIndex: Int
        get() = prefs.getInt("tabIndex", 0)
        set(v) = prefs.edit().putInt("tabIndex", v).apply()

    fun bookmarks(): List<Entry> = load("bookmarks")

    fun isBookmarked(url: String) = bookmarks().any { it.url == url }

    /** Returns true if the page is now bookmarked. */
    fun toggleBookmark(title: String, url: String): Boolean {
        val list = bookmarks().toMutableList()
        val existing = list.indexOfFirst { it.url == url }
        return if (existing >= 0) {
            list.removeAt(existing); save("bookmarks", list); false
        } else {
            list.add(0, Entry(title.ifBlank { url }, url)); save("bookmarks", list); true
        }
    }

    fun removeBookmark(url: String) = save("bookmarks", bookmarks().filter { it.url != url })

    fun history(): List<Entry> = load("history")

    fun addHistory(title: String, url: String) {
        if (!url.startsWith("http")) return
        val list = listOf(Entry(title.ifBlank { url }, url)) + history().filter { it.url != url }
        save("history", list.take(500))
    }

    fun clearHistory() = save("history", emptyList())

    private fun load(key: String): List<Entry> {
        val arr = JSONArray(prefs.getString(key, "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Entry(o.optString("title"), o.optString("url"))
        }
    }

    private fun save(key: String, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("title", it.title).put("url", it.url)) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    companion object {
        const val DEFAULT_HOME = "https://www.google.com"
    }
}
