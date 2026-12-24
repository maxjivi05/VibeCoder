package com.coding.assistant.connectors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class GoogleAccessTest {
    private val scope = "https://www.googleapis.com/auth/documents https://www.googleapis.com/auth/drive.readonly"

    @Test
    fun aGrantIsRenewedBeforeTheHourIsOver() {
        val grant = googleGrant("token", scope.split(' '), scope, now = 0L)
        assertFalse(grant.expired(now = 45 * 60_000L))
        assertTrue(grant.expired(now = 50 * 60_000L))
        assertEquals(scope, grant.resource)
        assertEquals(ConnectorCatalog.GOOGLE, grant.client.id)
    }

    @Test
    fun aPartlyAllowedGrantIsRefused() {
        assertThrows(IOException::class.java) { googleGrant("token", scope.split(' ').take(1), scope) }
    }

    @Test
    fun anUnregisteredBuildOrMissingPlayServicesAsksForAnOwnKey() {
        listOf(1, 3, 9, 10, 17).forEach { assertTrue(googleFailure(it, null) is OwnKeyNeeded) }
        assertTrue(googleFailure(8, "8: [28444] Developer console is not set up correctly.") is OwnKeyNeeded)
        assertTrue(googleFailure(8, "UNREGISTERED_ON_API_CONSOLE") is OwnKeyNeeded)
    }

    @Test
    fun otherFailuresDoNotAskForAnOwnKey() {
        listOf(4, 7, 8, 13, 16).forEach { assertFalse(googleFailure(it, null) is OwnKeyNeeded) }
        assertTrue(googleFailure(4, null) is SignInNeeded)
        assertTrue(googleFailure(16, null) is SignInCancelled)
    }

    @Test
    fun everyGoogleConnectorNamesItsScopes() {
        val google = ConnectorCatalog.presets.filter { it.auth == Auth.GOOGLE }
        assertEquals(6, google.size)
        google.forEach { connector -> assertTrue(connector.scope.orEmpty().split(' ').all { it.startsWith("https://www.googleapis.com/auth/") }) }
    }
}
