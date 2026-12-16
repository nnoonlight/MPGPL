package com.example.cryptokb

import android.app.KeyguardManager
import android.content.ClipboardManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.pgpainless.util.Passphrase
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.DocumentSignatureType
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.encryption_signing.SigningOptions
import org.pgpainless.key.generation.KeySpec
import org.pgpainless.key.generation.type.KeyType
import org.pgpainless.key.generation.type.eddsa.EdDSACurve
import org.pgpainless.key.generation.type.xdh.XDHSpec
import org.pgpainless.key.protection.SecretKeyRingProtector
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * OpenPGP via PGPainless/Bouncy Castle.
 *  - Identity: Ed25519 primary key (certify + sign) + X25519 encryption subkey
 *  - Messages: signed + encrypted, ASCII-armored
 *  - The SECRET key is wrapped by an Android Keystore AES key that REQUIRES user authentication
 *    (biometric or phone PIN/pattern/password). Without a recent unlock, the OS refuses to
 *    release it - even to this app. The public certificate is stored separately in the clear.
 */
object Pgp {
    private const val KS = "AndroidKeyStore"
    private const val WRAP_ALIAS = "cryptokb_wrap_auth"
    private const val AUTH_WINDOW_S = 30   // OS-level window after an unlock in which the key can be used

    class Identity(val secret: PGPSecretKeyRing, val cert: PGPPublicKeyRing)
    class Decrypted(val text: String, val signer: String?)

    fun deviceSecure(ctx: Context): Boolean =
        ctx.getSystemService(KeyguardManager::class.java).isDeviceSecure

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("identity_pgp2", Context.MODE_PRIVATE)

    fun hasKey(ctx: Context) = prefs(ctx).contains("secret") && prefs(ctx).contains("cert")

    // ---- identity ----

    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance(KS).apply { load(null) }
        (ks.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS)
        kg.init(
            KeyGenParameterSpec.Builder(
                WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(
                    AUTH_WINDOW_S,
                    KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG
                )
                .build()
        )
        return kg.generateKey()
    }

    /** Public certificate: always readable, no unlock needed. */
    fun cert(ctx: Context): PGPPublicKeyRing? =
        prefs(ctx).getString("cert", null)?.let { PGPainless.readKeyRing().publicKeyRing(it) }

    /** Call right after a successful unlock. Generates the identity (needs the Keystore key usable). */
    @Synchronized
    fun createKey(ctx: Context): Identity {
        val secret = PGPainless.buildKeyRing()
            .setPrimaryKey(
                KeySpec.getBuilder(
                    KeyType.EDDSA(EdDSACurve._Ed25519),
                    KeyFlag.CERTIFY_OTHER, KeyFlag.SIGN_DATA
                )
            )
            .addSubkey(
                KeySpec.getBuilder(
                    KeyType.XDH(XDHSpec._X25519),
                    KeyFlag.ENCRYPT_COMMS, KeyFlag.ENCRYPT_STORAGE
                )
            )
            .addUserId("CryptoKB user")
            .build()
        return installSecret(ctx, secret)
    }

