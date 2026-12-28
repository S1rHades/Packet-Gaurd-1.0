package io.github.romanvht.byedpi.ui

import io.github.romanvht.byedpi.utility.NetworkMemory
import android.net.NetworkRequest
import android.net.NetworkCapabilities
import android.net.Network
import android.net.LinkProperties
import android.net.ConnectivityManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.romanvht.byedpi.data.AppStatus
import io.github.romanvht.byedpi.data.FAILED_BROADCAST
import io.github.romanvht.byedpi.data.Mode
import io.github.romanvht.byedpi.data.STARTED_BROADCAST
import io.github.romanvht.byedpi.data.STOPPED_BROADCAST
import io.github.romanvht.byedpi.services.ServiceManager
import io.github.romanvht.byedpi.services.TestService
import io.github.romanvht.byedpi.services.appStatus
import io.github.romanvht.byedpi.utility.DomainListUtils
import io.github.romanvht.byedpi.utility.HistoryUtils
import io.github.romanvht.byedpi.utility.SiteCheckUtils
import io.github.romanvht.byedpi.utility.getCmdArgs
import io.github.romanvht.byedpi.utility.getCmdEnable
import io.github.romanvht.byedpi.utility.getPreferences
import io.github.romanvht.byedpi.utility.getProxyIpAndPort
import io.github.romanvht.byedpi.utility.mode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.romanvht.byedpi.R

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data class Connected(val mode: Mode) : ConnectionState
    data class Failed(val message: String) : ConnectionState
}

data class LiveMetrics(val latencyMs: Long? = null, val successRate: Int? = null)

data class ActiveProfile(val name: String, val args: String, val modeLabel: String)

/** How much of a page the live check reads: past where blocking cuts it off, but light on mobile data. */
private const val HEALTH_MAX_BYTES = 64L * 1024

/**
 * Front-end state for the Connect tab. All real work is done by upstream's ServiceManager;
 * this class only translates its status into UI state and runs a light health probe.
 */
class ConnectViewModel(app: Application) : AndroidViewModel(app) {

    private val appCtx: Context = app

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _metrics = MutableStateFlow(LiveMetrics())
    val metrics: StateFlow<LiveMetrics> = _metrics.asStateFlow()

    private val _profile = MutableStateFlow(readProfile())
    val profile: StateFlow<ActiveProfile> = _profile.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /**
     * True when sites keep failing while connected (under half of the last checks worked):
     * Connect then offers to find a new setting. Cleared on reconnect or when dismissed.
     */
    private val _struggling = MutableStateFlow(false)
    val struggling: StateFlow<Boolean> = _struggling.asStateFlow()
    private var struggleDismissed = false

    fun dismissStruggle() {
        struggleDismissed = true
        _struggling.value = false
    }

    // ---- per-network strategies ------------------------------------------------------------

