package com.roulete.chastity

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI

class SiwcLoopbackTest {
    @Test
    fun ignoresUnrelatedRequestsAndAcceptsTheMatchingCallback() = runBlocking {
        SiwcLoopback().use { listener ->
            val pending = async(Dispatchers.IO) { listener.await("expected") }
            assertEquals(400, getStatus(listener.redirectUri.replace("/auth/callback", "/favicon.ico")))
            assertEquals(400, getStatus("${listener.redirectUri}?code=other&state=wrong"))
            assertEquals(200, getStatus("${listener.redirectUri}?code=a%2Bb&state=expected&client_id=oaiapp_test"))
            val callback = pending.await()
            assertEquals("a+b", callback.code)
            assertEquals("oaiapp_test", callback.clientId)
            assertNull(callback.error)
        }
    }

    @Test
    fun returnsAnAuthorizationDenialWithoutACode() = runBlocking {
        SiwcLoopback().use { listener ->
            val pending = async(Dispatchers.IO) { listener.await("expected") }
            assertEquals(200, getStatus("${listener.redirectUri}?error=access_denied&state=expected"))
            val callback = pending.await()
            assertEquals("access_denied", callback.error)
            assertNull(callback.code)
        }
    }

    private fun getStatus(url: String): Int {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 2_000
            connection.readTimeout = 3_000
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }
}
