package com.dsh.remote.net

import com.dsh.remote.quayremote.QuayRemoteModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostIdentityPinAndRelayTest {

    @Test
    fun backupRelayUrlsContainAllEightDomains() {
        val expected = listOf(
            "https://quay.us.ci",
            "https://quay.bot.cd",
            "https://quay.new.tg",
            "https://quay.ccwu.cc",
            "https://quay.kz.ci",
            "https://quay.xyz.ci",
            "https://quay.pc.ci",
            "https://quay.nl0.net",
        )
        assertEquals(expected, QuayRemoteModels.BACKUP_BASE_URLS)
        assertEquals(9, QuayRemoteModels.ALL_BASE_URLS.size)
        assertEquals(QuayRemoteModels.DEFAULT_BASE_URL, QuayRemoteModels.ALL_BASE_URLS.first())
    }

    @Test
    fun identityPinStorePinsMatchesRejectsMismatchAndRevokes() {
        val store = HostIdentityPinStore(backingFile = null)
        val first = store.verifyOrPin("h0123456789abcdef", fingerprint = "aa11bb22", spk = "spk-1", kid = "k1")
        assertTrue(first is HostIdentityPinStore.PinResult.Trusted && first.firstUse)

        val same = store.verifyOrPin("H0123456789ABCDEF", fingerprint = "aa11bb22", spk = "spk-1", kid = "k2")
        assertTrue(same is HostIdentityPinStore.PinResult.Trusted && !same.firstUse)

        val badFp = store.verifyOrPin("h0123456789abcdef", fingerprint = "deadbeef", spk = "spk-1")
        assertTrue(badFp is HostIdentityPinStore.PinResult.Mismatch)

        val badSpk = store.verifyOrPin("h0123456789abcdef", fingerprint = "aa11bb22", spk = "spk-evil")
        assertTrue(badSpk is HostIdentityPinStore.PinResult.Mismatch)

        store.revoke("h0123456789abcdef", reason = "compromised")
        val afterRevoke = store.verifyOrPin("h0123456789abcdef", fingerprint = "aa11bb22", spk = "spk-1")
        assertTrue(afterRevoke is HostIdentityPinStore.PinResult.Revoked)
    }

    @Test
    fun fourTierTransportPlanFollowsCanonicalOrder() {
        val full = EndpointSelector.buildTransportPlan(
            lanAvailable = true,
            hasLanCandidates = true,
            webrtcEnabled = true,
            forceRelay = false,
            turnAvailable = true,
        )
        assertEquals(
            listOf(
                EndpointSelector.TransportTier.LAN,
                EndpointSelector.TransportTier.P2P,
                EndpointSelector.TransportTier.TURN,
                EndpointSelector.TransportTier.RELAY,
            ),
            full.tiers,
        )

        val relayOnly = EndpointSelector.buildTransportPlan(
            lanAvailable = true,
            hasLanCandidates = true,
            webrtcEnabled = true,
            forceRelay = true,
            turnAvailable = true,
        )
        assertEquals(listOf(EndpointSelector.TransportTier.RELAY), relayOnly.tiers)
    }
}
