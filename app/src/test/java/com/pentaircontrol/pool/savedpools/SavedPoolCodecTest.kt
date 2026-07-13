package com.pentaircontrol.pool.savedpools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPoolCodecTest {

    @Test
    fun version1_singleProfile_roundTrip() {
        val original = listOf(sampleRemoteProfile())
        val decoded = SavedPoolCodec.decode(SavedPoolCodec.encode(original))
        assertEquals(1, decoded.size)
        assertEquals(original[0].id, decoded[0].id)
        assertEquals(original[0].displayName, decoded[0].displayName)
        assertFalse(decoded[0].isPreferred)
        val r = decoded[0].routes[0] as SavedRoute.ScreenLogicRemote
        assertEquals("AB-CD-EF", r.systemCode)
        assertNull(r.password)
        assertTrue(r.passwordRequired)
    }

    @Test
    fun preferredFlag_roundTrip() {
        val p = sampleRemoteProfile().copy(isPreferred = true)
        val decoded = SavedPoolCodec.decode(SavedPoolCodec.encode(listOf(p)))
        assertTrue(decoded[0].isPreferred)
    }

    @Test
    fun multipleProfiles_roundTrip() {
        val original = listOf(
            sampleRemoteProfile(id = "p1", name = "Home"),
            sampleLocalProfile(id = "p2", name = "Cabin")
        )
        val decoded = SavedPoolCodec.decode(SavedPoolCodec.encode(original))
        assertEquals(2, decoded.size)
        assertEquals("Home", decoded[0].displayName)
        assertTrue(decoded[1].routes[0] is SavedRoute.ScreenLogicLocal)
    }

    @Test
    fun remoteAndLocalRoutes_roundTrip() {
        val profile = SavedPoolProfile(
            id = SavedPoolId("both"),
            displayName = "Both",
            adapterId = "pentair.screenlogic",
            controllerIdentity = "ctrl-1",
            createdAtMs = 1L,
            lastSuccessAtMs = 2L,
            preferredRoute = SavedRouteKind.SCREENLOGIC_REMOTE,
            routes = listOf(
                SavedRoute.ScreenLogicRemote("CODE11", "secret", false, false),
                SavedRoute.ScreenLogicLocal(
                    "192.168.1.10", 80, "GW", null, false, true, "ctrl-1"
                )
            ),
            isPreferred = true
        )
        val decoded = SavedPoolCodec.decode(SavedPoolCodec.encode(listOf(profile)))
        assertEquals(2, decoded[0].routes.size)
        assertTrue(decoded[0].isPreferred)
        assertEquals("CODE11", (decoded[0].routes[0] as SavedRoute.ScreenLogicRemote).systemCode)
    }

    @Test
    fun missingOptionalPassword_roundTrip() {
        val p = sampleRemoteProfile(password = null, passwordRequired = true)
        val r = SavedPoolCodec.decode(SavedPoolCodec.encode(listOf(p)))[0]
            .routes[0] as SavedRoute.ScreenLogicRemote
        assertNull(r.password)
        assertTrue(r.passwordRequired)
    }

    @Test
    fun unknownFutureVersion_rejected() {
        val good = SavedPoolCodec.encode(listOf(sampleRemoteProfile()))
        val bad = good.copyOf()
        bad[4] = 0
        bad[5] = 99
        val ex = assertThrows(VaultException::class.java) { SavedPoolCodec.decode(bad) }
        assertEquals(VaultHealth.UNSUPPORTED_SCHEMA, ex.health)
    }

    @Test
    fun truncatedPayload_rejected() {
        val good = SavedPoolCodec.encode(listOf(sampleRemoteProfile()))
        val ex = assertThrows(VaultException::class.java) {
            SavedPoolCodec.decode(good.copyOf(good.size / 2))
        }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun corruptMagic_rejected() {
        val good = SavedPoolCodec.encode(listOf(sampleRemoteProfile()))
        good[0] = 'X'.code.toByte()
        val ex = assertThrows(VaultException::class.java) { SavedPoolCodec.decode(good) }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun malformedStringLength_rejectedWithoutHugeAllocation() {
        val baos = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(baos).use { out ->
            out.writeBytes("WCSV")
            out.writeShort(1)
            out.writeInt(1)
            out.writeInt(Int.MAX_VALUE)
        }
        val ex = assertThrows(VaultException::class.java) {
            SavedPoolCodec.decode(baos.toByteArray())
        }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun duplicateProfileIds_rejectedOnEncode() {
        val a = sampleRemoteProfile(id = "dup")
        val b = sampleRemoteProfile(id = "dup", name = "Other")
        assertThrows(IllegalArgumentException::class.java) {
            SavedPoolCodec.encode(listOf(a, b))
        }
    }

    @Test
    fun toString_redactsSecrets() {
        val remote = SavedRoute.ScreenLogicRemote("SECRET-CODE", "hunter2", true, false)
        assertFalse(remote.toString().contains("SECRET-CODE"))
        assertFalse(remote.toString().contains("hunter2"))
    }

    companion object {
        fun sampleRemoteProfile(
            id: String = "id-1",
            name: String = "Pool",
            password: String? = null,
            passwordRequired: Boolean = true
        ) = SavedPoolProfile(
            id = SavedPoolId(id),
            displayName = name,
            adapterId = "pentair.screenlogic",
            controllerIdentity = null,
            createdAtMs = 100L,
            lastSuccessAtMs = 200L,
            preferredRoute = SavedRouteKind.SCREENLOGIC_REMOTE,
            routes = listOf(
                SavedRoute.ScreenLogicRemote(
                    systemCode = "AB-CD-EF",
                    password = password,
                    passwordRequired = passwordRequired,
                    blankPasswordSucceeded = false
                )
            )
        )

        fun sampleLocalProfile(id: String = "id-2", name: String = "Local") = SavedPoolProfile(
            id = SavedPoolId(id),
            displayName = name,
            adapterId = "pentair.screenlogic",
            controllerIdentity = "ctrl-local",
            createdAtMs = 100L,
            lastSuccessAtMs = 300L,
            preferredRoute = SavedRouteKind.SCREENLOGIC_LOCAL,
            routes = listOf(
                SavedRoute.ScreenLogicLocal(
                    "192.168.0.50", 80, "ScreenLogic", null, false, true, "ctrl-local"
                )
            )
        )
    }
}