    /**
     * Makes [secret] (unprotected) the identity: wraps it under the auth-bound Keystore key and stores it.
     * Used for generated keys and for imported private keys. Call right after a successful unlock.
     */
    @Synchronized
    fun installSecret(ctx: Context, secret: PGPSecretKeyRing): Identity {
        val cert = PGPainless.extractCertificate(secret)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrapKey())
        val blob = c.iv + c.doFinal(PGPainless.asciiArmor(secret).toByteArray(Charsets.UTF_8))
        prefs(ctx).edit()
            .putString("secret", Base64.encodeToString(blob, Base64.NO_WRAP))
            .putString("cert", PGPainless.asciiArmor(cert))
            .apply()
        return Identity(secret, cert)
    }

    /** Throws (UserNotAuthenticatedException etc.) if the user hasn't unlocked recently. */
    fun loadSecret(ctx: Context): Identity {
        val raw = Base64.decode(prefs(ctx).getString("secret", null)!!, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        val armored = String(c.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
        val secret = PGPainless.readKeyRing().secretKeyRing(armored)!!
        return Identity(secret, PGPainless.extractCertificate(secret))
    }

    // ---- keys ----

    fun armor(cert: PGPPublicKeyRing): String = PGPainless.asciiArmor(cert)

    fun fingerprint(cert: PGPPublicKeyRing): String =
        cert.publicKey.fingerprint.joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")

    private val DASHES = Regex("[\u2010-\u2015\u2212\uFE58\uFE63\uFF0D]")
    private val INVISIBLE = Regex("[\u200B-\u200D\u2060\uFEFF\u00AD]")

    /** Undoes what chat apps do to copied text: fancy dashes, invisible characters, odd spaces, CRLF. */
    fun cleanup(text: String): String = text.replace(INVISIBLE, "").replace(DASHES, "-")
        .replace('\u00A0', ' ').replace('\u202F', ' ').replace("\r", "")

    /**
     * All PGP blocks of [type] in the text, rebuilt into a clean block. Tolerates re-wrapping, "> " quoting,
     * stray spaces inside the lines, unicode dashes, a different number of dashes, and lower-case headers.
     */
    fun extractBlocks(text: String, type: String): List<String> =
        Regex("-{3,}\\s*BEGIN PGP $type\\s*-{3,}([\\s\\S]*?)-{3,}\\s*END PGP $type\\s*-{3,}", RegexOption.IGNORE_CASE)
            .findAll(cleanup(text)).map { m ->
                val joined = m.groupValues[1].lines()
                    .map { it.trim().trimStart('>', '|').trim() }
                    .map { line ->
                        // "Version: ..." style headers go; if the breaks were lost, keep what follows them.
                        if (!line.contains(':')) line else {
                            val words = line.split(Regex("\\s+"))
                            val start = words.indexOfFirst { it.length >= 40 && it.matches(Regex("[A-Za-z0-9+/=]+")) }
                            if (start < 0) "" else words.drop(start).joinToString("")
                        }
                    }
                    .filter { it.isNotEmpty() }
                    .joinToString("") { line -> line.filter { !it.isWhitespace() } }
                // A 4-character CRC after "=" may be glued to the end if the line breaks were lost.
                val hasCrc = joined.length % 4 == 1 && joined.length > 5 && joined[joined.length - 5] == '='
                val body = if (hasCrc) joined.dropLast(5) else joined
                val crc = if (hasCrc) joined.takeLast(5) else null
                "-----BEGIN PGP $type-----\n\n" +
                    body.chunked(64).joinToString("\n") + "\n" +
                    (if (crc != null) crc + "\n" else "") +
                    "-----END PGP $type-----\n"
            }.toList()

    /** Last resort for a message copied without its BEGIN/END lines: a long run of base64 lines. */
    private fun bareBase64(text: String): ByteArray? {
        val lines = cleanup(text).lines().map { it.trim().trimStart('>', '|').trim() }
        var best: ByteArray? = null
        var run = StringBuilder()
        fun flush() {
            val b = run.toString().let { if (it.length % 4 == 1 && it[it.length - 5] == '=') it.dropLast(5) else it }
            run = StringBuilder()
            if (b.length < 100 || b.length % 4 != 0) return
            val bytes = try { java.util.Base64.getDecoder().decode(b) } catch (e: Exception) { return }
            // First byte of any OpenPGP packet has its top bit set.
            if (bytes.size >= 60 && (bytes[0].toInt() and 0x80) != 0 && (best == null || bytes.size > best!!.size)) best = bytes
        }
        for (l in lines) {
            if (l.matches(Regex("[A-Za-z0-9+/]{20,80}={0,3}")) || (run.isNotEmpty() && l.matches(Regex("=[A-Za-z0-9+/]{4}")))) run.append(l)
            else flush()
        }
        flush()
        return best
    }

    /** A plain-English reason why [text] holds no readable PGP message. */
    fun whyNoMessage(text: String?): String {
        val t = cleanup(text ?: "")
        return when {
            t.isBlank() -> "Nothing copied yet. Copy the whole message first, then press Read."
            t.contains("BEGIN PGP MESSAGE", true) && !t.contains("END PGP MESSAGE", true) ->
                "The copied message is cut off: its END line is missing. Copy the whole message."
            t.contains("END PGP MESSAGE", true) && !t.contains("BEGIN PGP MESSAGE", true) ->
                "The copied message is cut off: its BEGIN line is missing. Copy the whole message."
            t.contains("BEGIN PGP PUBLIC KEY", true) -> "That is a public key, not a message. Add it under Contacts in the app."
            t.contains("BEGIN PGP PRIVATE KEY", true) -> "That is a private key, not a message."
            else -> "No encrypted message in the copied text (${t.length} characters). Copy the full block, from " +
                "-----BEGIN PGP MESSAGE----- to -----END PGP MESSAGE-----."
        }
    }

    fun extractBlock(text: String, type: String): String? = extractBlocks(text, type).firstOrNull()

    private fun readRings(block: ByteArray): List<PGPPublicKeyRing> = try {
        PGPainless.readKeyRing().publicKeyRingCollection(ByteArrayInputStream(block)).keyRings.asSequence().toList()
    } catch (e: Exception) { emptyList() }

    /** Every public key found in pasted text (several blocks, or several keys in one block). */
    fun parsePublicKeys(text: String): List<PGPPublicKeyRing> =
        extractBlocks(text, "PUBLIC KEY BLOCK").flatMap { readRings(it.toByteArray(Charsets.UTF_8)) }

    fun parsePublic(text: String): PGPPublicKeyRing? = parsePublicKeys(text).firstOrNull()

    /** Reads a key file: armored (.asc/.txt) or binary (.gpg/.pgp). */
    fun readKeyFile(bytes: ByteArray): List<PGPPublicKeyRing> {
        val asText = parsePublicKeys(String(bytes, Charsets.UTF_8))
        return if (asText.isNotEmpty()) asText else readRings(bytes)
    }

    fun containsSecretKey(text: String) = text.contains("BEGIN PGP PRIVATE KEY BLOCK")

    fun suggestedName(cert: PGPPublicKeyRing): String {
        val ids = cert.publicKey.userIDs
        val uid = if (ids.hasNext()) ids.next() else ""
        val name = uid.substringBefore('<').trim()
        return if (name == "CryptoKB user") "" else name
    }

    // ---- private key import / export (shared identity) ----

    private fun readSecretRings(b: ByteArray): List<PGPSecretKeyRing> = try {
        PGPainless.readKeyRing().secretKeyRingCollection(ByteArrayInputStream(b)).keyRings.asSequence().toList()
    } catch (e: Exception) { emptyList() }

    /** Private keys in pasted text (armored) or a file (armored or binary). */
    fun parseSecretKeys(bytes: ByteArray): List<PGPSecretKeyRing> {
        val fromText = extractBlocks(String(bytes, Charsets.UTF_8), "PRIVATE KEY BLOCK")
            .flatMap { readSecretRings(it.toByteArray(Charsets.UTF_8)) }
        return if (fromText.isNotEmpty()) fromText else readSecretRings(bytes)
    }

    /** False for stripped keys / smart-card stubs that contain no actual secret material. */
    fun hasPrivateMaterial(ring: PGPSecretKeyRing) = !ring.secretKey.isPrivateKeyEmpty

    fun needsPassphrase(ring: PGPSecretKeyRing) =
        ring.secretKeys.asSequence().any { it.keyEncryptionAlgorithm != 0 }

    fun certOf(ring: PGPSecretKeyRing): PGPPublicKeyRing = PGPainless.extractCertificate(ring)

    /** Unlocks a passphrase-protected key (throws on a wrong passphrase) and returns it unprotected. */
    fun removePassphrase(ring: PGPSecretKeyRing, passphrase: String): PGPSecretKeyRing =
        PGPainless.modifyKeyRing(ring)
            .changePassphraseFromOldPassphrase(Passphrase.fromPassword(passphrase))
            .withSecureDefaultSettings()
            .toNoPassphrase()
            .done()

    /** Armored private key, protected by [passphrase], for moving to another phone / person. */
    fun exportSecretProtected(secret: PGPSecretKeyRing, passphrase: String): String {
        val protectedRing = PGPainless.modifyKeyRing(secret)
            .changePassphraseFromOldPassphrase(Passphrase.emptyPassphrase())
            .withSecureDefaultSettings()
            .toNewPassphrase(Passphrase.fromPassword(passphrase))
            .done()
        return PGPainless.asciiArmor(protectedRing)
    }

    /** Deletes your identity (secret + public) and its Keystore wrapping key. */
    fun reset(ctx: Context) { erase(ctx, everything = false) }

    /**
     * CRYPTOGRAPHIC ERASURE. The secret key only ever exists on disk wrapped by a Keystore key, so destroying
     * that Keystore key first makes every stored copy unrecoverable. The stored private/public key data is then
     * overwritten with random bytes and removed. [everything] also wipes contacts, settings and the clipboard.
     * Needs no unlock, so it works even while locked. Returns true if the Keystore key is confirmed gone.
     */
    @Synchronized
    fun erase(ctx: Context, everything: Boolean): Boolean {
        Session.lock()                                   // drop the in-memory key
        ClipHistory.clear()
        Words.clear(ctx)
        var gone = false
        try {                                            // the irreversible step
            val ks = KeyStore.getInstance(KS).apply { load(null) }
            for (alias in listOf(WRAP_ALIAS, "cryptokb_wrap_pgp", "cryptokb_wrap")) {
                if (ks.containsAlias(alias)) ks.deleteEntry(alias)
            }
            gone = !ks.containsAlias(WRAP_ALIAS)
        } catch (e: Exception) { }
        val rng = SecureRandom()
        for (name in listOf("identity_pgp2", "identity_pgp", "identity")) {
            val p = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
            if (p.all.isNotEmpty()) {                    // best-effort overwrite, then delete
                val e = p.edit()
                p.all.keys.forEach { k ->
                    e.putString(k, Base64.encodeToString(ByteArray(2048).also { rng.nextBytes(it) }, Base64.NO_WRAP))
                }
                e.commit()
            }
            p.edit().clear().commit()
        }
        if (everything) {
            KbTheme.image(ctx).delete()
            ctx.getSharedPreferences("contacts_pgp", Context.MODE_PRIVATE).edit().clear().commit()
            ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
            try { ctx.getSystemService(ClipboardManager::class.java).clearPrimaryClip() } catch (e: Exception) { }
        }
        return gone
    }

    // ---- messages ----

    /** The encrypted message from pasted text: an armored PGP block, or an emoji-mode message. */
    fun extractMessage(text: String, lenient: Boolean = false): ByteArray? =
        extractBlock(text, "MESSAGE")?.toByteArray(Charsets.UTF_8) ?: EmojiCodec.decode(text)
            ?: if (lenient) bareBase64(text) else null

    /**
     * Encrypts to the contact AND to yourself (so you can re-read sent messages), signed by you.
     * [armor] = true gives "-----BEGIN PGP MESSAGE-----" text, false gives raw bytes (for emoji mode).
     */
    fun encrypt(me: Identity, to: Contact, plaintext: String, armor: Boolean): ByteArray {
        val bos = ByteArrayOutputStream()
        val enc = EncryptionOptions.encryptCommunications()
            .addRecipient(to.cert)
            .addRecipient(me.cert)
        val sign = SigningOptions.get().addInlineSignature(
            SecretKeyRingProtector.unprotectedKeys(), me.secret, DocumentSignatureType.BINARY_DOCUMENT
        )
        val stream = PGPainless.encryptAndOrSign()
            .onOutputStream(bos)
            .withOptions(ProducerOptions.signAndEncrypt(enc, sign).setAsciiArmor(armor))
        stream.write(plaintext.toByteArray(Charsets.UTF_8))
        stream.close()
        return bos.toByteArray()
    }

    fun decrypt(me: Identity, data: ByteArray, contacts: List<Contact>): Decrypted? = try {
        val opts = ConsumerOptions.get()
            .addDecryptionKey(me.secret, SecretKeyRingProtector.unprotectedKeys())
            .addVerificationCert(me.cert)
        contacts.forEach { opts.addVerificationCert(it.cert) }
        val ds = PGPainless.decryptAndOrVerify()
            .onInputStream(ByteArrayInputStream(data))
            .withOptions(opts)
        val out = ByteArrayOutputStream()
        ds.copyTo(out)
        ds.close()
        val md = ds.metadata
        val signer = when {
            md.isVerifiedSignedBy(me.cert) -> "you"
            else -> contacts.firstOrNull { md.isVerifiedSignedBy(it.cert) }?.name
        }
        Decrypted(out.toString("UTF-8"), signer)
    } catch (e: Exception) { null }
}