    // Null at first, so opening the app on a network with a saved strategy also switches to it.
    private var lastNetwork: String? = null
    private var networkJob: Job? = null
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onNetworkChanged()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = onNetworkChanged()
        override fun onLost(network: Network) = onNetworkChanged()
    }

    /**
     * When the phone moves to a network it has a saved strategy for, switch to it (with Undo).
     * Waits a few seconds for the network to settle, since a change comes in several steps.
     */
    private fun onNetworkChanged() {
        networkJob?.cancel()
        networkJob = viewModelScope.launch {
            delay(4_000)
            val key = withContext(Dispatchers.IO) { NetworkMemory.currentKey(appCtx) } ?: return@launch
            if (key == lastNetwork) return@launch
            lastNetwork = key
            if (TestService.isRunning || CommandGenerator.isRunning) return@launch
            val prefs = appCtx.getPreferences()
            val saved = NetworkMemory.switchTo(prefs.getCmdEnable(), prefs.getCmdArgs(), NetworkMemory.saved(appCtx, key))
                ?: return@launch
            withContext(Dispatchers.IO) {
                StrategyApplier.apply(appCtx, saved, null, why = appCtx.getString(R.string.pg_net_switched))
            }
            refreshProfile()
        }
    }

    private val visible = MutableStateFlow(false)

    /** Whether the app is on screen: the live checks pause while it isn't. */
    fun setVisible(onScreen: Boolean) {
        visible.value = onScreen
    }

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private var connectJob: Job? = null
    private var healthJob: Job? = null
    private val samples = ArrayDeque<Long?>() // last probes; null = failed

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                STOPPED_BROADCAST -> if (connectJob?.isActive != true) {
                    stopHealth()
                    _state.value = ConnectionState.Disconnected
                }

                FAILED_BROADCAST -> {
                    stopHealth()
                    _state.value = ConnectionState.Failed(appCtx.getString(R.string.pg_err_service_stopped))
                }

                else -> syncFromService()
            }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(STARTED_BROADCAST)
            addAction(STOPPED_BROADCAST)
            addAction(FAILED_BROADCAST)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appCtx.registerReceiver(receiver, filter)
        }
        ServiceManager.refresh(appCtx)
        syncFromService()
        runCatching {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            (appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.registerNetworkCallback(request, networkCallback)
        }
    }

    /** VPN permission must already be granted (the UI handles that step). */
    fun connect() {
        if (TestService.isRunning || CommandGenerator.isRunning) {
            say(appCtx.getString(R.string.pg_benchmark_running))
            return
        }
        if (connectJob?.isActive == true) return
        val mode = appCtx.getPreferences().mode()
        _state.value = ConnectionState.Connecting
        connectJob = viewModelScope.launch {
            val ok = try {
                ServiceManager.waitStart(appCtx, mode)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            connectJob = null
            if (ok && appStatus.first == AppStatus.Running) {
                _state.value = ConnectionState.Connected(mode)
                startHealth()
            } else {
                _state.value = ConnectionState.Failed(appCtx.getString(R.string.pg_err_engine_start))
            }
        }
    }

    fun disconnect() {
        connectJob?.cancel()
        connectJob = null
        stopHealth()
        ServiceManager.stop()
        _state.value = ConnectionState.Disconnected
    }

    /** Pull to refresh: re-reads the service state and, when connected, checks the sites now. */
    fun refreshNow() {
        if (_refreshing.value) return
        _refreshing.value = true
        viewModelScope.launch {
            try {
                ServiceManager.refresh(appCtx)
                syncFromService()
                refreshProfile()
                if (_state.value is ConnectionState.Connected) probeOnce() else delay(400)
            } finally {
                _refreshing.value = false
            }
        }
    }

    fun refreshProfile() {
        _profile.value = readProfile()
    }

    fun syncFromService() {
        if (connectJob?.isActive == true) return
        val (status, mode) = appStatus
        if (status == AppStatus.Running) {
            _state.value = ConnectionState.Connected(mode)
            startHealth()
        } else {
            stopHealth()
            if (_state.value !is ConnectionState.Failed) _state.value = ConnectionState.Disconnected
        }
    }

    private fun readProfile(): ActiveProfile {
        val prefs = appCtx.getPreferences()
        val modeLabel = appCtx.getString(if (prefs.mode() == Mode.VPN) R.string.pg_mode_vpn_long else R.string.pg_mode_proxy)
        if (!prefs.getCmdEnable()) {
            return ActiveProfile(
                appCtx.getString(R.string.pg_profile_engine),
                appCtx.getString(R.string.pg_profile_engine_desc),
                modeLabel
            )
        }
        val args = prefs.getCmdArgs()
        val name = HistoryUtils(appCtx).getHistory()
            .firstOrNull { it.text == args }?.name?.takeIf { it.isNotBlank() }
        return ActiveProfile(name ?: appCtx.getString(R.string.pg_custom_strategy), args, modeLabel)
    }

    // ---- live latency / success rate -----------------------------------------------------

    private fun startHealth() {
        if (healthJob?.isActive == true) return
        samples.clear()
        _metrics.value = LiveMetrics()
        healthJob = viewModelScope.launch {
            // A failed sync only means the latency check uses the lists as they were.
            withContext(Dispatchers.IO) { runCatching { DomainListUtils.syncLists(appCtx) } }
            delay(1_500) // let the proxy settle
            while (isActive) {
                visible.first { it } // nobody sees the numbers while the app is in the background
                probeOnce()
                delay(20_000)
            }
        }
    }

    private fun stopHealth() {
        healthJob?.cancel()
        healthJob = null
        _struggling.value = false
        struggleDismissed = false
        samples.clear()
        _metrics.value = LiveMetrics()
    }

    private suspend fun probeOnce() {
        val sites = withContext(Dispatchers.IO) { DomainListUtils.getActiveDomains(appCtx) }
            .take(3).ifEmpty { listOf("google.com") }
        val (ipRaw, portRaw) = appCtx.getPreferences().getProxyIpAndPort()
        val host = when (ipRaw) {
            "0.0.0.0" -> "127.0.0.1"
            "::", "[::]" -> "::1"
            else -> ipRaw
        }
        val port = portRaw.toIntOrNull() ?: 1080

        val results = mutableListOf<Long?>()
        try {
            SiteCheckUtils(host, port).checkSitesAsync(
                sites = sites,
                requestsCount = 1,
                requestTimeout = 4,
                concurrentRequests = sites.size,
                maxBytes = HEALTH_MAX_BYTES,
                onSiteProbed = { p ->
                    synchronized(results) {
                        results.add(if (p.successCount > 0) p.avgLatencyMs ?: 0L else null)
                    }
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            repeat(sites.size) { results.add(null) }
        }

        synchronized(samples) {
            results.forEach { samples.addLast(it) }
            while (samples.size > 12) samples.removeFirst()
            val ok = samples.filterNotNull()
            _metrics.value = LiveMetrics(
                latencyMs = if (ok.isEmpty()) null else ok.sum() / ok.size,
                successRate = if (samples.isEmpty()) null else ok.size * 100 / samples.size
            )
            // At least two rounds of checks, and most of them failing.
            _struggling.value = !struggleDismissed && samples.size >= 6 && ok.size * 2 < samples.size
        }
    }

    private fun say(text: String) {
        _messages.tryEmit(text)
    }

    override fun onCleared() {
        runCatching { appCtx.unregisterReceiver(receiver) }
        runCatching { (appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.unregisterNetworkCallback(networkCallback) }
        super.onCleared()
    }
}
