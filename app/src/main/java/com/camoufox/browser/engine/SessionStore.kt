package com.camoufox.browser.engine

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * Persists the open tab list (URL + private flag) across process death so
 * the browser can restore the previous session on next launch. Full
 * back/forward history is additionally preserved by Gecko's own
 * SessionState when available; this store guarantees the tab set itself.
 */
class SessionStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("camoufox_session", Context.MODE_PRIVATE)

    fun save(tabs: List<Pair<String, Boolean>>, selectedUrl: String?) {
        val array = JSONArray()
        tabs.forEach { (url, privateFlag) ->
            array.put(
                org.json.JSONObject().apply {
                    put("url", url)
                    put("private", privateFlag)
                }
            )
        }
        prefs.edit()
            .putString(KEY_TABS, array.toString())
            .putString(KEY_SELECTED, selectedUrl)
            .apply()
    }

    fun load(): List<Pair<String, Boolean>> {
        val raw = prefs.getString(KEY_TABS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val obj = array.getJSONObject(i)
                obj.getString("url") to obj.getBoolean("private")
            }
        }.getOrDefault(emptyList())
    }

    fun clear() {
        prefs.edit().remove(KEY_TABS).remove(KEY_SELECTED).apply()
    }

    private companion object {
        const val KEY_TABS = "tabs"
        const val KEY_SELECTED = "selected"
    }
}
