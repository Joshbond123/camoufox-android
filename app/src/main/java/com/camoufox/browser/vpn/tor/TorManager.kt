package com.camoufox.browser.vpn.tor

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.torproject.jni.TorService
import java.io.File

/**
 * Runs the embedded Tor through the upstream [TorService] from the
 * guardianproject/tor-android project (BSD-3, packaged as a classes-only
 * jar; the libtor.so binary is shipped in jniLibs).
 *
 * Lifecycle:
 *  1. write the bridge-only torrc (see [TorrcBuilder]) to
 *     [TorService.getTorrc];
 *  2. start + bind the service;
 *  3. poll `GETINFO status/bootstrap-phase` over the control connection and
 *     follow the service's ACTION_STATUS broadcasts;
 *  4. report only observed state: progress percentage, the real SOCKS port
 *     from `getSocksPort()`, and `bootstrapped` only when Tor itself
 *     announced `STATUS_CLIENT CIRCUIT_ESTABLISHED`.
 */
class TorManager(private val context: Context) {

    data class TorState(
        val running: Boolean = false,
        val starting: Boolean = false,
        val progress: Int = 0,
        val bootstrapped: Boolean = false,
        /** Actual SOCKSPort once Tor reports it (null until known). */
        val socksPort: Int? = null,
        /** True when the active config is the bundled obfs4 bridge set. */
        val obfs4Active: Boolean = false,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(TorState())
    val state: StateFlow<TorState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private var receiver: BroadcastReceiver? = null
    private var service: TorService? = null
    private var bound = false

    val isRunning: Boolean get() = _state.value.running || _state.value.starting

    @Synchronized
    fun start() {
        if (isRunning) return
        _state.value = TorState(starting = true, obfs4Active = true)
        try {
            val lyrebird = File(context.applicationInfo.nativeLibraryDir, PT_BINARY)
            if (!lyrebridExists(lyrebird)) {
                fail("Pluggable transport binary missing (${lyrebird.name})")
                return
            }
            val bridges = context.assets.open("tor/bridges.txt")
                .bufferedReader().use { it.readText() }
            val torrc = TorrcBuilder.build(lyrebird.absolutePath, bridges)
            val torrcFile = TorService.getTorrc(context)
            torrcFile.parentFile?.mkdirs()
            torrcFile.writeText(torrc)
            Log.i(TAG, "torrc written (${TorrcBuilder.bridgeCount(torrc)} obfs4 bridges)")

            val statusReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == TorService.ACTION_ERROR) {
                        val msg = intent.getStringExtra(Intent.EXTRA_TEXT) ?: "Tor verify-config failed"
                        fail(msg)
                        return
                    }
                    when (intent?.getStringExtra(TorService.EXTRA_STATUS)) {
                        TorService.STATUS_ON -> {
                            val port = service?.socksPort ?: -1
                            _state.value = _state.value.copy(
                                starting = false,
                                running = true,
                                bootstrapped = true,
                                progress = 100,
                                socksPort = port.takeIf { it > 0 } ?: _state.value.socksPort,
                                error = null,
                            )
                            Log.i(TAG, "Tor circuit established (socks=$port)")
                        }
                        TorService.STATUS_OFF -> {
                            if (_state.value.starting && _state.value.error == null) {
                                fail("Tor stopped before bootstrap completed")
                            } else if (_state.value.running) {
                                _state.value = TorState()
                            }
                        }
                    }
                }
            }
            receiver = statusReceiver
            val filter = IntentFilter().apply {
                addAction(TorService.ACTION_STATUS)
                addAction(TorService.ACTION_ERROR)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(statusReceiver, filter)
            }

            val intent = Intent(context, TorService::class.java)
            context.startService(intent)
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    // A stop() may have raced the connection: never resurrect
                    // a stopped manager.
                    if (!isRunning) return
                    val local = binder as? TorService.LocalBinder ?: return
                    service = local.service
                    bound = true
                    beginPolling()
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    service = null
                    bound = false
                }
            }
            serviceConnection = conn
            if (!context.bindService(intent, conn, Context.BIND_AUTO_CREATE)) {
                fail("Could not bind TorService")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Tor start failed", e)
            fail(e.message ?: e.javaClass.simpleName)
        }
    }

    @Synchronized
    fun stop() {
        pollJob?.cancel(); pollJob = null
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
        if (bound) {
            serviceConnection?.let { runCatching { context.unbindService(it) } }
            bound = false
        }
        service = null
        runCatching { context.stopService(Intent(context, TorService::class.java)) }
        _state.value = TorState()
        Log.i(TAG, "Tor stopped")
    }

    /** Suspend until Tor bootstraps or [timeoutMs] elapses. Returns success. */
    suspend fun awaitBootstrap(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (_state.value.bootstrapped) return true
            if (_state.value.error != null) return false
            delay(500)
        }
        return _state.value.bootstrapped
    }

    private var serviceConnection: ServiceConnection? = null

    private fun lyrebirdExists(f: File): Boolean = f.exists()

    private fun beginPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                val svc = service ?: break
                val phase = runCatching { svc.getInfo("status/bootstrap-phase") }.getOrNull()
                if (phase != null) {
                    val progress = PROGRESS.find(groupValues = phase)?.toIntOrNull()
                    val socks = runCatching { svc.socksPort }.getOrNull() ?: -1
                    if (progress != null || socks > 0) {
                        _state.value = _state.value.copy(
                            progress = maxOf(_state.value.progress, progress ?: 0),
                            socksPort = socks.takeIf { it > 0 } ?: _state.value.socksPort,
                        )
                    }
                }
                if (_state.value.bootstrapped && _state.value.socksPort != null) break
                delay(750)
            }
        }
    }

    private fun fail(message: String) {
        Log.w(TAG, "Tor error: $message")
        _state.value = TorState(error = message)
        // Best-effort cleanup so a retry starts from a clean slate.
        stop()
        _state.value = TorState(error = message)
    }

    private object PROGRESS {
        fun find(groupValues: String): String? =
            Regex("PROGRESS=(\\d+)").find(groupValues)?.groupValues?.get(1)
    }

    companion object {
        private const val TAG = "TorManager"
        const val PT_BINARY = "liblyrebird.so"
    }
}
