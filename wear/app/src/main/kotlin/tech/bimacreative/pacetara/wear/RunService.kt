package tech.bimacreative.pacetara.wear

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID

enum class RunStatus { IDLE, RUNNING, PAUSED }

/** Yang ditampilkan layar jam. Waktu aktif = [activeMs] + (sekarang − [resumedAtMs]) selama berlari. */
data class RunUi(
    val status: RunStatus = RunStatus.IDLE,
    val distanceM: Double = 0.0,
    val activeMs: Long = 0,
    val resumedAtMs: Long? = null,
    val heartRate: Int? = null,
) {
    fun activeNow(now: Long) = activeMs + (resumedAtMs?.let { now - it } ?: 0)
}

/** Izin detak jantung: Wear OS 6 (API 36) memakai izin Health Connect, versi sebelumnya BODY_SENSORS. */
val heartRatePermission: String =
    if (Build.VERSION.SDK_INT >= 36) "android.permission.health.READ_HEART_RATE" else Manifest.permission.BODY_SENSORS

/**
 * Perekam lari di jam: foreground service (tetap jalan saat layar mati) dengan GPS (fused location: GPS jam,
 * atau lokasi HP jika jam tidak punya GPS) dan sensor detak jantung. Detak jantung hanya ditampilkan, tidak
 * dikirim. Titik lokasi tidak pernah di-log.
 */
class RunService : Service(), SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val location by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private var track: RunTrack? = null
    private var clientRunId = ""
    private var phoneNodes: List<String> = emptyList()
    private var phoneNodesAtMs = 0L

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val t = track ?: return
            if (_state.value.status != RunStatus.RUNNING) return
            val nowNs = SystemClock.elapsedRealtimeNanos()
            for (l in result.locations) {
                // Lokasi lama (cache fused location dari tempat lain) ditolak: jika diterima sebagai titik pertama,
                // semua titik sesudahnya terlihat sebagai lompatan dan ikut ditolak filter kecepatan.
                if (nowNs - l.elapsedRealtimeNanos > MAX_FIX_AGE_NS) continue
                t.add(l.latitude, l.longitude, l.time, if (l.hasAltitude()) l.altitude else null, l.accuracy.toDouble())
            }
            _state.value = _state.value.copy(distanceM = t.distanceM)
            sendLive("running", t)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_SAVE -> finish(save = true)
            ACTION_DISCARD -> finish(save = false)
        }
        if (track == null && intent?.action != ACTION_SAVE) stopSelf()
        return START_NOT_STICKY
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    // Izin lokasi diperiksa di awal fungsi (granted); lint tidak bisa melihat lewat fungsi pembantu.
    @SuppressLint("MissingPermission")
    private fun start() {
        if (track != null || !granted(Manifest.permission.ACCESS_FINE_LOCATION)) return
        val now = System.currentTimeMillis()
        clientRunId = UUID.randomUUID().toString()
        track = RunTrack(now)
        val hr = granted(heartRatePermission)
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (hr && Build.VERSION.SDK_INT >= 34) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2_000).setMinUpdateDistanceMeters(5f).build()
        try {
            location.requestLocationUpdates(req, callback, Looper.getMainLooper())
        } catch (_: SecurityException) {
            finish(save = false)
            return
        }
        if (hr) sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        _state.value = RunUi(status = RunStatus.RUNNING, resumedAtMs = now)
    }

    private fun pause() {
        val s = _state.value
        if (s.status != RunStatus.RUNNING) return
        track?.newSegment()
        _state.value = s.copy(status = RunStatus.PAUSED, activeMs = s.activeNow(System.currentTimeMillis()), resumedAtMs = null)
        track?.let { sendLive("paused", it) }
    }

    private fun resume() {
        val s = _state.value
        if (s.status != RunStatus.PAUSED) return
        _state.value = s.copy(status = RunStatus.RUNNING, resumedAtMs = System.currentTimeMillis())
        track?.let { sendLive("running", it) }
    }

    /** Pesan langsung ke HP yang tersambung (lihat liveJson). Gagal kirim diabaikan: hanya tampilan. */
    private fun sendLive(status: String, t: RunTrack) {
        val s = _state.value
        val json = liveJson(status, t.startedAtMs, s.activeNow(System.currentTimeMillis()), t.distanceM, s.heartRate, t.lastPoint)
        scope.launch { runCatching { sendToPhones(json) } }
    }

    private suspend fun sendToPhones(json: String) {
        val now = System.currentTimeMillis()
        // Daftar HP tersambung di-cache 30 detik agar tidak ditanyakan setiap 2 detik.
        if (now - phoneNodesAtMs > 30_000) {
            phoneNodes = Wearable.getNodeClient(this).connectedNodes.await().map { it.id }
            phoneNodesAtMs = now
        }
        val bytes = json.toByteArray()
        for (id in phoneNodes) Wearable.getMessageClient(this).sendMessage(id, LIVE_PATH, bytes).await()
    }

    private fun finish(save: Boolean) {
        val t = track ?: return
        track = null
        location.removeLocationUpdates(callback)
        sensors.unregisterListener(this)
        _state.value = RunUi()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        val stopped = liveJson("stopped", t.startedAtMs, 0, 0.0, null, null)
        val json = if (save && t.pointCount >= 2) t.toJson(clientRunId, System.currentTimeMillis()) else null
        scope.launch {
            try {
                runCatching { sendToPhones(stopped) }
                if (json != null) RunSync.push(this@RunService, RunSync.save(this@RunService, clientRunId, json))
            } catch (_: Exception) {
                // Tetap di files/pending; dikirim ulang saat aplikasi dibuka.
            } finally {
                withContext(Dispatchers.Main) { stopSelf() }
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val bpm = event.values.firstOrNull()?.toInt() ?: return
        if (bpm > 0) _state.value = _state.value.copy(heartRate = bpm)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun notification(): android.app.Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Rekam lari", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_run)
            .setContentTitle("PaceTara")
            .setContentText("Sedang merekam lari")
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setOngoing(true)
            .setContentIntent(open)
        // Ongoing Activity: ikon lari tetap tampil di watch face selama merekam.
        OngoingActivity.Builder(this, NOTIFICATION_ID, builder)
            .setStaticIcon(R.drawable.ic_run)
            .setTouchIntent(open)
            .setStatus(Status.Builder().addTemplate("Sedang lari").build())
            .build()
            .apply(this)
        return builder.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "run"
        private const val NOTIFICATION_ID = 1
        private const val MAX_FIX_AGE_NS = 10_000_000_000L
        private const val LIVE_PATH = "/pacetara/live"
        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val ACTION_SAVE = "save"
        const val ACTION_DISCARD = "discard"

        private val _state = MutableStateFlow(RunUi())
        val state: StateFlow<RunUi> = _state

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, RunService::class.java).setAction(action)
            if (action == ACTION_START) ContextCompat.startForegroundService(ctx, i) else ctx.startService(i)
        }
    }
}
