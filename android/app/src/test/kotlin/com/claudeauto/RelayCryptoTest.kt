package com.claudeauto

import com.claudeauto.net.RelayCrypto
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Interop with the PC companion: the fixture was produced by pc-companion/src/tunnel.js
 * (sealAddress and proof with a real P-256 key), so this checks the Kotlin side against Node.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RelayCryptoTest {
    private val fx = JSONObject(javaClass.classLoader!!.getResource("relay_fixture.json").readText())

    @Test fun opensAddressSealedByThePc() {
        val o = RelayCrypto.open(fx.getString("sealed"), fx.getString("aesKey"))
        assertEquals("https://quiet-river-123.trycloudflare.com", o!!.getString("u"))
        assertTrue(o.getLong("t") > 0)
    }

    @Test fun wrongKeyOrTamperingFails() {
        assertNull(RelayCrypto.open(fx.getString("sealed"), "A".repeat(43)))
        val s = fx.getString("sealed")
        val tampered = s.substring(0, 20) + (if (s[20] == 'A') 'B' else 'A') + s.substring(21)
        assertNull(RelayCrypto.open(tampered, fx.getString("aesKey")))
    }

    @Test fun acceptsTheGenuinePcProof() {
        assertTrue(RelayCrypto.verifyProof(fx.getJSONObject("proof"), fx.getString("nonce"), fx.getString("fingerprint")))
    }

    @Test fun rejectsWrongNonceOrWrongPin() {
        assertFalse(RelayCrypto.verifyProof(fx.getJSONObject("proof"), "another-nonce-123456789", fx.getString("fingerprint")))
        assertFalse(RelayCrypto.verifyProof(fx.getJSONObject("proof"), fx.getString("nonce"), "0".repeat(64)))
        assertFalse(RelayCrypto.verifyProof(fx.getJSONObject("proof"), fx.getString("nonce"), ""))
    }
}
