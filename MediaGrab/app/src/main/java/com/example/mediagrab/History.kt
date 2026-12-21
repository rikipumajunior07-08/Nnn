package com.example.mediagrab

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject

data class Visit(val url: String, val title: String, val time: Long)

/** Riwayat peramban (maks. 500, terbaru di atas). */
object History {
    val items = mutableStateListOf<Visit>()
    private var ctx: Context? = null
    private fun sp() = ctx?.getSharedPreferences("history", Context.MODE_PRIVATE)

    fun init(c: Context) {
        if (ctx != null) return
        ctx = c.applicationContext
        runCatching {
            val a = JSONArray(sp()?.getString("items", "[]"))
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                items.add(Visit(it.getString("u"), it.optString("t"), it.optLong("w")))
            }
        }
    }

    fun add(url: String, title: String) {
        if (!url.startsWith("http")) return
        val old = items.firstOrNull { it.url == url }
        if (old != null) items.remove(old)
        items.add(0, Visit(url, title.ifBlank { old?.title ?: "" }, System.currentTimeMillis()))
        while (items.size > 500) items.removeAt(items.lastIndex)
        save()
    }

    fun setTitle(url: String, title: String) {
        val i = items.indexOfFirst { it.url == url }
        if (i >= 0 && title.isNotBlank() && items[i].title != title) { items[i] = items[i].copy(title = title); save() }
    }

    fun clear() { items.clear(); save() }

    fun search(q: String): List<Visit> =
        items.filter { it.url.contains(q, true) || it.title.contains(q, true) }.take(5)

    private fun save() {
        val a = JSONArray()
        items.forEach { a.put(JSONObject().put("u", it.url).put("t", it.title).put("w", it.time)) }
        sp()?.edit()?.putString("items", a.toString())?.apply()
    }
}
