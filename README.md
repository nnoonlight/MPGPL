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
- The app itself asks for your screen lock before showing anything (erase stays available). A countdown to
  auto-lock shows in the app and on the keyboard's lock button.
- Locked keyboard can't encrypt (no signing) or decrypt. Public key / contacts / fingerprints need no unlock.
- Decrypted text disappears from the keyboard after 15 s; crypto buttons are hidden in password fields.
- Control app blocks screenshots (FLAG_SECURE). The app has no INTERNET permission.

## Limits
- Plain OpenPGP: no forward secrecy; a stolen+unlocked secret key reads past messages.
- Untested build, written without SDK/network. PGPainless API names pinned to 1.6.7.
- Android may refuse to start the unlock Activity from the keyboard on some ROMs; if so, unlock in the app.

## Keyboard
- Gboard proportions: 46dp keys on a 58dp row pitch, 5dp gaps, 46dp top strip (Encrypt/Read toolbar).
  Settings -> "Keyboard size": Compact / Gboard size / Large.
- Keys fill their whole grid cell (no dead zones); preview bubble is drawn inside the keyboard, above the key.
- Top letter row shows digit hints: long-press to type the digit (no separate number row).
- Auto-capitalise, double-tap shift = caps lock, double-space = ". ", hold backspace to repeat.
- Theme: Settings -> "Keyboard theme": System (wallpaper), Midnight, AMOLED black, Forest, Rose, or Custom
  (background, key and accent colours as #RRGGBB). "Key colour" changes just the keys, "Choose background image"
  puts a photo behind them, and "Reset keyboard look to default" undoes all of it. Flat Gboard-style keys, pill Enter key.

## Emoji mode
- Toggle with the 😀 key on the keyboard (or in the app's Settings). Encrypt then writes the message as
  🔐 + one emoji per byte of the binary OpenPGP message (256-emoji alphabet). Same encryption, just re-encoded;
  it is longer than the armored text. Read auto-detects both formats, so you can mix modes freely.

## Keys: add / import / clear
- Add by pasting, import from clipboard, import from a file (.asc/.txt armored, .gpg/.pgp binary; files with
  several keys offer all of them), or just share key text / a file to CryptoKB from any app.
- Duplicates and your own key are skipped; secret keys are refused. Names are editable before importing.
- "Save my public key to file" exports a .asc. "Clear all contacts" and "Reset my key" both ask first.

## Shared private key (one identity on several phones / people)
- Key management -> "Export private key...": asks for a passphrase (8+ chars), needs your unlock, and saves an
  armored, passphrase-protected key to a FILE you choose (never the clipboard or share sheet).
- "Import private key..." (also offered when you have no key yet): paste text or pick a file. Passphrase-protected
  keys (CryptoKB or GnuPG exports) are unlocked, then re-wrapped under THIS phone's Keystore + screen lock.
  Importing replaces your current key after a confirmation.
- Everyone with the key reads the same messages and signs as the same identity: signatures can't tell users apart,
  and if one phone is lost the key must be rotated for everybody. For a group, use one dedicated group key.

## Cryptographic erase
- Key management -> "Cryptographic erase...": destroys your private key, public key and the Android Keystore key
  that wraps them (that deletion is what makes the stored data permanently unreadable), overwrites and removes the
  stored key data, and wipes the in-memory session. Optional: also contacts, settings and the clipboard.
- Needs no unlock, so it works while locked. Confirmation requires typing ERASE.
- Not touched: files you exported (.asc) and other phones that hold the same key.

## Signing the APK
- `cryptokb-release.jks` + `keystore.properties` (project root) are picked up automatically by app/build.gradle.kts,
  for both debug and release builds. Build > Generate Signed App Bundle / APK, or `./gradlew assembleRelease`.
- Make your OWN key with `./make-keystore.sh` (recommended: the bundled one was generated in a chat sandbox).
  Back it up: if you lose it you can't update the installed app in place, you'd have to uninstall first
  (which also loses your key, since it lives in the app's Keystore).
- Never commit or share the .jks / keystore.properties (.gitignore already excludes them).

## Emoji picker & clipboard (keyboard)
- 🙂 key (bottom row) opens an emoji picker with 5 categories; ABC returns to the keys.
- 📋 chip (toolbar) opens clipboard history: tap an item to paste it. History is in memory only (last 12 copies),
  never saved to disk, skips clips Android marks sensitive, is cleared on screen-off / erase, and is not recorded
  in password fields. "Clear all" empties it.
- The toolbar chip that reads "PGP" / "😀" switches Encrypt's output between a PGP text block and emoji mode.
- Cryptographic erase now asks a single "Are you sure?" and erases instantly on Yes.

## Number pad and swipe to copy
- Number, phone, date and PIN fields (including Android's PIN prompt, when it uses your keyboard) show a number pad.
- Under a decrypted message, slide the "Slide to copy" bar right: copies to the Android clipboard and the keyboard's 📋.

## Word suggestions
- Offline, from assets/words.txt (common words plus the en_US Hunspell list) and words you type.
- Learned words are stored unencrypted in the app's private storage. Never learned in password fields.
- Long-press a suggestion to forget it; Settings has "Clear learned words" and an on/off switch.
