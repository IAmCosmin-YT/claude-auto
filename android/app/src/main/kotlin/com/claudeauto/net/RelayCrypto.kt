package com.claudeauto.net

import android.util.Base64
import org.json.JSONObject
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Crypto shared with the PC's tunnel.js (mobile-data access). */
object RelayCrypto {
    private const val B64URL = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

    fun newNonce(): String = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }.let { Base64.encodeToString(it, B64URL) }

    /** Opens an address sealed by sealAddress(): base64url(iv | ciphertext | tag), AES-256-GCM. */
    fun open(sealed: String, keyB64: String): JSONObject? = try {
        val raw = Base64.decode(sealed, B64URL)
        val key = SecretKeySpec(Base64.decode(keyB64, B64URL), "AES")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, 12))
        JSONObject(String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8))
    } catch (e: Exception) { null }

    /**
     * Checks a /api/proof answer: the certificate must be the pinned one (SHA-256 of its DER) and
     * the signature over the nonce must verify with that certificate's public key.
     */
    fun verifyProof(answer: JSONObject, nonce: String, pinnedFingerprint: String): Boolean = try {
        val der = Base64.decode(answer.getString("cert"), Base64.DEFAULT)
        if (pinnedFingerprint.isEmpty() || PinnedTls.sha256Hex(der) != pinnedFingerprint) false
        else {
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(cert.publicKey)
                update("claude-auto-proof:$nonce".toByteArray(Charsets.UTF_8))
                verify(Base64.decode(answer.getString("sig"), Base64.DEFAULT))
            }
        }
    } catch (e: Exception) { false }
}
