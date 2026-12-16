package com.example.cryptokb

import android.content.Context

/**
 * Holds the unwrapped secret key IN MEMORY ONLY, for a limited window after the user authenticates.
 * Wiped on timeout, "Lock now", or screen-off. While locked, nothing can be decrypted or signed.
 */
object Session {
    @Volatile private var id: Pgp.Identity? = null
    @Volatile private var until = 0L

    val options = intArrayOf(1, 5, 15, 60)

    fun emojiMode(ctx: Context): Boolean =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("emoji_mode", false)

    fun setEmojiMode(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("emoji_mode", on).apply()

    val keyScales = floatArrayOf(0.88f, 1.0f, 1.12f)
    val keySizeLabels = arrayOf("Compact", "Gboard size", "Large")

    fun keySize(ctx: Context): Int =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("key_size", 1)

    fun setKeySize(ctx: Context, i: Int) =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putInt("key_size", i).apply()

    fun lockMinutes(ctx: Context): Int =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("lock_min", 5)

    fun setLockMinutes(ctx: Context, m: Int) =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putInt("lock_min", m).apply()

    /** Time left before auto-lock, as m:ss. */
    fun countdown(): String {
        val s = (maxOf(0L, until - System.currentTimeMillis()) + 999) / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    fun current(): Pgp.Identity? {
        val i = id
        if (i != null && System.currentTimeMillis() > until) { lock(); return null }
        return i
    }

    fun set(ctx: Context, identity: Pgp.Identity) {
        id = identity
        until = System.currentTimeMillis() + lockMinutes(ctx) * 60_000L
    }

    /** Call right after a successful Auth.prompt(). */
    fun unlock(ctx: Context): Boolean = try {
        set(ctx.applicationContext, Pgp.loadSecret(ctx.applicationContext)); true
    } catch (e: Exception) { false }

    fun lock() { id = null; until = 0L }
}
