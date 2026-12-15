package com.example.cryptokb

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.pgpainless.PGPainless

/** A contact is a name plus their ASCII-armored OpenPGP public key (certificate). */
class Contact(val name: String, val armored: String) {
    val cert by lazy { PGPainless.readKeyRing().publicKeyRing(armored)!! }
}

object Contacts {
    private fun prefs(c: Context) = c.getSharedPreferences("contacts_pgp", Context.MODE_PRIVATE)

    fun all(c: Context): List<Contact> {
        val arr = JSONArray(prefs(c).getString("list", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Contact(o.getString("n"), o.getString("k"))
        }
    }

    private fun save(c: Context, list: List<Contact>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("n", it.name).put("k", it.armored)) }
        prefs(c).edit().putString("list", arr.toString()).apply()
    }

    fun add(c: Context, name: String, armored: String) {
        save(c, all(c).filter { it.name != name } + Contact(name, armored))
        if (prefs(c).getString("sel", null) == null) select(c, name)
    }

    fun remove(c: Context, name: String) = save(c, all(c).filter { it.name != name })

    fun clearAll(c: Context) = prefs(c).edit().clear().apply()

    fun findByFingerprint(c: Context, fp: String): Contact? =
        all(c).firstOrNull { Pgp.fingerprint(it.cert) == fp }

    /** "Alex" -> "Alex (2)" if the name is taken. */
    fun uniqueName(c: Context, base: String): String {
        val names = all(c).map { it.name }.toSet()
        if (base !in names) return base
        var i = 2
        while ("$base ($i)" in names) i++
        return "$base ($i)"
    }

    fun select(c: Context, name: String) = prefs(c).edit().putString("sel", name).apply()

    fun selected(c: Context): Contact? {
        val l = all(c)
        return l.firstOrNull { it.name == prefs(c).getString("sel", null) } ?: l.firstOrNull()
    }

    fun cycle(c: Context) {
        val l = all(c)
        if (l.isEmpty()) return
        val i = l.indexOfFirst { it.name == selected(c)?.name }
        select(c, l[(i + 1) % l.size].name)
    }
}
