package io.github.nnoonlight.mpgpl

import android.app.Activity
import android.os.Bundle

/** Invisible activity the keyboard launches: shows the system unlock prompt, then closes. */
class UnlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Pgp.hasKey(this)) { finish(); return }
        Auth.prompt(this, "Unlock CryptoKB") { ok ->
            if (ok) Session.unlock(applicationContext)
            finish()
        }
    }
}
