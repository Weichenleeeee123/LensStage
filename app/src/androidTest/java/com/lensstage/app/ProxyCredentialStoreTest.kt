package com.lensstage.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lensstage.app.state.ProxyCredentialStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProxyCredentialStoreTest {
    @Test fun credentialCanBeRestoredOnlyForItsOriginalAddress() {
        val address = "https://lensstage.example"
        val token = "test-gateway-" + "a".repeat(32)
        val ciphertext = ProxyCredentialStore.seal(address, token)
        assertFalse(ciphertext.contains(token))
        assertEquals(token, ProxyCredentialStore.open(address, ciphertext))
        assertEquals(token, ProxyCredentialStore.open("$address/", ciphertext))
        assertTrue(runCatching { ProxyCredentialStore.open("https://other.example", ciphertext) }.isFailure)
    }
}
