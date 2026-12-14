import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'track.dart';

enum WatchRunStatus { running, paused }

/// Lari yang sedang direkam aplikasi jam Wear OS, disusun dari pesan `/pacetara/live` (tiap ±2 detik).
/// Hanya di memori HP selama tab Lari terbuka: tidak disimpan dan tidak dikirim ke server. Lari selesai
/// tetap masuk lewat jalur biasa (DataItem → antrean upload).
class WatchLive {
  const WatchLive({
    required this.startedAtMs,
    required this.status,
    required this.activeSeconds,
    required this.distanceM,
    required this.heartRate,
    required this.segments,
  });

  /// Pengenal lari (waktu mulai di jam); pesan dari lari lain memulai rute baru.
  final int startedAtMs;
  final WatchRunStatus status;
  final int activeSeconds;
  final double distanceM;
  final int? heartRate;

  /// Rute yang diterima sejak tab Lari dibuka (titik sebelumnya tidak dikirim ulang).
  final List<List<TrackPoint>> segments;

  TrackPoint? get last {
    for (final s in segments.reversed) {
      if (s.isNotEmpty) return s.last;
    }
    return null;
  }
}

/// Menerapkan satu pesan dari jam. Null = tidak ada lari di jam (selesai/dibuang). Pesan tidak dikenali
/// diabaikan (keadaan sebelumnya dipertahankan).
WatchLive? applyWatchMessage(WatchLive? prev, Map<String, dynamic> j) {
  if (j['v'] != 1) return prev;
  final s = j['s'];
  if (s == 'stopped') return null;
  final status = switch (s) { 'running' => WatchRunStatus.running, 'paused' => WatchRunStatus.paused, _ => null };
  final started = j['t'];
  final active = j['a'];
  final dist = j['d'];
  if (status == null || started is! int || active is! num || dist is! num) return prev;

  final same = prev != null && prev.startedAtMs == started;
  final segments = same ? [for (final seg in prev.segments) [...seg]] : <List<TrackPoint>>[[]];
  // Lanjut setelah jeda: segmen baru, seperti rekaman di jam (jarak selama jeda tidak digambar).
  if (same && prev.status == WatchRunStatus.paused && status == WatchRunStatus.running && segments.last.isNotEmpty) {
    segments.add([]);
  }
  final lat = j['lat'];
  final lng = j['lng'];
  if (lat is num && lng is num && lat.abs() <= 90 && lng.abs() <= 180) {
    final p = TrackPoint(lat.toDouble(), lng.toDouble(), active / 1000, null);
    final seg = segments.last;
    if (seg.isEmpty || seg.last.lat != p.lat || seg.last.lng != p.lng) seg.add(p);
  }
  final hr = j['hr'];
  return WatchLive(
    startedAtMs: started,
    status: status,
    activeSeconds: active ~/ 1000,
    distanceM: dist.toDouble(),
    heartRate: hr is int && hr > 0 ? hr : null,
    segments: segments,
  );
}

/// Pesan dari jam, diteruskan MainActivity (MessageClient) hanya selama ada yang mendengarkan.
/// Provider terpisah agar tes bisa menggantinya (tanpa platform channel).
final watchMessagesProvider = Provider<Stream<Object?>>((ref) => const EventChannel('pacetara/wear_live').receiveBroadcastStream());

class WatchLiveController extends Notifier<WatchLive?> {
  @override
  WatchLive? build() {
    final sub = ref.watch(watchMessagesProvider).listen(
      (raw) {
        if (raw is! String) return;
        try {
          final j = jsonDecode(raw);
          if (j is Map<String, dynamic>) state = applyWatchMessage(state, j);
        } catch (_) {
          // pesan rusak diabaikan
        }
      },
      onError: (_) {},
    );
    ref.onDispose(sub.cancel);
    return null;
  }
}

/// autoDispose: pendengar dilepas saat tab Lari ditutup.
final watchLiveProvider = NotifierProvider.autoDispose<WatchLiveController, WatchLive?>(WatchLiveController.new);
