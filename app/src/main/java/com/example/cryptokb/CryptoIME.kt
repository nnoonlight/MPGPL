package com.example.cryptokb

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.InsetDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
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
import android.widget.ScrollView
import android.widget.TextView

/**
 * Gboard-proportioned keyboard: 46dp keys on a 58dp row pitch, ~5dp gaps, 46dp top strip
 * (our Encrypt/Read toolbar plays the role of Gboard's suggestion strip).
 */
class CryptoIME : InputMethodService() {
    private var symbols = false
    private var symPage = 0
    private var panel = 0            // 0 = keys, 1 = emoji picker, 2 = clipboard
    private var emojiCat = 0
    private var shift = 0            // 0 = off, 1 = next letter, 2 = caps lock
    private var shownUpper = false
    private var lastShiftTap = 0L
    private var lastSpace = 0L
    private var pwField = false
    private var noSuggest = false
    private lateinit var strip: LinearLayout
    private var dismissedWord = false   // chevron pressed: keep the tools up until the word ends
    private var numKind = 0          // 0 = letters, else the InputType class: number, phone, date/time
    private var copyable: String? = null   // decrypted text that a swipe can copy
    private var builtSize = -1
    private var builtTheme = ""

    private lateinit var p: Ui.Palette
    private lateinit var frame: FrameLayout
    private lateinit var keysBox: LinearLayout
    private lateinit var bar: LinearLayout
    private lateinit var toBtn: KeyView
    private lateinit var lockBtn: KeyView
    private lateinit var emojiBtn: KeyView
    private lateinit var out: TextView
    private lateinit var slider: View
    private lateinit var previewTv: TextView
    private var shiftBtn: KeyView? = null
    private val letterKeys = mutableListOf<Pair<Char, KeyView>>()

    private val handler = Handler(Looper.getMainLooper())
    private val clearOut = Runnable { hideOut() }
    // While unlocked, the lock button counts down to auto-lock.
    private var wasOpen = false
    private val tick = object : Runnable {
        override fun run() {
            if (!::lockBtn.isInitialized) return
            val open = Session.current() != null
            if (wasOpen && !open) hideOut()
            if (open || wasOpen) updateLockIcon()
            wasOpen = open
            handler.postDelayed(this, 500)
        }
    }
    private val repeatDel = object : Runnable {
        override fun run() { doDelete(); handler.postDelayed(this, 45) }
    }

