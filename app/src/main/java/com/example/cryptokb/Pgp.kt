package io.github.nnoonlight.mpgpl

import android.app.KeyguardManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKeyRing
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

    /** Finds a PGP block in pasted text, even if a chat app re-wrapped or indented the lines. */
    fun extractBlock(text: String, type: String): String? {
        val m = Regex("-----BEGIN PGP $type-----([\\s\\S]*?)-----END PGP $type-----").find(text) ?: return null
        val lines = m.groupValues[1].lines()
            .map { it.trim().trimStart('>', ' ') }
            .filter { it.isNotEmpty() && !it.contains(':') } // drops "Version: ..." style headers
        val crc = lines.firstOrNull { it.startsWith("=") && it.length == 5 }
        val body = lines.filter { !(it.startsWith("=") && it.length == 5) }.joinToString("")
        return "-----BEGIN PGP $type-----\n\n" +
            body.chunked(64).joinToString("\n") + "\n" +
            (if (crc != null) crc + "\n" else "") +
            "-----END PGP $type-----\n"
    }

    fun parsePublic(text: String): PGPPublicKeyRing? = try {
        extractBlock(text, "PUBLIC KEY BLOCK")?.let { PGPainless.readKeyRing().publicKeyRing(it) }
    } catch (e: Exception) { null }

    // ---- messages ----

    /** Encrypts to the contact AND to yourself (so you can re-read sent messages), signed by you. */
    fun encrypt(me: Identity, to: Contact, plaintext: String): String {
        val bos = ByteArrayOutputStream()
        val enc = EncryptionOptions.encryptCommunications()
            .addRecipient(to.cert)
            .addRecipient(me.cert)
        val sign = SigningOptions.get().addInlineSignature(
            SecretKeyRingProtector.unprotectedKeys(), me.secret, DocumentSignatureType.BINARY_DOCUMENT
        )
        val stream = PGPainless.encryptAndOrSign()
            .onOutputStream(bos)
            .withOptions(ProducerOptions.signAndEncrypt(enc, sign).setAsciiArmor(true))
        stream.write(plaintext.toByteArray(Charsets.UTF_8))
        stream.close()
        return bos.toString("UTF-8")
    }

    fun decrypt(me: Identity, armored: String, contacts: List<Contact>): Decrypted? = try {
        val opts = ConsumerOptions.get()
            .addDecryptionKey(me.secret, SecretKeyRingProtector.unprotectedKeys())
            .addVerificationCert(me.cert)
        contacts.forEach { opts.addVerificationCert(it.cert) }
        val ds = PGPainless.decryptAndOrVerify()
            .onInputStream(ByteArrayInputStream(armored.toByteArray(Charsets.UTF_8)))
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
