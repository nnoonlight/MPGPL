package com.example.cryptokb

/**
 * Keyboard clipboard history. Lives in memory only (never written to disk) and is cleared when the screen
 * turns off, on cryptographic erase, or when the process dies. Sensitive-flagged clips are never recorded.
 */
object ClipHistory {
    private val list = ArrayDeque<String>()

    @Synchronized fun add(s: String) {
        if (s.isBlank() || s.length > 20000) return
        list.remove(s)
        list.addFirst(s)
        while (list.size > 12) list.removeLast()
    }

    @Synchronized fun items(): List<String> = list.toList()

    @Synchronized fun clear() { list.clear() }
}
