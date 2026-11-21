package com.ruskcoder.messages.data.whatsnew

import android.content.Context
import com.ruskcoder.messages.util.appJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One release in `assets/whats_new.json`, newest first in the file.
 *
 * [changes] maps a feature area ("FaceTime", "Chats") to what changed in it. JSON object order is
 * kept, so the areas show in the order they were written.
 */
@Serializable
data class WhatsNewEntry(
    val version: String,
    /** ISO date, `yyyy-MM-dd`. */
    val date: String,
    val changes: Map<String, List<String>> = emptyMap(),
) {
    /** What the seen-marker in settings stores: a date alone could repeat, a version alone could be reused. */
    val key: String get() = "$version@$date"

    val displayDate: String
        get() = runCatching { LocalDate.parse(date).format(DisplayDate) }.getOrDefault(date)
}

private val DisplayDate = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.getDefault())

object WhatsNew {
    @Volatile private var cached: List<WhatsNewEntry>? = null

    /** Every entry, newest first. Read from assets once, then held. */
    fun entries(context: Context): List<WhatsNewEntry> = cached ?: runCatching {
        context.applicationContext.assets.open("whats_new.json").bufferedReader().use { it.readText() }
            .let { appJson.decodeFromString(ListSerializer(WhatsNewEntry.serializer()), it) }
    }.getOrDefault(emptyList()).also { cached = it }
}
