package com.example.cryptokb

import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.InsetDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Gboard-proportioned keyboard: 46dp keys on a 58dp row pitch, ~5dp gaps, 46dp top strip
 * (our Encrypt/Read toolbar plays the role of Gboard's suggestion strip).
 */
class CryptoIME : InputMethodService() {
    private var symbols = false
    private var symPage = 0
    private var shift = 0            // 0 = off, 1 = next letter, 2 = caps lock
    private var shownUpper = false
    private var lastShiftTap = 0L
    private var lastSpace = 0L
    private var pwField = false
    private var builtSize = -1

    private lateinit var p: Ui.Palette
    private lateinit var frame: FrameLayout
    private lateinit var keysBox: LinearLayout
    private lateinit var bar: LinearLayout
    private lateinit var toBtn: KeyView
    private lateinit var lockBtn: KeyView
    private lateinit var emojiBtn: KeyView
    private lateinit var out: TextView
    private lateinit var previewTv: TextView
    private var shiftBtn: KeyView? = null
    private val letterKeys = mutableListOf<Pair<Char, KeyView>>()

    private val handler = Handler(Looper.getMainLooper())
    private val clearOut = Runnable { if (::out.isInitialized) { out.text = ""; out.visibility = View.GONE } }
    private val repeatDel = object : Runnable {
        override fun run() { doDelete(); handler.postDelayed(this, 45) }
    }

    private val clip by lazy { getSystemService(ClipboardManager::class.java) }
    // Auto-handle a PGP message the moment it's copied while this keyboard is active.
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (::out.isInitialized) decryptFrom(clipText(), quiet = true)
    }

    override fun onCreate() {
        super.onCreate()
        clip.addPrimaryClipChangedListener(clipListener)
    }

    override fun onDestroy() {
        clip.removePrimaryClipChangedListener(clipListener)
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode() = false   // never take over the whole screen in landscape

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::bar.isInitialized) setInputView(onCreateInputView())   // re-theme / re-size
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!::bar.isInitialized) return
        if (builtSize != Session.keySize(this)) { setInputView(onCreateInputView()); return }
        val t = info?.inputType ?: 0
        val cls = t and InputType.TYPE_MASK_CLASS
        val v = t and InputType.TYPE_MASK_VARIATION
        pwField = (cls == InputType.TYPE_CLASS_TEXT && (v == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
            (cls == InputType.TYPE_CLASS_NUMBER && v == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        bar.visibility = if (pwField) View.GONE else View.VISIBLE   // no crypto buttons on password fields
        out.visibility = View.GONE
        updateTo(); updateLockIcon(); updateEmojiChip(); autoShift()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        handler.removeCallbacks(clearOut); handler.removeCallbacks(repeatDel)
        if (::previewTv.isInitialized) previewTv.visibility = View.GONE
        if (::out.isInitialized) { out.text = ""; out.visibility = View.GONE }  // never leave plaintext on screen
    }

    // ---------- sizing (Gboard proportions) ----------

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private val landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private fun scale() = Session.keyScales[Session.keySize(this)]
    private fun faceDp() = ((if (landscape) 36 else 46) * scale()).toInt()
    private fun insetY() = dp(if (landscape) 3 else 6)
    private fun cellH() = dp(faceDp()) + 2 * insetY()
    private fun toolCell() = dp(if (landscape) 40 else 46)

    // ---------- key building ----------

    private fun makeKey(
        label: String, weight: Float, face: Int, fg: Int, sizeSp: Float,
        cell: Int, insetYpx: Int, radiusDp: Int
    ): KeyView {
        val k = KeyView(this)
        k.text = label; k.contentDescription = label
        k.fg = fg; k.textSizePx = sp(sizeSp)
        k.hintSizePx = sp(11f); k.hintColor = p.sub
        k.hintInsetXPx = dp(7).toFloat(); k.hintTopPx = insetYpx + dp(4).toFloat()
        val pressed = if (face == p.accent) Ui.dim(p.accent) else p.pressed
        val ix = (resources.displayMetrics.density * 2.5f).toInt()
        k.background = InsetDrawable(Ui.pressable(this, face, pressed, radiusDp), ix, insetYpx, ix, insetYpx)
        k.layoutParams = LinearLayout.LayoutParams(0, cell, weight)
        return k
    }

    /** Toolbar chip (acts on tap). */
    private fun tapKey(label: String, weight: Float, face: Int, fg: Int, sizeSp: Float, onClick: () -> Unit): KeyView {
        val k = makeKey(label, weight, face, fg, sizeSp, toolCell(), dp(3), 100)
        k.setOnClickListener { k.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onClick() }
        return k
    }

    /** Typing key: preview bubble while held, commits on release, optional long-press alternate. */
    private fun fastKey(
        label: String, weight: Float, face: Int, fg: Int, sizeSp: Float, radiusDp: Int = 10,
        hint: String = "", preview: Boolean = false, onTap: (String) -> Unit
    ): KeyView {
        val k = makeKey(label, weight, face, fg, sizeSp, cellH(), insetY(), radiusDp)
        k.hint = hint
        var fired = false
        val longPress = Runnable {
            fired = true
            k.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            hidePreview(); type(hint)
        }
        k.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fired = false; v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (preview) showPreview(k)
                    if (hint.isNotEmpty()) handler.postDelayed(longPress, 380)
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false; handler.removeCallbacks(longPress); hidePreview()
                    if (!fired) onTap(k.text)
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false; handler.removeCallbacks(longPress); hidePreview()
                }
            }
            true
        }
        return k
    }

    private fun charKey(ch: Char, isLetter: Boolean, hint: String = ""): KeyView {
        val k = fastKey(ch.toString(), 1f, p.key, p.text, 22f, hint = hint, preview = true) { s ->
            if (isLetter && shift == 1) shift = 0
            type(s)
        }
        if (isLetter) letterKeys.add(ch to k)
        return k
    }

    private fun delKey(): KeyView {
        val k = makeKey("⌫", 1.5f, p.keyAlt, p.text, 20f, cellH(), insetY(), 10)
        k.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    doDelete()
                    handler.postDelayed(repeatDel, 380)   // hold to keep deleting
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false; handler.removeCallbacks(repeatDel)
                }
            }
            true
        }
        return k
    }

    /**
     * Preview bubble is a plain child of the keyboard's own FrameLayout, positioned from the key's
     * location relative to that frame - so it always lands directly above the pressed key.
     */
    private fun showPreview(k: KeyView) {
        if (k.width == 0 || frame.width == 0) return
        val a = IntArray(2); val f = IntArray(2)
        k.getLocationInWindow(a); frame.getLocationInWindow(f)
        val w = k.width + dp(6)
        val h = k.height + dp(8)
        val x = (a[0] - f[0] + k.width / 2 - w / 2).coerceIn(0, maxOf(0, frame.width - w))
        val y = maxOf(0, a[1] - f[1] + insetY() - h)
        val lp = previewTv.layoutParams as FrameLayout.LayoutParams
        lp.width = w; lp.height = h
        previewTv.layoutParams = lp
        previewTv.text = k.text
        previewTv.translationX = x.toFloat(); previewTv.translationY = y.toFloat()
        previewTv.visibility = View.VISIBLE
        previewTv.bringToFront()
    }

    private fun hidePreview() { if (::previewTv.isInitialized) previewTv.visibility = View.GONE }

    private fun row(): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        return r
    }

    private fun spacer(weight: Float) = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, weight) }

    // ---------- layout ----------

    override fun onCreateInputView(): View {
        p = Ui.palette(this)
        builtSize = Session.keySize(this)

        frame = FrameLayout(this)
        frame.setBackgroundColor(p.kbBg)

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(3), dp(4), dp(3), dp(6))
        frame.addView(col, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        out = TextView(this)
        out.setTextColor(p.text); out.textSize = 15f; out.maxLines = 6
        out.setPadding(dp(14), dp(10), dp(14), dp(10))
        out.background = Ui.shape(this, p.surface, 14)
        out.visibility = View.GONE
        out.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(3), 0, dp(3), dp(4)) }
        col.addView(out)

        bar = row()
        toBtn = tapKey("", 2.0f, p.keyAlt, p.text, 14f) { Contacts.cycle(this); updateTo() }
        bar.addView(toBtn)
        bar.addView(tapKey("Encrypt", 1.8f, p.accent, p.onAccent, 15f) { encryptField() })
        bar.addView(tapKey("Read", 1.3f, p.keyAlt, p.accent, 15f) { decryptButton() })
        emojiBtn = tapKey("😀", 0.9f, p.keyAlt, p.text, 17f) { toggleEmoji() }
        bar.addView(emojiBtn)
        lockBtn = tapKey("🔒", 0.8f, p.keyAlt, p.text, 17f) { toggleLock() }
        bar.addView(lockBtn)
        bar.addView(tapKey("🌐", 0.8f, p.keyAlt, p.text, 17f) {
            if (!switchToNextInputMethod(false))
                getSystemService(InputMethodManager::class.java).showInputMethodPicker()
        })
        col.addView(bar)

        keysBox = LinearLayout(this)
        keysBox.orientation = LinearLayout.VERTICAL
        col.addView(keysBox)

        previewTv = TextView(this)
        previewTv.textSize = 30f; previewTv.gravity = Gravity.CENTER
        previewTv.setTextColor(p.text)
        previewTv.setPadding(0, 0, 0, dp(8))
        previewTv.background = Ui.shape(this, p.keyAlt, 12)
        previewTv.elevation = dp(6).toFloat()
        previewTv.visibility = View.GONE
        frame.addView(previewTv, FrameLayout.LayoutParams(dp(48), dp(60)))

        updateTo(); updateLockIcon(); updateEmojiChip(); render()
        return frame
    }

    private fun updateTo() {
        val c = Contacts.selected(this)
        toBtn.text = if (c == null) "No contacts" else "To: ${c.name} ⟳"
    }

    /** Emoji chip is highlighted while emoji mode is on. */
    private fun updateEmojiChip() {
        val on = Session.emojiMode(this)
        val face = if (on) p.accent else p.keyAlt
        val ix = (resources.displayMetrics.density * 2.5f).toInt()
        emojiBtn.background = InsetDrawable(
            Ui.pressable(this, face, if (on) Ui.dim(p.accent) else p.pressed, 100), ix, dp(3), ix, dp(3)
        )
        emojiBtn.fg = if (on) p.onAccent else p.text
        emojiBtn.invalidate()
    }

    private fun toggleEmoji() {
        val on = !Session.emojiMode(this)
        Session.setEmojiMode(this, on)
        updateEmojiChip()
        show(if (on) "😀 Emoji mode ON: Encrypt now writes your message as emojis (longer)."
        else "Emoji mode off: Encrypt writes a PGP text block.")
    }

    private fun updateLockIcon() {
        lockBtn.text = if (Session.current() != null) "🔓" else "🔒"
    }

    private fun render() {
        keysBox.removeAllViews(); letterKeys.clear(); shiftBtn = null
        val rows = if (!symbols) listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        else if (symPage == 0) listOf("1234567890", "@#\$%&-+()/", "*\"':;!?_")
        else listOf("1234567890", "~`|<>{}[]^", "=\\€£¥°…±")
        val digitHints = "1234567890"
        rows.forEachIndexed { i, chars ->
            val r = row()
            if (!symbols && i == 1) r.addView(spacer(0.5f))
            if (i == 2) {
                if (!symbols) {
                    val sb = fastKey("⇧", 1.5f, p.keyAlt, p.text, 20f) { onShiftTap() }
                    shiftBtn = sb; r.addView(sb)
                } else {
                    r.addView(fastKey(if (symPage == 0) "=\\<" else "?123", 1.5f, p.keyAlt, p.text, 16f) {
                        symPage = 1 - symPage; render()
                    })
                }
            }
            chars.forEachIndexed { j, ch ->
                val hint = if (!symbols && i == 0) digitHints[j].toString() else ""
                r.addView(charKey(ch, isLetter = !symbols, hint = hint))
            }
            if (!symbols && i == 1) r.addView(spacer(0.5f))
            if (i == 2) r.addView(delKey())
            keysBox.addView(r)
        }
        val b = row()
        b.addView(fastKey(if (symbols) "ABC" else "?123", 1.5f, p.keyAlt, p.text, 16f) {
            symbols = !symbols; symPage = 0; render()
        })
        b.addView(charKey(',', false))
        b.addView(fastKey("space", 4.2f, p.key, p.sub, 14f) { space() })
        b.addView(charKey('.', false))
        b.addView(fastKey("⏎", 1.6f, p.accent, p.onAccent, 22f, radiusDp = 100) { enter() })
        keysBox.addView(b)
        shownUpper = false
        updateCase(force = true)
    }

    // ---------- typing behaviour ----------

    private fun type(s: String) { currentInputConnection?.commitText(s, 1); autoShift() }

    private fun doDelete() { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL); autoShift() }

    private fun onShiftTap() {
        val now = SystemClock.uptimeMillis()
        shift = when {
            shift == 2 -> 0
            now - lastShiftTap < 350 -> 2          // double-tap = caps lock
            shift == 1 -> 0
            else -> 1
        }
        lastShiftTap = now
        updateCase()
    }

    /** Capitalise automatically at the start of sentences, when the field asks for it. */
    private fun autoShift() {
        if (shift != 2 && !symbols) {
            val ei = currentInputEditorInfo
            val caps = if (ei != null) currentInputConnection?.getCursorCapsMode(ei.inputType) ?: 0 else 0
            shift = if (caps != 0) 1 else 0
        }
        updateCase()
    }

    private fun updateCase(force: Boolean = false) {
        if (!::keysBox.isInitialized) return
        val up = shift > 0 && !symbols
        if (force || up != shownUpper) {
            letterKeys.forEach { (c, k) -> k.text = (if (up) c.uppercaseChar() else c).toString() }
            shownUpper = up
        }
        shiftBtn?.let { sb ->
            sb.text = when (shift) { 2 -> "⇪"; 1 -> "⬆"; else -> "⇧" }
            val face = if (shift > 0) p.accent else p.keyAlt
            val ix = (resources.displayMetrics.density * 2.5f).toInt()
            sb.background = InsetDrawable(
                Ui.pressable(this, face, if (shift > 0) Ui.dim(p.accent) else p.pressed, 10),
                ix, insetY(), ix, insetY()
            )
            sb.fg = if (shift > 0) p.onAccent else p.text
            sb.invalidate()
        }
    }

    /** Double-space becomes ". " (not in password fields). */
    private fun space() {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        val before = ic.getTextBeforeCursor(2, 0)?.toString() ?: ""
        if (!pwField && now - lastSpace < 400 && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
            ic.deleteSurroundingText(1, 0); ic.commitText(". ", 1); lastSpace = 0
        } else {
            ic.commitText(" ", 1); lastSpace = now
        }
        autoShift()
    }

    private fun enter() {
        val ei = currentInputEditorInfo
        val action = (ei?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        if (ei == null || (ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0 ||
            action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED
        ) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER) else sendDefaultEditorAction(true)
        autoShift()
    }

    private fun show(s: String) {
        out.text = s; out.visibility = View.VISIBLE
        handler.removeCallbacks(clearOut)
        handler.postDelayed(clearOut, 15_000)   // decrypted text disappears after 15 s
    }

    // ---------- lock ----------

    private fun launchUnlock() {
        startActivity(Intent(this, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun toggleLock() {
        if (Session.current() != null) { Session.lock(); updateLockIcon(); show("🔒 Locked.") }
        else launchUnlock()
    }

    /** Returns the unlocked identity, or starts the unlock prompt and returns null. */
    private fun unlockedOrPrompt(): Pgp.Identity? {
        Session.current()?.let { return it }
        if (!Pgp.hasKey(this)) { show("Open the CryptoKB app and create your key first."); return null }
        show("🔒 Locked. Unlock, then press the button again.")
        launchUnlock()
        return null
    }

    // ---------- crypto actions ----------

    private fun encryptField() {
        val ic = currentInputConnection ?: return
        val me = unlockedOrPrompt() ?: return
        val to = Contacts.selected(this) ?: return show("Add a contact in the CryptoKB app first.")
        val before = ic.getTextBeforeCursor(20000, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(20000, 0)?.toString() ?: ""
        val plain = before + after
        if (plain.isBlank()) return show("Type a message first, then press Encrypt.")
        val emoji = Session.emojiMode(this)
        val text = try {
            val bytes = Pgp.encrypt(me, to, plain, armor = !emoji)
            if (emoji) EmojiCodec.encode(bytes) else String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            return show("Encryption failed: ${e.message}")
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(before.length, after.length)
        ic.commitText(text, 1)
        ic.endBatchEdit()
        show("🔒 Encrypted for ${to.name}${if (emoji) " as emojis 😀" else ""}. Press send.")
    }

    private fun clipText(): String? =
        clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()

    private fun decryptButton() {
        val ic = currentInputConnection
        val selected = ic?.getSelectedText(0)?.toString()
        val field = ((ic?.getTextBeforeCursor(20000, 0) ?: "").toString() +
            (ic?.getTextAfterCursor(20000, 0) ?: "").toString())
        val src = listOf(selected, clipText(), field).firstOrNull { it != null && Pgp.extractMessage(it) != null }
        decryptFrom(src, quiet = false)
    }

    private fun decryptFrom(src: String?, quiet: Boolean) {
        val data = src?.let { Pgp.extractMessage(it) }
        if (data == null) {
            if (!quiet) show("No encrypted message found. Copy or select one first.")
            return
        }
        val me = Session.current()
        if (me == null) {
            if (quiet) show("🔒 Encrypted message copied. Unlock (🔒) and press Read.")
            else unlockedOrPrompt()
            return
        }
        val r = Pgp.decrypt(me, data, Contacts.all(this))
        show(
            if (r != null) {
                val who = if (r.signer != null) "✔ signed by ${r.signer}" else "⚠ not signed by a known contact"
                "🔓 ${r.text}\n$who"
            } else "Couldn't decrypt: not encrypted to your key, or the message was altered."
        )
    }
}
