package io.github.nofuturekid.nova.ui.screens.webui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.nofuturekid.nova.data.alerts.StallWatch
import io.github.nofuturekid.nova.data.api.TrustDecision
import io.github.nofuturekid.nova.data.api.decidePinnedTrust
import io.github.nofuturekid.nova.data.local.SettingsStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * WHY: a container web UI with a self-signed certificate is trusted only after the user confirmed
 * that exact certificate for that host and port. The confirmation must last past a restart, must not
 * open any other port or host, and a certificate that changed must go back to the user, not load.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class WebUiCertPinTest {
    @get:Rule val stallWatch = StallWatch()

    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val trusted = "AA:BB:CC"
    private val other = "DD:EE:FF"

    /** The same call the web UI screen makes for every certificate error. */
    private fun decide(pins: Map<String, String>, url: String, presented: String) =
        decidePinnedTrust(defaultTrusts = false, pinned = pins[pinKey(url)], presented = presented)

    @Test fun a_confirmed_certificate_is_trusted_after_a_restart_on_its_own_host_and_port_only() = runBlocking {
        SettingsStore(ctx).setWebUiPin(pinKey("https://nas.example:8443/")!!, trusted)

        val pins = SettingsStore(ctx).webUiCertPins.first()

        assertEquals(TrustDecision.Accept, decide(pins, "https://nas.example:8443/settings?tab=1", trusted))
        assertEquals(TrustDecision.FirstUse(trusted), decide(pins, "https://nas.example:9443/", trusted))
        assertEquals(TrustDecision.FirstUse(trusted), decide(pins, "https://other.example:8443/", trusted))
    }

    @Test fun a_different_certificate_on_a_pinned_host_and_port_is_not_accepted() = runBlocking {
        SettingsStore(ctx).setWebUiPin(pinKey("https://nas.example:8443/")!!, trusted)

        val pins = SettingsStore(ctx).webUiCertPins.first()

        assertEquals(TrustDecision.Changed(trusted, other), decide(pins, "https://nas.example:8443/", other))
    }

    /** Why: the per-server pins guard the API key; a web UI confirmation must never land among them. */
    @Test fun web_ui_pins_stay_apart_from_the_server_pins() = runBlocking {
        val store = SettingsStore(ctx)
        store.setWebUiPin(pinKey("https://nas.example/")!!, trusted)

        assertEquals("nas.example:443", pinKey("https://nas.example/"))
        // Other test classes leave server pins in the same process-wide store, so look for this one only.
        assertFalse("nas.example:443" in store.certPins.first())
    }
}
