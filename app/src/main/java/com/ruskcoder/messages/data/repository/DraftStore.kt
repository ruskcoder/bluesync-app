package com.ruskcoder.messages.data.repository

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The half-written message left in each conversation's send bar, kept across leaving the page.
 *
 * Text only: pictures and files staged in the draft point at outbox uris that are pruned on their
 * own schedule, so carrying them forward would bring back thumbnails of files that are gone.
 * A blank draft is no draft, and is removed rather than stored.
 */
class DraftStore(context: Context) {
    private val prefs = context.getSharedPreferences("drafts", Context.MODE_PRIVATE)

    private val _drafts = MutableStateFlow(
        prefs.all.mapNotNull { (id, value) -> (value as? String)?.takeIf { it.isNotBlank() }?.let { id to it } }.toMap()
    )

    /** Every conversation's draft, by chat id. */
    val drafts: StateFlow<Map<String, String>> = _drafts.asStateFlow()

    fun get(chatId: String): String = _drafts.value[chatId].orEmpty()

    fun set(chatId: String, text: String) {
        if (chatId.isBlank()) return
        if (text.isBlank()) {
            if (chatId !in _drafts.value) return
            _drafts.update { it - chatId }
            prefs.edit().remove(chatId).apply()
        } else {
            if (_drafts.value[chatId] == text) return
            _drafts.update { it + (chatId to text) }
            prefs.edit().putString(chatId, text).apply()
        }
    }
}
