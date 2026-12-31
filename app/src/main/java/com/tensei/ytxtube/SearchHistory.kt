package com.tensei.ytxtube

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue




object SearchHistory {
    private const val PREFS_NAME = "search_history_prefs"
    private const val KEY_HISTORY = "recent_queries"
    private const val KEY_HISTORY_ENC = "recent_queries_enc"
    private const val MAX_HISTORY = 30

    @Volatile private var prefs: SharedPreferences? = null
    @Volatile private var secure: SecureStore? = null
    var queries by mutableStateOf<List<String>>(emptyList())
        private set

    private var initialized = false

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        secure = SecureStore(context.applicationContext, PREFS_NAME)
        load()
    }

    @Synchronized
    private fun load() {
        // Encrypted store first; fall back to the legacy plaintext key once
        // and migrate it, so existing history survives the switch.
        val enc = secure?.get(KEY_HISTORY_ENC)
        val raw = enc ?: runCatching { prefs?.getString(KEY_HISTORY, null) }.getOrNull() ?: return
        queries = raw.split("\n").map { it.trim() }.filter { it.isNotBlank() }
        if (enc == null) persist()
    }

    @Synchronized
    private fun persist() {
        if (queries.isEmpty()) {
            secure?.remove(KEY_HISTORY_ENC)
        } else {
            secure?.put(KEY_HISTORY_ENC, queries.joinToString("\n"))
        }
        prefs?.edit()?.remove(KEY_HISTORY)?.apply()
    }

    @Synchronized
    fun add(query: String) {
        val q = query.replace('\n', ' ').replace('\r', ' ').trim()
        if (q.isBlank()) return
        val current = queries.toMutableList()
        current.removeAll { it.equals(q, ignoreCase = true) }
        current.add(0, q)
        val updated = current.take(MAX_HISTORY)
        queries = updated
        persist()
    }

    @Synchronized
    fun remove(query: String) {
        val updated = queries.filterNot { it.equals(query, ignoreCase = true) }
        queries = updated
        persist()
    }

    @Synchronized
    fun clear() {
        queries = emptyList()
        persist()
    }
}
