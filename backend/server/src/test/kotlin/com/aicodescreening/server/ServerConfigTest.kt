package com.aicodescreening.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ServerConfigTest {
    @Test
    fun usesDefaultSettings() {
        val config = loadServerConfig(emptyMap())

        assertEquals("127.0.0.1", config.host)
        assertEquals(8080, config.port)
    }

    @Test
    fun readsEnvironmentSettings() {
        val environment = mapOf(
            "SERVER_HOST" to "0.0.0.0",
            "SERVER_PORT" to "9090"
        )

        val config = loadServerConfig(environment)

        assertEquals("0.0.0.0", config.host)
        assertEquals(9090, config.port)
    }

    @Test
    fun rejectsNonNumericPort() {
        assertFailsWith<IllegalArgumentException> {
            loadServerConfig(mapOf("SERVER_PORT" to "abc"))
        }
    }

    @Test
    fun rejectsPortOutsideRange() {
        assertFailsWith<IllegalArgumentException> {
            loadServerConfig(mapOf("SERVER_PORT" to "65536"))
        }
    }

    @Test
    fun rejectsBlankHost() {
        assertFailsWith<IllegalArgumentException> {
            loadServerConfig(mapOf("SERVER_HOST" to "   "))
        }
    }

    @Test
    fun requiresLoopbackForTrustedProxy() {
        assertFailsWith<IllegalArgumentException> {
            loadServerConfig(mapOf("SERVER_HOST" to "0.0.0.0", "SERVER_TRUST_LOCAL_PROXY" to "true"))
        }
    }

    @Test
    fun usesProxyAddressOnlyWhenTrustedAndValid() {
        val local = "127.0.0.1"
        val direct = "192.0.2.10"
        assertEquals(direct, rateLimitAddress(direct, "192.0.2.20", true))
        assertEquals(local, rateLimitAddress(local, "192.0.2.20", false))
        assertEquals(local, rateLimitAddress(local, "192.0.2.20, 198.51.100.10", true))
        assertEquals("192.0.2.20", rateLimitAddress(local, "192.0.2.20", true))
        assertEquals("2001:db8:0:0:0:0:0:1", rateLimitAddress(local, "2001:db8::1", true))
    }
}