    private val clip by lazy { getSystemService(ClipboardManager::class.java) }
    // Auto-handle a PGP message the moment it's copied while this keyboard is active.
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        recordClip()
        // Only act now if the keyboard is on screen; otherwise it is picked up when the keyboard opens.
        if (::out.isInitialized && isInputViewShown) checkClipboard()
    }

    private var handledClip = 0   // hash of the clip already acted on, so it is handled once

    /** A new encrypted message on the clipboard is announced (or decrypted, if unlocked) once. */
    private fun checkClipboard() {
        if (pwField) return
        val t = clipText() ?: return
        if (t.hashCode() == handledClip || Pgp.extractMessage(t) == null) return
        handledClip = t.hashCode()
        decryptFrom(t, quiet = true)
    }

    override fun onCreate() {
        super.onCreate()
        Words.load(this)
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
        val t = info?.inputType ?: 0
        val cls = t and InputType.TYPE_MASK_CLASS
        val v = t and InputType.TYPE_MASK_VARIATION
        pwField = (cls == InputType.TYPE_CLASS_TEXT && (v == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
            (cls == InputType.TYPE_CLASS_NUMBER && v == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        numKind = if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE ||
            cls == InputType.TYPE_CLASS_DATETIME) cls else 0
        if (builtSize != Session.keySize(this) || builtTheme != KbTheme.signature(this)) setInputView(onCreateInputView())
        bar.visibility = if (pwField) View.GONE else View.VISIBLE   // no crypto buttons on password fields
        hideOut()
        noSuggest = t and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0 || cls != InputType.TYPE_CLASS_TEXT
        dismissedWord = false
        panel = 0; symbols = false; render()
        refreshStrip()
        updateTo(); updateLockIcon(); updateEmojiChip(); autoShift()
        recordClip()
        checkClipboard()   // a message copied while the keyboard was hidden
        wasOpen = Session.current() != null
        handler.removeCallbacks(tick); handler.post(tick)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        handler.removeCallbacks(clearOut); handler.removeCallbacks(repeatDel); handler.removeCallbacks(tick)
        if (::previewTv.isInitialized) previewTv.visibility = View.GONE
        hideOut()  // never leave plaintext on screen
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

    /** Line icon in pure black or white, whichever shows up on the key's face. */
    private fun setIcon(k: KeyView, res: Int, face: Int, description: String) {
        val d = getDrawable(res)!!.mutate()
        d.setTint(if (KbTheme.isLight(face)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        k.text = ""; k.icon = d; k.contentDescription = description
    }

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
        label: String, weight: Float, face: Int, fg: Int, sizeSp: Float, radiusDp: Int = 6,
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
        val k = makeKey("", 1.5f, p.keyAlt, p.text, 20f, cellH(), insetY(), 6)
        setIcon(k, R.drawable.ic_back, p.keyAlt, "Delete")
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
        p = KbTheme.palette(this)
        builtTheme = KbTheme.signature(this)
        builtSize = Session.keySize(this)

        frame = FrameLayout(this)
        frame.setBackgroundColor(p.kbBg)
        KbTheme.background(this)?.let { frame.background = it }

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
        slider = copySlider()
        col.addView(slider)

        bar = row()
        toBtn = tapKey("", 1.8f, p.keyAlt, p.text, 14f) { Contacts.cycle(this); updateTo() }
        bar.addView(toBtn)
        bar.addView(tapKey("Encrypt", 1.6f, p.accent, p.onAccent, 15f) { encryptField() })
        bar.addView(tapKey("Read", 1.2f, p.keyAlt, p.accent, 15f) { decryptButton() })
        // Output-format chip: "PGP" = text block, "😀" = emoji mode
        emojiBtn = tapKey("PGP", 1.0f, p.keyAlt, p.text, 13f) { toggleEmoji() }
        bar.addView(emojiBtn)
        val clipBtn = tapKey("", 0.8f, p.keyAlt, p.text, 16f) { panel = if (panel == 2) 0 else 2; render() }
        setIcon(clipBtn, R.drawable.ic_clip, p.keyAlt, "Clipboard")
        bar.addView(clipBtn)
        lockBtn = tapKey("", 0.8f, p.keyAlt, p.text, 17f) { toggleLock() }
        bar.addView(lockBtn)
        col.addView(bar)
        strip = row()
        strip.visibility = View.GONE
        col.addView(strip)

        keysBox = LinearLayout(this)
        keysBox.orientation = LinearLayout.VERTICAL
        col.addView(keysBox)

        previewTv = TextView(this)
        previewTv.textSize = 30f; previewTv.gravity = Gravity.CENTER
        previewTv.setTextColor(p.text)
        previewTv.setPadding(0, 0, 0, dp(8))
        previewTv.background = Ui.shape(this, p.keyAlt or (0xFF shl 24), 12)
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
        if (on) setIcon(emojiBtn, R.drawable.ic_smile, face, "Emoji mode on")
        else { emojiBtn.icon = null; emojiBtn.text = "PGP"; emojiBtn.contentDescription = "Emoji mode off" }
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
        show(if (on) "Emoji mode ON: Encrypt now writes your message as emojis (longer)."
        else "Emoji mode off: Encrypt writes a PGP text block.")
    }

    private fun updateLockIcon() {
        val open = Session.current() != null
        if (open) {
            lockBtn.icon = null; lockBtn.text = Session.countdown()
            lockBtn.contentDescription = "Lock now"
        } else setIcon(lockBtn, R.drawable.ic_lock, p.keyAlt, "Unlock")
    }

    private fun render() {
        keysBox.removeAllViews(); letterKeys.clear(); shiftBtn = null
        refreshStrip()
        if (numKind != 0) { renderNumpad(); return }
        if (panel == 1) { renderEmoji(); return }
        if (panel == 2) { renderClip(); return }
        val rows = if (!symbols) listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        else if (symPage == 0) listOf("1234567890", "@#\$%&-+()/", "*\"':;!?_")
        else listOf("1234567890", "~`|<>{}[]^", "=\\€£¥°…±")
        val digitHints = "1234567890"
        rows.forEachIndexed { i, chars ->
            val r = row()
            if (!symbols && i == 1) r.addView(spacer(0.5f))
            if (i == 2) {
                if (!symbols) {
                    val sb = fastKey("", 1.5f, p.keyAlt, p.text, 20f) { onShiftTap() }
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
        b.addView(fastKey(if (symbols) "ABC" else "?123", 1.4f, p.keyAlt, p.text, 16f, radiusDp = 100) {
            symbols = !symbols; symPage = 0; render()
        })
        b.addView(charKey(',', false))
        val smile = fastKey("", 1.1f, p.keyAlt, p.text, 20f) { panel = 1; render() }
        setIcon(smile, R.drawable.ic_smile, p.keyAlt, "Emoji")
        b.addView(smile)
        val globe = fastKey("", 1f, p.keyAlt, p.text, 20f) {
            if (!switchToNextInputMethod(false))
                getSystemService(InputMethodManager::class.java).showInputMethodPicker()
        }
        setIcon(globe, R.drawable.ic_globe, p.keyAlt, "Switch keyboard")
        b.addView(globe)
        b.addView(fastKey("space", 3.2f, p.key, p.sub, 14f) { space() })
        b.addView(charKey('.', false))
        val ret = fastKey("", 1.5f, p.accent, p.onAccent, 22f, radiusDp = 100) { enter() }
        setIcon(ret, R.drawable.ic_enter, p.accent, "Enter")
        b.addView(ret)
        keysBox.addView(b)
        shownUpper = false
        updateCase(force = true)
    }

    /** Gboard-style number pad for PIN, number, phone and date fields. */
    private fun renderNumpad() {
        // Fourth column, then the two bottom corners. A PIN field gets digits only.
        val phone = numKind == InputType.TYPE_CLASS_PHONE
        val side = if (pwField) listOf("", "") else if (phone) listOf("+", "#") else listOf("-", "/")
        val left = if (pwField) "" else if (phone) "*" else ","
        val right = if (pwField) "" else "."
        fun LinearLayout.key(s: String) {
            if (s.isEmpty()) addView(spacer(1f))
            else addView(fastKey(s, 1f, p.key, p.text, 24f) { type(it) })
        }
        fun LinearLayout.enterKey() {
            val k = fastKey("", 1f, p.accent, p.onAccent, 24f, radiusDp = 100) { enter() }
            setIcon(k, R.drawable.ic_enter, p.accent, "Enter")
            addView(k)
        }

        listOf("123", "456", "789").forEachIndexed { i, digits ->
            val r = row()
            digits.forEach { r.key(it.toString()) }
            if (i == 0) r.addView(delKey().apply { layoutParams = LinearLayout.LayoutParams(0, cellH(), 1f) })
            else r.key(side[i - 1])
            keysBox.addView(r)
        }
        val b = row()
        b.key(left); b.key("0"); b.key(right); b.enterKey()
        keysBox.addView(b)
    }

    // ---------- emoji picker & clipboard panels ----------

    private fun cps(vararg r: IntRange): List<String> =
        r.flatMap { range -> range.map { cp -> String(Character.toChars(cp)) } }

    private val emojiCats: List<Pair<String, List<String>>> by lazy {
        listOf(
            "🙂" to cps(0x1F600..0x1F64F),
            "👍" to listOf("👍", "👎", "👌", "✌️", "🤞", "🤟", "🤘", "🤙", "👋", "👏", "🙌", "🙏", "💪", "🤝", "👀",
                "🧠", "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "💔", "💕", "💯", "🔥", "✨", "⭐"),
            "🐶" to cps(0x1F400..0x1F43E),
            "🍔" to cps(0x1F345..0x1F37C),
            "💡" to listOf("🎉", "🎂", "🎁", "🎈", "🎵", "🎮", "📱", "💻", "📷", "💡", "🔑", "🔒", "🔓", "📌", "📎",
                "✏️", "📅", "🚗", "✈️", "🚀", "🌍", "🌙", "☀️", "🌈", "⚡", "❄️", "⏰", "💰", "📦", "🔔")
        )
    }

    private fun panelHeight() = 3 * cellH()

    private fun scrollArea(): ScrollView {
        val sv = ScrollView(this)
        sv.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeight())
        return sv
    }

    private fun renderEmoji() {
        val cols = 8
        val sv = scrollArea()
        val list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        emojiCats[emojiCat].second.chunked(cols).forEach { rowItems ->
            val r = row()
            for (i in 0 until cols) {
                if (i < rowItems.size) {
                    val e = rowItems[i]
                    val tv = TextView(this)
                    tv.text = e; tv.textSize = 26f; tv.gravity = Gravity.CENTER
                    tv.layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f)
                    tv.setOnClickListener { tv.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); type(e) }
                    r.addView(tv)
                } else r.addView(spacer(1f))
            }
            list.addView(r)
        }
        sv.addView(list)
        keysBox.addView(sv)

        val b = row()
        b.addView(fastKey("ABC", 1.5f, p.keyAlt, p.text, 16f) { panel = 0; render() })
        emojiCats.forEachIndexed { i, c ->
            val sel = i == emojiCat
            val face = if (sel) p.accent else p.key
            val tab = fastKey("", 1f, face, p.text, 20f) { emojiCat = i; render() }
            val art = intArrayOf(R.drawable.ic_smile, R.drawable.ic_thumb, R.drawable.ic_paw,
                R.drawable.ic_food, R.drawable.ic_bulb)[i]
            setIcon(tab, art, face, "Emoji category ${c.first}")
            b.addView(tab)
        }
        b.addView(delKey())
        keysBox.addView(b)
    }

    private fun recordClip() {
        if (pwField) return
        val c = clip.primaryClip ?: return
        if (c.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return
        clipText()?.let { ClipHistory.add(it) }
        if (panel == 2 && ::keysBox.isInitialized) render()
    }

    private fun renderClip() {
        val sv = scrollArea()
        val list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        val items = ClipHistory.items()
        if (items.isEmpty()) {
            val tv = TextView(this)
            tv.text = "Nothing copied yet. Copied text shows up here; it's kept in memory only and cleared " +
                "when the screen turns off."
            tv.setTextColor(p.sub); tv.textSize = 14f
            tv.setPadding(dp(16), dp(16), dp(16), dp(16))
            list.addView(tv)
        }
        items.forEach { text ->
            val tv = TextView(this)
            val oneLine = text.replace('\n', ' ')
            tv.text = if (oneLine.length > 90) oneLine.take(90) + "…" else oneLine
            tv.setTextColor(p.text); tv.textSize = 15f
            tv.maxLines = 2; tv.ellipsize = TextUtils.TruncateAt.END
            tv.setPadding(dp(14), dp(10), dp(14), dp(10))
            tv.background = Ui.pressable(this, p.key, p.pressed, 10)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            tv.layoutParams = lp
            tv.setOnClickListener {
                tv.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                type(text); panel = 0; render()
            }
            list.addView(tv)
        }
        sv.addView(list)
        keysBox.addView(sv)

        val b = row()
        b.addView(fastKey("ABC", 1.5f, p.keyAlt, p.text, 16f) { panel = 0; render() })
        b.addView(fastKey("Clear all", 3f, p.key, p.text, 15f) { ClipHistory.clear(); render() })
        b.addView(delKey())
        keysBox.addView(b)
    }

    // ---------- typing behaviour ----------

    private fun type(s: String) {
        if (s.length == 1 && !s[0].isLetter() && s != "'") learnCurrentWord()
        currentInputConnection?.commitText(s, 1); autoShift()
    }

    // ---------- word suggestions ----------

    private fun suggestionsAllowed() = !pwField && !noSuggest && numKind == 0 && Words.enabled(this)

    private fun currentWord(): String {
        val before = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString() ?: ""
        return before.takeLastWhile { it.isLetter() || it == '\'' }.trimStart('\'')
    }

    private fun learnCurrentWord() {
        val private = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        if (suggestionsAllowed() && !private) Words.learn(this, currentWord())
    }

    override fun onUpdateSelection(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int) {
        super.onUpdateSelection(a, b, c, d, e, f)
        refreshStrip()
    }

    /** Like Gboard: suggestions take the toolbar's place while a word is being typed. */
    private fun refreshStrip() {
        if (!::strip.isInitialized) return
        val word = if (suggestionsAllowed() && panel == 0) currentWord() else ""
        if (word.isEmpty()) dismissedWord = false
        val typing = word.isNotEmpty() && !dismissedWord
        strip.visibility = if (typing) View.VISIBLE else View.GONE
        bar.visibility = if (typing || pwField) View.GONE else View.VISIBLE
        if (!typing) return
        strip.removeAllViews()
        fun cell(label: String, weight: Float, onClick: () -> Unit) = TextView(this).apply {
            text = label; textSize = 16f; gravity = Gravity.CENTER; setTextColor(p.text)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, toolCell(), weight)
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onClick() }
        }
        strip.addView(cell("‹", 0.4f) { dismissedWord = true; refreshStrip() })
        val found = Words.suggest(this, word)
        // Best guess in the middle, what you typed on the left.
        listOf(word, found.getOrElse(0) { "" }, found.getOrElse(1) { "" }).forEachIndexed { i, s ->
            if (i > 0) strip.addView(View(this).apply {
                setBackgroundColor(p.sub); alpha = 0.4f
                layoutParams = LinearLayout.LayoutParams(dp(1), dp(20)).apply { gravity = Gravity.CENTER_VERTICAL }
            })
            val v = cell(s, 1f) { if (s.isNotEmpty()) pick(s) }
            v.setOnLongClickListener {
                if (s.isNotEmpty()) { Words.forget(this, s); show("Removed \"$s\" from learned words.") }
                true
            }
            strip.addView(v)
        }
    }

    private fun pick(s: String) {
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(currentWord().length, 0)
        ic.commitText(s, 1)
        learnCurrentWord()
        ic.commitText(" ", 1)
        ic.endBatchEdit()
        autoShift()
    }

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
            val face = if (shift > 0) p.accent else p.keyAlt
            val art = when (shift) { 2 -> R.drawable.ic_caps; 1 -> R.drawable.ic_shift_on; else -> R.drawable.ic_shift }
            setIcon(sb, art, face, "Shift")
            val ix = (resources.displayMetrics.density * 2.5f).toInt()
            sb.background = InsetDrawable(
                Ui.pressable(this, face, if (shift > 0) Ui.dim(p.accent) else p.pressed, 6),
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
        learnCurrentWord()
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
        learnCurrentWord()
        if (ei == null || (ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0 ||
            action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED
        ) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER) else sendDefaultEditorAction(true)
        autoShift()
    }

    private fun hideOut() {
        copyable = null
        if (::out.isInitialized) { out.text = ""; out.visibility = View.GONE }
        if (::slider.isInitialized) slider.visibility = View.GONE
    }

    /** "Slide to copy" bar under a decrypted message: drag the knob to the right end. */
    private fun copySlider(): View {
        val track = FrameLayout(this)
        track.background = Ui.shape(this, p.surface, 24)
        track.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
            .apply { setMargins(dp(3), 0, dp(3), dp(4)) }
        track.addView(TextView(this).apply {
            text = "Slide to copy  ›››"; textSize = 14f; setTextColor(p.sub); gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val knob = TextView(this)
        knob.text = "→"; knob.textSize = 20f; knob.gravity = Gravity.CENTER
        knob.setTextColor(p.onAccent); knob.background = Ui.shape(this, p.accent, 24)
        track.addView(knob, FrameLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.MATCH_PARENT))

        var downX = 0f
        var dragging = false
        track.setOnTouchListener { _, e ->
            val end = (track.width - knob.width).toFloat()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; dragging = e.x <= knob.width + dp(24) }
                MotionEvent.ACTION_MOVE -> if (dragging) knob.translationX = (e.x - downX).coerceIn(0f, end)
                MotionEvent.ACTION_UP -> {
                    if (dragging && knob.translationX >= end * 0.85f) copyDecrypted()
                    knob.translationX = 0f
                }
                MotionEvent.ACTION_CANCEL -> knob.translationX = 0f
            }
            true
        }
        track.visibility = View.GONE
        return track
    }

    private fun copyDecrypted() {
        val text = copyable ?: return
        val data = ClipData.newPlainText("Decrypted message", text)
        // Sensitive: newer Android versions hide it from the on-screen clipboard preview.
        data.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clip.setPrimaryClip(data)
        ClipHistory.add(text)   // added by hand, because recordClip() skips sensitive clips
        slider.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (panel == 2) render()
        show("✓ Copied to Android and the keyboard clipboard")
    }

    private fun show(s: String, copy: String? = null) {
        copyable = copy
        out.text = s; out.visibility = View.VISIBLE
        slider.visibility = if (copy != null) View.VISIBLE else View.GONE
        handler.removeCallbacks(clearOut)
        handler.postDelayed(clearOut, 15_000)   // decrypted text disappears after 15 s
    }

    // ---------- lock ----------

    private fun launchUnlock() {
        startActivity(Intent(this, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun toggleLock() {
        if (Session.current() != null) { Session.lock(); updateLockIcon(); show("Locked.") }
        else launchUnlock()
    }

    /** Returns the unlocked identity, or starts the unlock prompt and returns null. */
    private fun unlockedOrPrompt(): Pgp.Identity? {
        Session.current()?.let { return it }
        if (!Pgp.hasKey(this)) { show("Open the CryptoKB app and create your key first."); return null }
        show("Locked. Unlock, then press the button again.")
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
        show("Encrypted for ${to.name}${if (emoji) " as emojis" else ""}. Press send.")
    }

    private fun clipText(): String? =
        clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()

    private fun decryptButton() {
        val ic = currentInputConnection
        val selected = ic?.getSelectedText(0)?.toString()
        val field = ((ic?.getTextBeforeCursor(20000, 0) ?: "").toString() +
            (ic?.getTextAfterCursor(20000, 0) ?: "").toString())
        val clipboard = clipText()
        val src = listOf(selected, clipboard, field).firstOrNull { it != null && Pgp.extractMessage(it, lenient = true) != null }
        if (src == null) {
            val c = clip.primaryClip
            val seen = when {
                c == null -> "\nAndroid gave the keyboard no clipboard at all."
                else -> "\n(Keyboard sees: ${c.itemCount} item(s), ${clipText()?.length ?: 0} characters, " +
                    "${c.description?.takeIf { it.mimeTypeCount > 0 }?.getMimeType(0) ?: "unknown type"})"
            }
            show(Pgp.whyNoMessage(clipboard?.takeIf { it.isNotBlank() } ?: selected?.takeIf { it.isNotBlank() } ?: field) + seen)
            return
        }
        handledClip = src.hashCode()
        decryptFrom(src, quiet = false)
    }

    private fun decryptFrom(src: String?, quiet: Boolean) {
        val data = src?.let { Pgp.extractMessage(it, lenient = !quiet) }
        if (data == null) {
            if (!quiet) show("No encrypted message found. Copy or select one first.")
            return
        }
        val me = Session.current()
        if (me == null) {
            if (quiet) show("Encrypted message copied. Unlock and press Read.")
            else unlockedOrPrompt()
            return
        }
        val r = Pgp.decrypt(me, data, Contacts.all(this))
        show(
            if (r != null) {
                val who = if (r.signer != null) "Signed by ${r.signer}" else "Not signed by a known contact"
                "${r.text}\n$who"
            } else "Couldn't decrypt: not encrypted to your key, or the message was altered.",
            r?.text
        )
    }
}
