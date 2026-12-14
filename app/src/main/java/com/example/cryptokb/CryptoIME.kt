package io.github.nnoonlight.mpgpl

import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

class CryptoIME : InputMethodService() {
    private var symbols = false
    private var shift = 0            // 0 = off, 1 = next letter, 2 = caps lock
    private var shownUpper = false
    private var lastShiftTap = 0L
    private var lastSpace = 0L
    private var pwField = false
    private var builtSize = -1

    private lateinit var p: Ui.Palette
    private lateinit var keysBox: LinearLayout
    private lateinit var bar: LinearLayout
    private lateinit var toBtn: Button
    private lateinit var lockBtn: Button
    private lateinit var out: TextView
    private var shiftBtn: Button? = null
    private val letterKeys = mutableListOf<Pair<Char, Button>>()
    private var preview: PopupWindow? = null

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
        if (::bar.isInitialized) setInputView(onCreateInputView())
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
        // Never offer crypto buttons on password fields.
        bar.visibility = if (pwField) View.GONE else View.VISIBLE
        out.visibility = View.GONE
        updateTo(); updateLockIcon(); autoShift()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        handler.removeCallbacks(clearOut); handler.removeCallbacks(repeatDel)
        hidePreview()
        if (::out.isInitialized) { out.text = ""; out.visibility = View.GONE }  // never leave plaintext on screen
    }

    // ---------- sizing ----------

    private fun dp(v: Int) = Ui.dp(this, v)
    private val landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private fun scale() = Session.keyScales[Session.keySize(this)]
    private fun keyH() = dp(((if (landscape) 40 else 54) * scale()).toInt())
    private fun numH() = dp(((if (landscape) 32 else 44) * scale()).toInt())
    private fun toolH() = dp(if (landscape) 38 else 44)

    // ---------- key building ----------

    private fun makeKey(label: String, weight: Float, face: Int, fg: Int, size: Float, h: Int): Button {
        val b = Button(this)
        b.text = label; b.isAllCaps = false; b.textSize = size
        b.setTextColor(fg); b.setPadding(0, 0, 0, 0); b.includeFontPadding = false
        b.stateListAnimator = null
        b.minHeight = 0; b.minimumHeight = 0; b.minWidth = 0; b.minimumWidth = 0
        val pressed = if (face == p.accent) Ui.dim(p.accent) else p.pressed
        b.background = Ui.keyDrawable(this, face, pressed, 9)
        b.layoutParams = LinearLayout.LayoutParams(0, h, weight).apply {
            setMargins(dp(2), dp(2), dp(2), dp(2))
        }
        return b
    }

    /** Toolbar-style key: acts on tap. */
    private fun tapKey(label: String, weight: Float, face: Int, fg: Int, size: Float, onClick: () -> Unit): Button {
        val b = makeKey(label, weight, face, fg, size, toolH())
        b.setOnClickListener { b.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onClick() }
        return b
    }

    /** Typing key: fires the instant the finger lands (faster than waiting for release), with a preview bubble. */
    private fun fastKey(
        label: String, weight: Float, face: Int, fg: Int, size: Float, h: Int,
        showPreview: Boolean = false, onDown: (String) -> Unit
    ): Button {
        val b = makeKey(label, weight, face, fg, size, h)
        b.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    val s = b.text.toString()
                    if (showPreview) showPreview(v, s)
                    onDown(s)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; hidePreview() }
            }
            true
        }
        return b
    }

    private fun charKey(ch: Char, h: Int, isLetter: Boolean): Button {
        val b = fastKey(ch.toString(), 1f, p.key, p.text, 22f, h, showPreview = true) { s ->
            if (isLetter && shift == 1) shift = 0
            type(s)
        }
        if (isLetter) letterKeys.add(ch to b)
        return b
    }

    private fun delKey(h: Int): Button {
        val b = makeKey("⌫", 1.5f, p.keyAlt, p.text, 20f, h)
        b.setOnTouchListener { v, e ->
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
        return b
    }

    private fun showPreview(anchor: View, s: String) {
        try {
            hidePreview()
            val tv = TextView(this)
            tv.text = s; tv.textSize = 30f; tv.gravity = Gravity.CENTER
            tv.setTextColor(p.text); tv.background = Ui.shape(this, p.surface, 12)
            tv.elevation = dp(8).toFloat()
            val w = dp(56); val h = dp(68)
            val pw = PopupWindow(tv, w, h)
            pw.isTouchable = false; pw.isFocusable = false
            pw.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            val loc = IntArray(2); anchor.getLocationOnScreen(loc)
            val maxX = resources.displayMetrics.widthPixels - w
            val x = (loc[0] + anchor.width / 2 - w / 2).coerceIn(0, maxX)
            pw.showAtLocation(anchor, Gravity.NO_GRAVITY, x, loc[1] - h - dp(4))
            preview = pw
        } catch (e: Exception) { /* preview is cosmetic */ }
    }

    private fun hidePreview() { preview?.dismiss(); preview = null }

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
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(p.kbBg)
        root.setPadding(dp(3), dp(6), dp(3), dp(8))

        out = TextView(this)
        out.setTextColor(p.text); out.textSize = 15f; out.maxLines = 6
        out.setPadding(dp(12), dp(8), dp(12), dp(8))
        out.background = Ui.shape(this, p.surface, 12)
        out.visibility = View.GONE
        out.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(3), 0, dp(3), dp(4)) }
        root.addView(out)

        bar = row()
        toBtn = tapKey("", 2.4f, p.keyAlt, p.text, 14f) { Contacts.cycle(this); updateTo() }
        bar.addView(toBtn)
        bar.addView(tapKey("Encrypt", 2f, p.accent, p.onAccent, 15f) { encryptField() })
        bar.addView(tapKey("Read", 1.5f, p.accent, p.onAccent, 15f) { decryptButton() })
        lockBtn = tapKey("🔒", 0.9f, p.keyAlt, p.text, 17f) { toggleLock() }
        bar.addView(lockBtn)
        bar.addView(tapKey("🌐", 0.9f, p.keyAlt, p.text, 17f) {
            if (!switchToNextInputMethod(false))
                getSystemService(InputMethodManager::class.java).showInputMethodPicker()
        })
        root.addView(bar)

        keysBox = LinearLayout(this)
        keysBox.orientation = LinearLayout.VERTICAL
        root.addView(keysBox)
        updateTo(); updateLockIcon(); render()
        return root
    }

    private fun updateTo() {
        val c = Contacts.selected(this)
        toBtn.text = if (c == null) "No contacts" else "To: ${c.name} ⟳"
    }

    private fun updateLockIcon() {
        lockBtn.text = if (Session.current() != null) "🔓" else "🔒"
    }

    private fun render() {
        keysBox.removeAllViews(); letterKeys.clear(); shiftBtn = null
        val rows = if (symbols) listOf("1234567890", "@#\$%&-+()/", "*\"':;!?_=", "~|<>{}[]\\")
        else listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")
        rows.forEachIndexed { i, chars ->
            val r = row()
            val h = if (i == 0) numH() else keyH()
            if (i == 2 && !symbols) r.addView(spacer(0.5f))
            if (i == 3 && !symbols) {
                val sb = fastKey("⇧", 1.5f, p.keyAlt, p.text, 20f, h) { onShiftTap() }
                shiftBtn = sb; r.addView(sb)
            }
            chars.forEach { ch -> r.addView(charKey(ch, h, isLetter = !symbols && i > 0)) }
            if (i == 2 && !symbols) r.addView(spacer(0.5f))
            if (i == 3) r.addView(delKey(h))
            keysBox.addView(r)
        }
        val h = keyH()
        val b = row()
        b.addView(fastKey(if (symbols) "ABC" else "?123", 1.5f, p.keyAlt, p.text, 16f, h) {
            symbols = !symbols; render()
        })
        b.addView(charKey(',', h, false))
        b.addView(fastKey("space", 4.2f, p.key, p.sub, 14f, h) { space() })
        b.addView(charKey('.', h, false))
        b.addView(fastKey("⏎", 1.6f, p.accent, p.onAccent, 22f, h) { enter() })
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
            letterKeys.forEach { (c, b) -> b.text = (if (up) c.uppercaseChar() else c).toString() }
            shownUpper = up
        }
        shiftBtn?.let { sb ->
            sb.text = when (shift) { 2 -> "⇪"; 1 -> "⬆"; else -> "⇧" }
            val face = if (shift > 0) p.accent else p.keyAlt
            sb.background = Ui.keyDrawable(this, face, if (shift > 0) Ui.dim(p.accent) else p.pressed, 9)
            sb.setTextColor(if (shift > 0) p.onAccent else p.text)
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
        val armored = try {
            Pgp.encrypt(me, to, plain)
        } catch (e: Exception) {
            return show("Encryption failed: ${e.message}")
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(before.length, after.length)
        ic.commitText(armored, 1)
        ic.endBatchEdit()
        show("🔒 Encrypted for ${to.name}. Press send.")
    }

    private fun clipText(): String? =
        clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()

    private fun decryptButton() {
        val ic = currentInputConnection
        val selected = ic?.getSelectedText(0)?.toString()
        val field = ((ic?.getTextBeforeCursor(20000, 0) ?: "").toString() +
            (ic?.getTextAfterCursor(20000, 0) ?: "").toString())
        val src = listOf(selected, clipText(), field).firstOrNull { it?.contains("BEGIN PGP MESSAGE") == true }
        decryptFrom(src, quiet = false)
    }

    private fun decryptFrom(src: String?, quiet: Boolean) {
        val block = src?.let { Pgp.extractBlock(it, "MESSAGE") }
        if (block == null) {
            if (!quiet) show("No PGP message found. Copy or select one first.")
            return
        }
        val me = Session.current()
        if (me == null) {
            if (quiet) show("🔒 Encrypted message copied. Unlock (🔒) and press Read.")
            else unlockedOrPrompt()
            return
        }
        val r = Pgp.decrypt(me, block, Contacts.all(this))
        show(
            if (r != null) {
                val who = if (r.signer != null) "✔ signed by ${r.signer}" else "⚠ not signed by a known contact"
                "🔓 ${r.text}\n$who"
            } else "Couldn't decrypt: not encrypted to your key, or the message was altered."
        )
    }
}
