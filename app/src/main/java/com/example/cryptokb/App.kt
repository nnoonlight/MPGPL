package com.example.cryptokb

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Android ships a stripped-down "BC"; swap in the full Bouncy Castle that PGPainless needs.
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.addProvider(BouncyCastleProvider())

        // Lock (wipe the in-memory key) whenever the screen turns off.
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { Session.lock(); ClipHistory.clear() }
        }
        val f = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(r, f)
    }
}
