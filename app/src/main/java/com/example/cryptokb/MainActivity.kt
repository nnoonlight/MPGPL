package com.example.cryptokb

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKeyRing
import java.io.ByteArrayOutputStream

class MainActivity : Activity() {
    private lateinit var p: Ui.Palette
    private lateinit var content: LinearLayout

    private companion object {
        const val REQ_IMPORT = 1
        const val REQ_EXPORT = 2
        const val REQ_IMPORT_SECRET = 3
        const val REQ_EXPORT_SECRET = 4
        const val REQ_BG = 5
    }

    private var pendingExport: String? = null

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No screenshots / recent-apps thumbnails of this screen.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        p = Ui.palette(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(28), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(p.bg); addView(content) })
        content.post { handleIncoming(intent) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        content.post { handleIncoming(intent) }
    }

    private var timerView: android.widget.TextView? = null
    private var wasOpen = false
    private var askUnlock = true     // prompt once each time the app is opened
    private var prompting = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            val open = Session.current() != null
            if (wasOpen && !open) render()
            else if (open) timerView?.text = "Locks in ${Session.countdown()}"
            wasOpen = open
            handler.postDelayed(this, 500)
        }
    }

    /** Once a key exists, nothing is shown until you unlock. */
    private fun gated() = Pgp.deviceSecure(this) && Pgp.hasKey(this) && Session.current() == null

    override fun onResume() {
        super.onResume()
        render()
        wasOpen = Session.current() != null
        handler.post(ticker)
        if (gated() && askUnlock) { askUnlock = false; unlockApp() }
        else content.post { handleIncoming(intent) }
    }

    override fun onPause() { handler.removeCallbacks(ticker); super.onPause() }

    override fun onStop() {
        super.onStop()
        if (!prompting) askUnlock = true   // the PIN screen itself can stop this activity
    }

    private fun unlockApp() {
        if (prompting) return
        prompting = true
        Auth.prompt(this, "Unlock CryptoKB") { ok ->
            prompting = false
            if (ok && !Session.unlock(applicationContext)) toast("Couldn't unlock your key")
            render()
            wasOpen = Session.current() != null
            handleIncoming(intent)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun clipboardText(): String? =
        getSystemService(ClipboardManager::class.java).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()

    // ---------- screen ----------

    private fun render() {
        content.removeAllViews()
        content.addView(Ui.title(this, p, "CryptoKB", "OpenPGP keyboard"))
        timerView = null

        if (gated()) {
            content.addView(Ui.card(this, p).apply {
                addView(Ui.heading(this@MainActivity, p, "Locked"))
                addView(Ui.body(this@MainActivity, p, "Use your fingerprint or screen lock to open CryptoKB."))
                addView(Ui.primary(this@MainActivity, p, "Unlock") { unlockApp() })
                // Emergency erase stays reachable without unlocking.
                addView(Ui.danger(this@MainActivity, p, "Cryptographic erase…") { confirmErase() })
            })
            return
        }

        if (!Pgp.deviceSecure(this)) {
            content.addView(Ui.card(this, p).apply {
                addView(Ui.heading(this@MainActivity, p, "Set a screen lock first"))
                addView(Ui.body(this@MainActivity, p,
                    "CryptoKB protects your key with your phone's PIN, pattern, password or fingerprint. " +
                        "Android needs one to be set up."))
                addView(Ui.primary(this@MainActivity, p, "Open security settings") {
                    startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                })
            })
            return
        }

        if (!Pgp.hasKey(this)) {
            content.addView(Ui.card(this, p).apply {
                addView(Ui.heading(this@MainActivity, p, "Create your key"))
                addView(Ui.body(this@MainActivity, p,
                    "Generates your OpenPGP identity (Ed25519 + X25519). The secret key stays on this phone, " +
                        "locked behind your screen lock."))
                addView(Ui.primary(this@MainActivity, p, "Create key") {
                    Auth.prompt(this@MainActivity, "Unlock to create your key") { ok ->
                        if (ok) {
                            try { Session.set(applicationContext, Pgp.createKey(applicationContext)) }
                            catch (e: Exception) { toast("Couldn't create key: ${e.message}") }
                        }
                        render()
                    }
                })
                addView(Ui.tonal(this@MainActivity, p, "Import an existing private key") { importSecretDialog() })
            })
            return
        }

        content.addView(lockCard())
        content.addView(keyboardCard())
        content.addView(myKeyCard())
        content.addView(contactsCard())
        content.addView(keysCard())
        content.addView(settingsCard())
    }

    private fun lockCard(): LinearLayout {
        val unlocked = Session.current() != null
        return Ui.card(this, p).apply {
            addView(Ui.heading(this@MainActivity, p, if (unlocked) "Unlocked" else "Locked"))
            addView(Ui.body(this@MainActivity, p,
                if (unlocked) "Also locks when the screen turns off."
                else "Encrypting and decrypting need your fingerprint, PIN, pattern or password."))
            if (unlocked) addView(Ui.body(this@MainActivity, p, "Locks in ${Session.countdown()}").apply {
                textSize = 24f; setTextColor(p.text); timerView = this
            })
            if (unlocked) addView(Ui.tonal(this@MainActivity, p, "Lock now") { Session.lock(); render() })
            else addView(Ui.primary(this@MainActivity, p, "Unlock") {
                Auth.prompt(this@MainActivity, "Unlock CryptoKB") { ok ->
                    if (ok) Session.unlock(applicationContext)
                    render()
                }
            })
        }
    }

    private fun keyboardCard(): LinearLayout {
        val imm = getSystemService(InputMethodManager::class.java)
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val active = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith(packageName) == true
        return Ui.card(this, p).apply {
            addView(Ui.heading(this@MainActivity, p, "Keyboard"))
            addView(Ui.body(this@MainActivity, p,
                (if (enabled) "Enabled" else "Not enabled") + "     " +
                    (if (active) "Selected" else "Not selected")))
            if (!enabled) addView(Ui.primary(this@MainActivity, p, "Enable CryptoKB") {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            })
            if (!active) addView(Ui.tonal(this@MainActivity, p, "Switch keyboard") { imm.showInputMethodPicker() })
        }
    }

    private fun myKeyCard(): LinearLayout {
        val cert = Pgp.cert(this)!!
        val armored = Pgp.armor(cert)
        return Ui.card(this, p).apply {
            addView(Ui.heading(this@MainActivity, p, "Your public key"))
            addView(Ui.body(this@MainActivity, p, "Fingerprint — your contacts should see this same value:"))
            addView(Ui.body(this@MainActivity, p, Pgp.fingerprint(cert), mono = true, selectable = true))
            addView(Ui.primary(this@MainActivity, p, "Share my public key") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_TEXT, armored)
                }, "Send your public key"))
            })
            addView(Ui.tonal(this@MainActivity, p, "Copy") {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("PGP public key", armored))
                toast("Copied")
            })
        }
    }

    private fun contactsCard(): LinearLayout {
        val list = Contacts.all(this)
        return Ui.card(this, p).apply {
            addView(Ui.heading(this@MainActivity, p, "Contacts"))
            if (list.isEmpty()) addView(Ui.body(this@MainActivity, p,
                "No contacts yet. Add or import a friend's public key to start."))
            list.forEach { c ->
                addView(Ui.body(this@MainActivity, p, c.name).apply { setTextColor(p.text); textSize = 16f })
                addView(Ui.body(this@MainActivity, p, Pgp.fingerprint(c.cert), mono = true))
                addView(Ui.tonal(this@MainActivity, p, "Remove ${c.name}") {
                    Contacts.remove(this@MainActivity, c.name); render()
                })
            }
            addView(Ui.primary(this@MainActivity, p, "Add contact (paste key)") { addContactDialog() })
            addView(Ui.tonal(this@MainActivity, p, "Import from clipboard") { importFromClipboard() })
            addView(Ui.tonal(this@MainActivity, p, "Import from file") { pickFile() })
            if (list.isNotEmpty()) addView(Ui.body(this@MainActivity, p,
                "Confirm each fingerprint with your contact in person or on a voice call."))
        }
    }

    private fun keysCard(): LinearLayout = Ui.card(this, p).apply {
        addView(Ui.heading(this@MainActivity, p, "Key management"))
        addView(Ui.body(this@MainActivity, p,
            "You can also share a key file or text straight to CryptoKB from any app to import it."))
        addView(Ui.tonal(this@MainActivity, p, "Save my public key to file") { exportFile() })
        addView(Ui.tonal(this@MainActivity, p, "Import private key…") { importSecretDialog() })
        addView(Ui.tonal(this@MainActivity, p, "Export private key…") { exportSecretDialog() })
        if (Contacts.all(this@MainActivity).isNotEmpty())
            addView(Ui.danger(this@MainActivity, p, "Clear all contacts…") { confirmClearContacts() })
        addView(Ui.danger(this@MainActivity, p, "Reset my key…") { confirmResetKey() })
        addView(Ui.danger(this@MainActivity, p, "Cryptographic erase…") { confirmErase() })
    }

    private fun settingsCard(): LinearLayout {
        val cur = Session.lockMinutes(this)
        val label = if (cur == 60) "1 hour" else "$cur min"
        val emoji = Session.emojiMode(this)
        return Ui.card(this, p).apply {
            addView(Ui.heading(this@MainActivity, p, "Settings"))
            addView(Ui.tonal(this@MainActivity, p, "Emoji mode: ${if (emoji) "ON" else "off"}") {
                Session.setEmojiMode(this@MainActivity, !emoji); render()
            })
            addView(Ui.body(this@MainActivity, p,
                "Emoji mode writes your encrypted message as a string of emojis instead of a PGP text block " +
                    "(same encryption, just longer). Reading works with both formats automatically. " +
                    "You can also toggle it with the PGP key on the keyboard."))
            addView(Ui.tonal(this@MainActivity, p, "Auto-lock after $label") {
                val o = Session.options
                Session.setLockMinutes(this@MainActivity, o[(o.indexOf(cur) + 1) % o.size])
                render()
            })
            addView(Ui.tonal(this@MainActivity, p,
                "Keyboard theme: ${KbTheme.names[KbTheme.selected(this@MainActivity)]}") { themeDialog() })
            val suggest = Words.enabled(this@MainActivity)
            addView(Ui.tonal(this@MainActivity, p, "Word suggestions: ${if (suggest) "ON" else "off"}") {
                Words.setEnabled(this@MainActivity, !suggest); render()
            })
            addView(Ui.tonal(this@MainActivity, p, "Clear learned words") {
                Words.clear(this@MainActivity); toast("Learned words cleared")
            })
            addView(Ui.tonal(this@MainActivity, p, "Key colour") { keyColorDialog() })
            addView(Ui.tonal(this@MainActivity, p, "Choose background image") {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
                }, REQ_BG)
            })
            if (KbTheme.image(this@MainActivity).exists())
                addView(Ui.tonal(this@MainActivity, p, "Remove background image") {
                    KbTheme.image(this@MainActivity).delete(); render()
                })
            addView(Ui.tonal(this@MainActivity, p, "Reset keyboard look to default") {
                KbTheme.reset(this@MainActivity); render(); toast("Default look restored")
            })
            addView(Ui.tonal(this@MainActivity, p,
                "Keyboard size: ${Session.keySizeLabels[Session.keySize(this@MainActivity)]}") {
                Session.setKeySize(this@MainActivity,
                    (Session.keySize(this@MainActivity) + 1) % Session.keySizeLabels.size)
                render()
            })
        }
    }

    // ---------- keyboard theme ----------

    private fun themeDialog() {
        AlertDialog.Builder(this)
            .setTitle("Keyboard theme")
            .setSingleChoiceItems(KbTheme.names, KbTheme.selected(this)) { d, i ->
                d.dismiss()
                if (i == KbTheme.CUSTOM) customThemeDialog() else { KbTheme.select(this, i); render() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun cropDialog(photo: android.graphics.Bitmap) {
        val m = resources.displayMetrics
        // Roughly the keyboard's shape: toolbar, padding and four rows of keys.
        val keyboardH = dp((56 + 4 * (46 * Session.keyScales[Session.keySize(this)] + 12)).toInt())
        val crop = CropView(this, photo, minOf(m.widthPixels, m.heightPixels).toFloat() / keyboardH)
        AlertDialog.Builder(this)
            .setTitle("Drag and pinch to fit")
            .setView(crop)
            .setPositiveButton("Use") { _, _ -> KbTheme.saveImage(this, crop.result()); render() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun keyColorDialog() {
        val names = arrayOf("White", "Black", "Grey", "Blue", "Red", "Green", "Purple", "Orange", "Other (#RRGGBB)…")
        val hex = arrayOf("#FFFFFF", "#111111", "#4A4E55", "#1E4FA8", "#A8232F", "#1F6F43", "#5B2A9D", "#B85C00")
        AlertDialog.Builder(this)
            .setTitle("Key colour")
            .setItems(names) { _, i ->
                if (i < hex.size) { KbTheme.setKeyColor(this, hex[i]); render() }
                else {
                    val et = EditText(this).apply { hint = "#1E293B"; setSingleLine() }
                    AlertDialog.Builder(this).setTitle("Key colour").setView(et)
                        .setPositiveButton("Save") { _, _ ->
                            val v = et.text.toString().trim()
                            if (v.matches(Regex("#[0-9a-fA-F]{6}"))) { KbTheme.setKeyColor(this, v); render() }
                            else toast("Use colours like #1E293B")
                        }
                        .setNegativeButton("Cancel", null).show()
                }
            }
            .show()
    }

    private fun customThemeDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val current = KbTheme.custom(this)
        val fields = listOf("Background", "Keys", "Accent").mapIndexed { i, label ->
            box.addView(Ui.body(this, p, "$label (#RRGGBB)"))
            EditText(this).apply {
                setSingleLine(); setText(current[i])
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                box.addView(this)
            }
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Custom theme")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val v = fields.map { it.text.toString().trim() }
                if (v.all { it.matches(Regex("#[0-9a-fA-F]{6}")) }) {
                    KbTheme.saveCustom(this, v[0], v[1], v[2]); dlg.dismiss(); render()
                } else toast("Use colours like #1E293B")
            }
        }
        dlg.show()
    }

    // ---------- adding / importing keys ----------

    private fun addContactDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val nameIn = EditText(this).apply {
            hint = "Name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine()
        }
        val keyIn = EditText(this).apply {
            hint = "Paste their PGP public key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4; gravity = Gravity.TOP
        }
        clipboardText()?.takeIf { it.contains("BEGIN PGP PUBLIC KEY BLOCK") }?.let { keyIn.setText(it) }
        box.addView(nameIn); box.addView(keyIn)

        val dlg = AlertDialog.Builder(this)
            .setTitle("Add contact")
            .setView(box)
            .setPositiveButton("Add", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameIn.text.toString().trim()
                val text = keyIn.text.toString()
                val cert = Pgp.parsePublic(text)
                when {
                    name.isEmpty() -> toast("Enter a name")
                    Pgp.containsSecretKey(text) -> toast("That's a private key. Use Key management → Import private key")
                    cert == null -> toast("That isn't a PGP public key block")
                    Pgp.fingerprint(cert) == Pgp.fingerprint(Pgp.cert(this)!!) -> toast("That's your own key")
                    Contacts.findByFingerprint(this, Pgp.fingerprint(cert)) != null -> toast("Already added")
                    else -> {
                        Contacts.add(this, Contacts.uniqueName(this, name), Pgp.armor(cert))
                        dlg.dismiss(); render()
                    }
                }
            }
        }
        dlg.show()
    }

    private fun importFromClipboard() {
        val t = clipboardText()
        if (t.isNullOrBlank()) toast("Clipboard is empty") else importFromBytes(t.toByteArray(Charsets.UTF_8))
    }

    private fun pickFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
        }, REQ_IMPORT)
    }

    private fun exportFile() {
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/pgp-keys"
            putExtra(Intent.EXTRA_TITLE, "cryptokb-public-key.asc")
        }, REQ_EXPORT)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) pendingExport = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_BG -> try { cropDialog(KbTheme.loadImage(this, uri)) }
                catch (e: Exception) { toast("Couldn't use that image") }
            REQ_IMPORT_SECRET -> readLimited(uri)?.let { importSecretFromBytes(it) } ?: toast("Couldn't read that file")
            REQ_EXPORT_SECRET -> {
                val text = pendingExport; pendingExport = null
                try {
                    contentResolver.openOutputStream(uri)?.use { it.write((text ?: "").toByteArray()) }
                    toast("Saved. Delete the file once it's imported.")
                } catch (e: Exception) { toast("Couldn't save: ${e.message}") }
            }
            REQ_IMPORT -> readLimited(uri)?.let { importFromBytes(it) } ?: toast("Couldn't read that file")
            REQ_EXPORT -> try {
                contentResolver.openOutputStream(uri)?.use { it.write(Pgp.armor(Pgp.cert(this)!!).toByteArray()) }
                toast("Saved")
            } catch (e: Exception) { toast("Couldn't save: ${e.message}") }
        }
    }

    private fun readLimited(uri: Uri): ByteArray? {
        try {
            contentResolver.openInputStream(uri)?.use { s ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > 1_000_000) return null
                    out.write(buf, 0, n)
                }
                return out.toByteArray()
            }
        } catch (e: Exception) { }
        return null
    }

    /** Keys shared to CryptoKB from other apps (text, .asc files). */
    private fun handleIncoming(i: Intent?) {
        if (i == null || gated()) return   // kept until unlocked
        @Suppress("DEPRECATION")
        val bytes: ByteArray? = when (i.action) {
            Intent.ACTION_SEND ->
                i.getStringExtra(Intent.EXTRA_TEXT)?.toByteArray(Charsets.UTF_8)
                    ?: (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { readLimited(it) }
            Intent.ACTION_VIEW -> i.data?.let { readLimited(it) }
            else -> null
        }
        if (bytes != null) { setIntent(Intent()); importFromBytes(bytes) }
    }

    private fun importFromBytes(bytes: ByteArray) {
        val text = String(bytes, Charsets.UTF_8)
        if (Pgp.containsSecretKey(text)) { importSecretFromBytes(bytes); return }
        val rings = Pgp.readKeyFile(bytes)
        if (rings.isEmpty()) toast("No PGP public key found") else importDialog(rings)
    }

    private fun importDialog(rings: List<PGPPublicKeyRing>) {
        val myFp = Pgp.cert(this)?.let { Pgp.fingerprint(it) }
        val fresh = rings.filter { r ->
            val fp = Pgp.fingerprint(r)
            fp != myFp && Contacts.findByFingerprint(this, fp) == null
        }
        if (fresh.isEmpty()) { toast("Nothing new: those keys are already added, or are yours"); return }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val names = fresh.map { r ->
            val et = EditText(this)
            et.hint = "Name"; et.setSingleLine()
            et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            et.setText(Pgp.suggestedName(r))
            box.addView(et)
            box.addView(Ui.body(this, p, Pgp.fingerprint(r), mono = true))
            et
        }
        val sv = ScrollView(this)
        sv.addView(box)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Import ${fresh.size} key${if (fresh.size > 1) "s" else ""}")
            .setView(sv)
            .setPositiveButton("Add", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (names.any { it.text.isBlank() }) { toast("Give every key a name"); return@setOnClickListener }
                fresh.forEachIndexed { i, r ->
                    Contacts.add(this, Contacts.uniqueName(this, names[i].text.toString().trim()), Pgp.armor(r))
                }
                dlg.dismiss(); render(); toast("Added ${fresh.size}")
            }
        }
        dlg.show()
    }

    // ---------- private key: import / export (so several people or phones can share one key) ----------

    private fun importSecretDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        box.addView(Ui.body(this, p,
            "Paste an armored private key (for example from `gpg --export-secret-keys --armor` or another " +
                "CryptoKB phone), or choose a file. If it has a passphrase, enter it below."))
        val keyIn = EditText(this)
        keyIn.hint = "-----BEGIN PGP PRIVATE KEY BLOCK-----"
        keyIn.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        keyIn.minLines = 4; keyIn.gravity = Gravity.TOP
        val passIn = EditText(this)
        passIn.hint = "Passphrase (if the key has one)"
        passIn.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        box.addView(keyIn); box.addView(passIn)
        val sv = ScrollView(this)
        sv.addView(box)
        AlertDialog.Builder(this)
            .setTitle("Import private key")
            .setView(sv)
            .setPositiveButton("Import") { _, _ ->
                val pw = passIn.text.toString().ifBlank { null }
                importSecretFromBytes(keyIn.text.toString().toByteArray(Charsets.UTF_8), pw)
            }
            .setNeutralButton("From file…") { _, _ ->
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                }, REQ_IMPORT_SECRET)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askPassphrase(onEntered: (String) -> Unit) {
        val et = EditText(this)
        et.hint = "Passphrase"
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        AlertDialog.Builder(this)
            .setTitle("This key is passphrase-protected")
            .setView(et)
            .setPositiveButton("Continue") { _, _ -> onEntered(et.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun importSecretFromBytes(bytes: ByteArray, passphrase: String? = null) {
        val ring = Pgp.parseSecretKeys(bytes).firstOrNull()
        if (ring == null) { toast("No private key found"); return }
        if (!Pgp.hasPrivateMaterial(ring)) { toast("That key has no usable private part (smart-card or stripped key)"); return }
        var usable: PGPSecretKeyRing = ring
        if (Pgp.needsPassphrase(ring)) {
            if (passphrase == null) { askPassphrase { pw -> importSecretFromBytes(bytes, pw) }; return }
            usable = try { Pgp.removePassphrase(ring, passphrase) } catch (e: Exception) { toast("Wrong passphrase"); return }
        }
        confirmInstall(usable)
    }

    private fun confirmInstall(ring: PGPSecretKeyRing) {
        val newFp = Pgp.fingerprint(Pgp.certOf(ring))
        val cur = Pgp.cert(this)
        if (cur != null && Pgp.fingerprint(cur) == newFp) { toast("That's already your key"); return }
        AlertDialog.Builder(this)
            .setTitle("Use this private key?")
            .setMessage("Fingerprint:\n$newFp\n\n" +
                (if (cur != null) "This REPLACES your current key. You won't be able to read messages sent to the old one " +
                    "unless you saved it.\n\n" else "") +
                "Everyone who holds this private key can read the same messages and sign as this identity.")
            .setPositiveButton("Import") { _, _ ->
                Auth.prompt(this, "Unlock to import key") { ok ->
                    if (ok) {
                        try { Session.set(applicationContext, Pgp.installSecret(applicationContext, ring)) }
                        catch (e: Exception) { toast("Couldn't import: ${e.message}") }
                    }
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun exportSecretDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        box.addView(Ui.body(this, p,
            "Anyone who gets this file and its passphrase can read every message sent to you and sign as you. " +
                "Only share it with people you'd trust with your whole identity, send the passphrase separately " +
                "(ideally in person), and delete the file afterwards."))
        val pass1 = EditText(this)
        pass1.hint = "Passphrase (8+ characters)"
        pass1.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val pass2 = EditText(this)
        pass2.hint = "Repeat passphrase"
        pass2.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        box.addView(pass1); box.addView(pass2)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Export private key")
            .setView(box)
            .setPositiveButton("Export", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pw = pass1.text.toString()
                when {
                    pw.length < 8 -> toast("Use at least 8 characters")
                    pw != pass2.text.toString() -> toast("Passphrases don't match")
                    else -> {
                        dlg.dismiss()
                        Auth.prompt(this, "Unlock to export your private key") { ok ->
                            if (!ok) return@prompt
                            Session.unlock(applicationContext)
                            val me = Session.current()
                            if (me == null) { toast("Couldn't unlock"); return@prompt }
                            try {
                                pendingExport = Pgp.exportSecretProtected(me.secret, pw)
                                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                    addCategory(Intent.CATEGORY_OPENABLE); type = "application/pgp-keys"
                                    putExtra(Intent.EXTRA_TITLE, "cryptokb-PRIVATE-key.asc")
                                }, REQ_EXPORT_SECRET)
                            } catch (e: Exception) { toast("Couldn't export: ${e.message}") }
                        }
                    }
                }
            }
        }
        dlg.show()
    }

    // ---------- cryptographic erasure ----------

    private fun confirmErase() {
        val all = CheckBox(this)
        all.text = "Also delete contacts and settings"
        all.isChecked = true
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(24), dp(4), dp(24), 0)
        box.addView(all)
        AlertDialog.Builder(this)
            .setTitle("Are you sure?")
            .setMessage("This permanently destroys your private and public key. It can't be undone.")
            .setView(box)
            .setPositiveButton("Yes, erase") { _, _ ->
                val ok = Pgp.erase(this, all.isChecked)
                toast(if (ok) "Erased. Your keys are destroyed."
                else "Data wiped, but the Keystore key couldn't be confirmed deleted. Run Erase again.")
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- clearing ----------

    private fun confirmClearContacts() {
        val n = Contacts.all(this).size
        AlertDialog.Builder(this)
            .setTitle("Clear all contacts?")
            .setMessage("Removes all $n contact key${if (n != 1) "s" else ""} from this phone. " +
                "You can import them again later. Your own key is not touched.")
            .setPositiveButton("Clear") { _, _ -> Contacts.clearAll(this); render(); toast("Contacts cleared") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmResetKey() {
        AlertDialog.Builder(this)
            .setTitle("Reset your key?")
            .setMessage("This permanently deletes your secret key and makes a new one. " +
                "You won't be able to read old messages, and everyone must get your new public key.")
            .setPositiveButton("Reset") { _, _ -> Session.lock(); Pgp.reset(this); render(); toast("Key deleted") }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
