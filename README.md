# CryptoKB (OpenPGP, locked)

PGP-encrypted messaging over ANY chat app, from a keyboard.

## Build
1. Open in Android Studio (Koala+); Gradle sync downloads Gradle 8.7 + PGPainless.
2. Run on Android 11+ (minSdk 30). The phone MUST have a screen lock (PIN/pattern/password).

## Use
1. Open CryptoKB, tap "Create key" (you'll be asked to unlock), enable + select the keyboard.
2. Share your public key; add your friend's under Contacts; compare fingerprints in person / by voice.
3. In any chat: switch to CryptoKB, type, press Encrypt -> PGP MESSAGE block; send it.
4. Copy a received PGP message -> press Read (the 🔒/🔓 key shows lock state).

## Lock model
- Secret key is wrapped by an Android Keystore AES key that REQUIRES user authentication
  (fingerprint/face or the phone's PIN/pattern/password). Locked = the OS will not release it.
- After unlocking, the key lives in memory only; wiped on auto-lock timeout (1/5/15/60 min),
  "Lock now", or screen-off.
- Locked keyboard can't encrypt (no signing) or decrypt. Public key / contacts / fingerprints need no unlock.
- Decrypted text disappears from the keyboard after 15 s; crypto buttons are hidden in password fields.
- Control app blocks screenshots (FLAG_SECURE). The app has no INTERNET permission.

## Limits
- Plain OpenPGP: no forward secrecy; a stolen+unlocked secret key reads past messages.
- Untested build, written without SDK/network. PGPainless API names pinned to 1.6.7.
- Android may refuse to start the unlock Activity from the keyboard on some ROMs; if so, unlock in the app.

## Keyboard
- Big keys (Compact / Normal / Large in the app's Settings card), 2dp gaps so there are no dead zones.
- Keys fire on touch-down with a preview bubble; hold backspace to repeat; haptic tap on every key.
- Auto-capitalise at sentence start, double-tap shift = caps lock, double-space = ". ".
- Number row always visible; landscape mode uses a compact layout and never goes fullscreen.
