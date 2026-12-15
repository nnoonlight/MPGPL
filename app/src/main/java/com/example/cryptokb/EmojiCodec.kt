package com.example.cryptokb

import java.io.ByteArrayOutputStream

/**
 * "Emoji mode": the binary OpenPGP message is written as one emoji per byte using a fixed
 * 256-emoji alphabet (all single code points, no skin tones / ZWJ sequences), prefixed with 🔐.
 * Pure re-encoding: security is exactly the underlying PGP message.
 */
object EmojiCodec {
    const val MARKER = 0x1F510   // 🔐 (not part of the alphabet)

    private val alphabet: IntArray = run {
        val l = ArrayList<Int>()
        for (r in listOf(0x1F600..0x1F64F, 0x1F680..0x1F6C5, 0x1F910..0x1F93A, 0x1F9C0..0x1F9FF)) l.addAll(r)
        l.take(256).toIntArray()
    }
    private val reverse = HashMap<Int, Int>().apply { alphabet.forEachIndexed { i, cp -> put(cp, i) } }

    fun encode(data: ByteArray): String {
        val sb = StringBuilder()
        sb.appendCodePoint(MARKER)
        for (b in data) sb.appendCodePoint(alphabet[b.toInt() and 0xFF])
        return sb.toString()
    }

    /** Finds the longest run of alphabet emojis in [text] (tolerating spaces, newlines, VS16) and decodes it. */
    fun decode(text: String): ByteArray? {
        var best: ByteArray? = null
        var cur = ByteArrayOutputStream()
        var i = 0
        while (i <= text.length) {
            var idx: Int? = null
            var breaks = true
            if (i < text.length) {
                val cp = text.codePointAt(i)
                i += Character.charCount(cp)
                idx = reverse[cp]
                breaks = idx == null && !(cp == 0xFE0F || cp == 0x200B || cp == MARKER || Character.isWhitespace(cp))
            } else {
                i++          // end of text: flush below
            }
            if (idx != null) {
                cur.write(idx)
            } else if (breaks || i > text.length) {
                if (cur.size() >= 80 && (best == null || cur.size() > best.size)) best = cur.toByteArray()
                cur = ByteArrayOutputStream()
            }
        }
        return best
    }
}
