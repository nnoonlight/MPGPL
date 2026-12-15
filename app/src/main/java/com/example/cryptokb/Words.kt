package com.example.cryptokb

import android.content.Context

/** Offline word suggestions: a bundled list (most common first) plus words you have typed. */
object Words {
    @Volatile private var rank: LinkedHashMap<String, Int> = LinkedHashMap()

    fun load(ctx: Context) {
        if (rank.isNotEmpty()) return
        val app = ctx.applicationContext
        Thread {
            val m = LinkedHashMap<String, Int>()
            app.assets.open("words.txt").bufferedReader().forEachLine { m[it] = m.size }
            rank = m
        }.start()
    }

    private fun learned(ctx: Context) = ctx.getSharedPreferences("words", Context.MODE_PRIVATE)
    private fun settings(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = settings(ctx).getBoolean("suggest", true)
    fun setEnabled(ctx: Context, on: Boolean) = settings(ctx).edit().putBoolean("suggest", on).apply()

    fun learn(ctx: Context, word: String) {
        if (word.length < 2 || word.length > 20) return
        val w = word.lowercase()
        val p = learned(ctx)
        if (!p.contains(w) && p.all.size >= 1000) return
        p.edit().putInt(w, p.getInt(w, 0) + 1).apply()
    }

    fun forget(ctx: Context, word: String) = learned(ctx).edit().remove(word.lowercase()).apply()
    fun clear(ctx: Context) = learned(ctx).edit().clear().commit()

    fun suggest(ctx: Context, typed: String): List<String> {
        val t = typed.lowercase()
        // A new word has to be typed twice before it is offered.
        val mine = learned(ctx).all.entries
            .filter { it.key != t && it.key.startsWith(t) && ((it.value as Int) > 1 || it.key in rank) }
            .sortedByDescending { it.value as Int }.map { it.key }
        val found = LinkedHashSet<String>(mine.take(2))
        val dict = rank
        for (w in dict.keys) {
            if (found.size >= 2) break
            if (w != t && w.startsWith(t)) found.add(w)
        }
        // Typos: known words one edit away.
        if (found.size < 2 && t.length >= 3 && t !in dict)
            found.addAll(edits(t).filter { it in dict }.sortedBy { dict[it] })
        return found.take(2).map { w ->
            if (typed.first().isUpperCase()) w.replaceFirstChar { it.uppercaseChar() } else w
        }
    }

    private fun edits(w: String): Set<String> {
        val out = HashSet<String>()
        for (i in 0..w.length) {
            val a = w.substring(0, i)
            val b = w.substring(i)
            if (b.isNotEmpty()) out.add(a + b.drop(1))
            if (b.length > 1) out.add(a + b[1] + b[0] + b.drop(2))
            for (c in 'a'..'z') {
                out.add(a + c + b)
                if (b.isNotEmpty()) out.add(a + c + b.drop(1))
            }
        }
        return out
    }
}
