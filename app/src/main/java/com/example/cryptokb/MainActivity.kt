package io.github.nnoonlight.mpgpl

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var p: Ui.Palette
    private lateinit var content: LinearLayout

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
    }

    override fun onResume() { super.onResume(); render() }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun clipboardText(): String? =
        getSystemService(ClipboardManager::class.java).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()

    private fun render() {
        content.removeAllViews()
        content.addView(Ui.title(this, p, "CryptoKB", "OpenPGP keyboard"))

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
            })
            return
        }

        content.addView(lockCard())
        content.addView(keyboardCard())
        content.addView(myKeyCard())
        content.addView(contactsCard())
        content.addView(settingsCard())
    }

    private fun lockCard(): LinearLayout {
        val unlocked = Session.current() != null
        return Ui.card(this, p).apply {
            addView(Ui.heading(this@MainActivity, p, if (unlocked) "🔓 Unlocked" else "🔒 Locked"))
            addView(Ui.body(this@MainActivity, p,
                if (unlocked) "Locks after ${Session.lockMinutes(this@MainActivity)} min, or when the screen turns off."
                else "Encrypting and decrypting need your fingerprint, PIN, pattern or password."))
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
                (if (enabled) "✓ Enabled" else "✗ Not enabled") + "     " +
                    (if (active) "✓ Selected" else "✗ Not selected")))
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
                "No contacts yet. Add a friend's public key to start."))
            list.forEach { c ->
                addView(Ui.body(this@MainActivity, p, c.name).apply {
                    setTextColor(p.text); textSize = 16f
                })
                addView(Ui.body(this@MainActivity, p, Pgp.fingerprint(c.cert), mono = true))
                addView(Ui.tonal(this@MainActivity, p, "Remove ${c.name}") {
                    Contacts.remove(this@MainActivity, c.name); render()
                })
            }
            addView(Ui.primary(this@MainActivity, p, "Add contact") { addContactDialog() })
            if (list.isNotEmpty()) addView(Ui.body(this@MainActivity, p,
                "Confirm each fingerprint with your contact in person or on a voice call."))
        }
    }

    private fun settingsCard(): LinearLayout {
        val cur = Session.lockMinutes(this)
        val label = if (cur == 60) "1 hour" else "$cur min"
        return Ui.card(this, p).apply {
            addView(Ui.heading(this@MainActivity, p, "Settings"))
            addView(Ui.tonal(this@MainActivity, p, "Auto-lock after $label") {
                val o = Session.options
                Session.setLockMinutes(this@MainActivity, o[(o.indexOf(cur) + 1) % o.size])
                render()
            })
            addView(Ui.tonal(this@MainActivity, p,
                "Keyboard size: ${Session.keySizeLabels[Session.keySize(this@MainActivity)]}") {
                Session.setKeySize(this@MainActivity,
                    (Session.keySize(this@MainActivity) + 1) % Session.keySizeLabels.size)
                render()
            })
        }
    }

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
                val cert = Pgp.parsePublic(keyIn.text.toString())
                when {
                    name.isEmpty() -> toast("Enter a name")
                    cert == null -> toast("That isn't a PGP public key block")
                    Pgp.fingerprint(cert) == Pgp.fingerprint(Pgp.cert(this)!!) -> toast("That's your own key")
                    else -> { Contacts.add(this, name, Pgp.armor(cert)); dlg.dismiss(); render() }
                }
            }
        }
        dlg.show()
    }
}
