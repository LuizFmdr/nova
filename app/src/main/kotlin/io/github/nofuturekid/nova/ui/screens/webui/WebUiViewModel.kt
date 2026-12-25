package io.github.nofuturekid.nova.ui.screens.webui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.nofuturekid.nova.data.local.SettingsStore
import java.net.URI
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class WebUiViewModel @Inject constructor(private val settings: SettingsStore) : ViewModel() {
    /** Null until read. The page loads only after that, so the first certificate check already sees the pins. */
    val pins: StateFlow<Map<String, String>?> =
        settings.webUiCertPins.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun pin(hostPort: String, sha256: String) {
        viewModelScope.launch { settings.setWebUiPin(hostPort, sha256) }
    }
}

/** The host:port a web UI certificate pin applies to; https without a port is 443. Null when the URL has no host. */
fun pinKey(url: String): String? =
    runCatching { URI(url) }.getOrNull()?.takeIf { it.host != null }
        ?.let { "${it.host}:${if (it.port == -1) 443 else it.port}" }
