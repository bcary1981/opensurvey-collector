// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import org.opensurvey.core.nmea.GnssState
import org.opensurvey.core.nmea.NmeaStreamParser
import org.opensurvey.platform.gnss.transport.BluetoothSppTransport
import org.opensurvey.platform.ntrip.NtripClient
import org.opensurvey.platform.ntrip.NtripConfig
import org.opensurvey.platform.ntrip.NtripState
import org.opensurvey.platform.ntrip.NtripStats
import java.io.File

/**
 * Foreground service that owns the receiver link for the whole field session.
 *
 * Lives outside any Activity, so rotating the screen, switching apps or locking the phone
 * never interrupts a measurement. Restarted by Android after a crash (START_STICKY), it
 * reconnects to the last receiver on its own, and resumes NTRIP corrections if they were on.
 */
class GnssService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var manager: GnssConnectionManager? = null
    private var rawLogger: RawNmeaLogger? = null
    private var notifyJob: Job? = null
    private var ntrip: NtripClient? = null
    private val ntripStore by lazy { NtripSettingsStore(this) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_NTRIP_START, ACTION_NTRIP_STOP -> {
                if (manager == null) {
                    // No receiver session: nothing to correct. Don't linger as a background service;
                    // the saved "enabled" flag starts corrections with the next connection.
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (intent?.action == ACTION_NTRIP_START) startNtrip() else stopNtrip()
                return START_STICKY
            }
            ACTION_DISCONNECT -> {
                prefs().edit().remove(KEY_ADDRESS).apply()
                shutdown()
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val address = intent?.getStringExtra(EXTRA_ADDRESS)
                if (address == null) {
                    shutdown()
                    return START_NOT_STICKY
                }
                prefs().edit().putString(KEY_ADDRESS, address).apply()
                connect(address)
            }
            else -> {
                // Sticky restart after the process was killed: resume the last receiver.
                val address = prefs().getString(KEY_ADDRESS, null)
                if (address == null) {
                    shutdown()
                    return START_NOT_STICKY
                }
                connect(address)
            }
        }
        return START_STICKY
    }

    private fun connect(address: String) {
        if (!hasConnectPermission()) {
            Log.w(TAG, "BLUETOOTH_CONNECT not granted; cannot start the receiver link")
            shutdown()
            return
        }
        goForeground("Connecting to receiver…")

        stopNtrip()
        manager?.stop()
        rawLogger?.close()

        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            Log.e(TAG, "No Bluetooth adapter on this device")
            shutdown()
            return
        }
        val device = adapter.getRemoteDevice(address)
        val name = deviceName(device) ?: address

        val logDir = File(getExternalFilesDir(null) ?: filesDir, "rawlogs")
        val logger = RawNmeaLogger(logDir).also { rawLogger = it }
        val m = GnssConnectionManager(
            scope = scope,
            transportFactory = { BluetoothSppTransport(adapter, device, name) },
            rawLog = logger,
        )
        manager = m
        GnssHub.attach(m)
        m.start()
        observeForNotification(m)
        if (ntripStore.enabled) startNtrip()
    }

    /** Starts corrections with the saved caster settings. Needs a live receiver session. */
    private fun startNtrip() {
        val m = manager ?: return
        val config = ntripStore.load() ?: return
        if (config.mountpoint.isBlank()) return
        stopNtrip()
        val client = NtripClient(
            scope = scope,
            config = config,
            sendToReceiver = { bytes -> m.sendToReceiver(bytes) },
            latestGga = { m.latestGgaWithFix() },
        )
        ntrip = client
        GnssHub.attachNtrip(client)
        client.start()
    }

    private fun stopNtrip() {
        ntrip?.stop()
        ntrip = null
        GnssHub.detachNtrip()
    }

    private fun observeForNotification(m: GnssConnectionManager) {
        notifyJob?.cancel()
        notifyJob = combine(
            m.connection,
            m.gnss.map { it.fixQuality }.distinctUntilChanged(),
            GnssHub.ntripState,
        ) { conn, fix, corr ->
            val link = when (conn) {
                is ConnectionState.Connected -> "${conn.description} · ${fix.label}"
                is ConnectionState.Connecting -> "Connecting (attempt ${conn.attempt})…"
                is ConnectionState.Waiting -> "Link lost: ${conn.reason}. Retrying…"
                ConnectionState.Idle -> "Receiver disconnected"
            }
            val corrections = when (corr) {
                NtripState.Idle -> null
                is NtripState.Connecting -> "NTRIP connecting"
                is NtripState.Streaming -> if (corr.waitingForGga) "NTRIP waiting for position" else "NTRIP ${corr.mountpoint}"
                is NtripState.Waiting -> "NTRIP retrying"
                is NtripState.Stopped -> "NTRIP stopped"
            }
            if (corrections == null) link else "$link · $corrections"
        }.distinctUntilChanged()
            .onEach { text -> updateNotification(text) }
            .launchIn(scope)
    }

    private fun shutdown() {
        notifyJob?.cancel()
        stopNtrip()
        manager?.stop()
        manager = null
        GnssHub.detach()
        rawLogger?.close()
        rawLogger = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopNtrip()
        manager?.stop()
        GnssHub.detach()
        rawLogger?.close()
        scope.cancel()
        super.onDestroy()
    }

    // --- Notification -------------------------------------------------------------------

    private fun goForeground(text: String) {
        ensureChannel()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), type)
    }

    @SuppressLint("MissingPermission") // checked in canNotify()
    private fun updateNotification(text: String) {
        if (canNotify()) NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val content = launch?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, GnssService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("GNSS receiver")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(content)
            .addAction(0, "Disconnect", stop)
            .build()
    }

    private fun ensureChannel() {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("Receiver connection")
                .setDescription("Shows the GNSS receiver link while a session is running")
                .build(),
        )
    }

    private fun canNotify(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // only called after hasConnectPermission()
    private fun deviceName(device: android.bluetooth.BluetoothDevice): String? =
        runCatching { device.name }.getOrNull()

    private fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "GnssService"
        private const val CHANNEL_ID = "gnss_link"
        private const val NOTIFICATION_ID = 1001
        private const val PREFS = "gnss_service"
        private const val KEY_ADDRESS = "last_receiver_address"
        const val ACTION_CONNECT = "org.opensurvey.gnss.CONNECT"
        const val ACTION_DISCONNECT = "org.opensurvey.gnss.DISCONNECT"
        const val ACTION_NTRIP_START = "org.opensurvey.gnss.NTRIP_START"
        const val ACTION_NTRIP_STOP = "org.opensurvey.gnss.NTRIP_STOP"
        const val EXTRA_ADDRESS = "address"
    }
}

