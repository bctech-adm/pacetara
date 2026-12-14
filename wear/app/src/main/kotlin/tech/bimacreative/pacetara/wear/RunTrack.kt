package tech.bimacreative.pacetara.wear

import java.time.Instant
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Batas penyaringan, sama dengan aplikasi HP (mobile/lib/features/runs/track.dart) dan server. */
const val MAX_SPEED_MPS = 12.5
const val MAX_ACCURACY_M = 25.0

/** Titik rute: detik sejak mulai rekam. Dikirim sebagai [lat, lng, t, alt|null]. */
data class TrackPoint(val lat: Double, val lng: Double, val t: Double, val alt: Double?)

/** Jarak permukaan bumi (meter), rumus sama dengan HP dan server. */
fun haversine(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    fun rad(d: Double) = d * Math.PI / 180
    val dLat = rad(lat2 - lat1)
    val dLng = rad(lng2 - lng1)
    val h = sin(dLat / 2) * sin(dLat / 2) + cos(rad(lat1)) * cos(rad(lat2)) * sin(dLng / 2) * sin(dLng / 2)
    return 2 * 6371008.8 * atan2(sqrt(h), sqrt(1 - h))
}

/**
 * Rekaman lari di jam: segmen-segmen yang dipisah jeda. Murni logika (tanpa GPS) agar bisa diuji.
 * Formatnya sama dengan Track.segmentsJson di HP, sehingga HP cukup meneruskannya ke POST /v1/runs.
 */
class RunTrack(val startedAtMs: Long) {
    val segments: MutableList<MutableList<TrackPoint>> = mutableListOf(mutableListOf())
    var distanceM = 0.0
        private set

    val pointCount get() = segments.sumOf { it.size }

    /** Menambah titik; false jika ditolak (akurasi buruk, waktu mundur, atau lompatan). */
    fun add(lat: Double, lng: Double, timeMs: Long, alt: Double?, accuracyM: Double): Boolean {
        if (accuracyM > MAX_ACCURACY_M) return false
        val t = (timeMs - startedAtMs) / 1000.0
        if (t < 0) return false
        val current = segments.last()
        val prev = current.lastOrNull()
        if (prev != null) {
            val dt = t - prev.t
            if (dt <= 0) return false
            val d = haversine(prev.lat, prev.lng, lat, lng)
            if (d / dt > MAX_SPEED_MPS) return false
            distanceM += d
        }
        current.add(TrackPoint(lat, lng, t, alt))
        return true
    }

    val lastPoint: TrackPoint? get() = segments.lastOrNull { it.isNotEmpty() }?.last()

    /** Segmen baru setelah jeda (jarak antar-segmen tidak dihitung). */
    fun newSegment() {
        if (segments.last().isNotEmpty()) segments.add(mutableListOf())
    }

    /** Berkas yang dikirim ke HP (versi 1). */
    fun toJson(clientRunId: String, endedAtMs: Long): String {
        val segs = segments.filter { it.isNotEmpty() }.joinToString(",", "[", "]") { seg ->
            seg.joinToString(",", "[", "]") { p ->
                val alt = p.alt?.let { String.format(Locale.US, "%.1f", it) } ?: "null"
                String.format(Locale.US, "[%.6f,%.6f,%.1f,%s]", p.lat, p.lng, p.t, alt)
            }
        }
        return """{"v":1,"clientRunId":"$clientRunId","startedAt":"${Instant.ofEpochMilli(startedAtMs)}",""" +
            """"endedAt":"${Instant.ofEpochMilli(endedAtMs)}","segments":$segs}"""
    }
}

/**
 * Pesan langsung ke HP selama merekam (`/pacetara/live`, versi 1): status, waktu aktif, jarak, detak jantung,
 * dan titik terakhir. HP hanya menampilkannya di tab Lari; tidak disimpan dan tidak dikirim ke server.
 */
fun liveJson(status: String, startedAtMs: Long, activeMs: Long, distanceM: Double, heartRate: Int?, point: TrackPoint?): String {
    val sb = StringBuilder()
    sb.append(String.format(Locale.US, """{"v":1,"s":"%s","t":%d,"a":%d,"d":%.1f""", status, startedAtMs, activeMs, distanceM))
    if (heartRate != null) sb.append(""","hr":""").append(heartRate)
    if (point != null) sb.append(String.format(Locale.US, ""","lat":%.6f,"lng":%.6f""", point.lat, point.lng))
    return sb.append('}').toString()
}
