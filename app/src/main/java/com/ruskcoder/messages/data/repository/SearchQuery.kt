package com.ruskcoder.messages.data.repository

/**
 * Turns what somebody typed into a search box into a full-text `MATCH` expression.
 *
 * Typed text is not an FTS query and must never be passed as one: a stray `"`, a `-`, an `OR` or a
 * `*` in the middle of a word is query syntax, and at best changes what is matched and at worst is a
 * syntax error that throws out of the DAO. So the input is split into words at anything that is not
 * a letter or digit — the same places the index's tokenizer splits — and every word is quoted and
 * made a prefix: "din tom" becomes `"din*" "tom*"`, which finds "dinner tomorrow". Words are ANDed,
 * which is what a search box means: every word you typed, somewhere in the message.
 *
 * The star goes inside the quotes. FTS4 reads `"din"*` as the exact word "din" followed by a stray
 * star the tokenizer throws away, so a half-typed word matched nothing and every keystroke fell
 * through to the substring scan.
 *
 * Splitting rather than deleting the punctuation is what lets "don't" find "don’t": the index stores
 * that as "don" and "t", whichever apostrophe the sender's keyboard used, so "dont" never matched.
 */
internal object SearchQuery {
    /** Null when nothing searchable is left, which the caller answers with the substring scan. */
    fun ftsMatch(query: String): String? {
        val words = query
            .split(NonWord)
            .filter { it.isNotEmpty() }
            // A pathological paste should not become a pathological query.
            .take(MaxWords)
        if (words.isEmpty()) return null
        return words.joinToString(" ") { "\"$it*\"" }
    }

    private val NonWord = Regex("[^\\p{L}\\p{N}]+")
    private const val MaxWords = 12
}
