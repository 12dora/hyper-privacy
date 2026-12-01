package io.github.hyperprivacy.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * App-local memory of which one-time hints were already seen. A UI preference only: it never reaches
 * the hooks. Loaded once off the main thread at process start; until then a flag is `null` and the
 * UI treats the hint as seen rather than flashing it.
 */
internal object UiHints {
    private const val FILE_NAME = "ui_hints"
    private const val KEY_SELECT_SEEN = "select_seen"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mutableSelectSeen = MutableStateFlow<Boolean?>(null)
    private var prefs: SharedPreferences? = null

    /** Whether the Apps tab's "long-press to select" hint is done: dismissed, or multi-select was used. */
    val selectSeen: StateFlow<Boolean?> = mutableSelectSeen.asStateFlow()

    /** Must be called once, from [android.app.Application.onCreate]. */
    fun init(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val loaded = app.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
            prefs = loaded
            mutableSelectSeen.compareAndSet(null, loaded.getBoolean(KEY_SELECT_SEEN, false))
        }
    }

    fun markSelectSeen() {
        if (mutableSelectSeen.value == true) return
        mutableSelectSeen.value = true
        scope.launch { prefs?.edit { putBoolean(KEY_SELECT_SEEN, true) } }
    }
}
