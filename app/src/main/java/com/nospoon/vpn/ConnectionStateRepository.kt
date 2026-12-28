package com.nospoon.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VpnSession(val state: ConnectionState, val configId: String?)

/**
 * Process-singleton repository for [ConnectionState]. The VPN service
 * updates it; the UI collects it via `lifecycleScope.launch { ... }`.
 *
 * Since the service runs in the same process as MainActivity (no
 * `android:process` override in the manifest), a plain object is enough
 * — no IPC, no Binder, no broadcast intent.
 *
 * StateFlow guarantees the current value is always observable: when a
 * new collector arrives, it receives the latest value immediately. This
 * replaces the previous "ACTION_QUERY" round-trip the Activity used to
 * seed its initial UI.
 */
object ConnectionStateRepository {
    private val _state = MutableStateFlow(VpnSession(ConnectionState.Disconnected, null))

    /** Read-only view of the current state. */
    val state: StateFlow<VpnSession> = _state.asStateFlow()

    // Main-thread only. Route taps against the latest queued command while Android
    // delivers it. Only the service publishes visible state, even across rotation.
    private data class Request(val token: String, val configId: String?)
    private var pending: Request? = null

    val selectedId: String?
        get() = pending.let { if (it == null) state.value.configId else it.configId }

    fun requested(token: String, configId: String?) {
        pending = Request(token, configId)
    }

    fun received(token: String?) {
        if (pending?.token == token) pending = null
    }

    /** Service-side: publish a new state. Safe to call from any thread. */
    fun update(newState: ConnectionState, configId: String?) {
        _state.value = VpnSession(newState, configId)
    }
}