/**
 * Process-wide access point to the live receiver session, so screens and workflows can
 * collect state without binding to the service.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object GnssHub {
    private val _manager = MutableStateFlow<GnssConnectionManager?>(null)
    val manager: StateFlow<GnssConnectionManager?> = _manager.asStateFlow()

    val connection: Flow<ConnectionState> =
        _manager.flatMapLatest { it?.connection ?: flowOf(ConnectionState.Idle) }
    val gnss: Flow<GnssState> =
        _manager.flatMapLatest { it?.gnss ?: flowOf(GnssState()) }
    val stats: Flow<NmeaStreamParser.Stats> =
        _manager.flatMapLatest { it?.stats ?: flowOf(NmeaStreamParser.Stats(0, 0, 0, 0, 0)) }

    internal fun attach(m: GnssConnectionManager) { _manager.value = m }
    internal fun detach() { _manager.value = null }

    private val _ntrip = MutableStateFlow<NtripClient?>(null)
    val ntripState: Flow<NtripState> = _ntrip.flatMapLatest { it?.state ?: flowOf(NtripState.Idle) }
    val ntripStats: Flow<NtripStats> = _ntrip.flatMapLatest { it?.stats ?: flowOf(NtripStats()) }

    internal fun attachNtrip(c: NtripClient) { _ntrip.value = c }
    internal fun detachNtrip() { _ntrip.value = null }

    fun savedNtripConfig(context: Context): NtripConfig? = NtripSettingsStore(context).load()

    /** Saves [config] and starts corrections. They resume automatically after restarts until stopped. */
    fun startCorrections(context: Context, config: NtripConfig) {
        val store = NtripSettingsStore(context)
        store.save(config)
        store.enabled = true
        context.startService(Intent(context, GnssService::class.java).setAction(GnssService.ACTION_NTRIP_START))
    }

    fun stopCorrections(context: Context) {
        NtripSettingsStore(context).enabled = false
        context.startService(Intent(context, GnssService::class.java).setAction(GnssService.ACTION_NTRIP_STOP))
    }

    /**
     * Starts the session. Returns false (and starts nothing) without BLUETOOTH_CONNECT:
     * a foreground service that can't call startForeground() in time crashes the app.
     */
    fun connect(context: Context, address: String): Boolean {
        if (!hasConnectPermission(context)) return false
        val intent = Intent(context, GnssService::class.java)
            .setAction(GnssService.ACTION_CONNECT)
            .putExtra(GnssService.EXTRA_ADDRESS, address)
        ContextCompat.startForegroundService(context, intent)
        return true
    }

    fun hasConnectPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun disconnect(context: Context) {
        context.startService(Intent(context, GnssService::class.java).setAction(GnssService.ACTION_DISCONNECT))
    }
}
