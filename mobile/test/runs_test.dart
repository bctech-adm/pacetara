import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:pacetara/features/runs/recorder.dart';
import 'package:pacetara/features/runs/runner_character.dart';
import 'package:pacetara/features/runs/runs_repository.dart';
import 'package:pacetara/features/runs/track.dart';
import 'package:pacetara/features/runs/watch_live.dart';

const _degPerM = 1 / 111195;

/// Rute lurus ke utara: titik tiap [step] meter, pace [pace] detik/km.
List<GpsFix> straight(DateTime start, {double meters = 5000, double step = 10, double pace = 360, double lat0 = -6.9}) => [
      for (var d = 0.0; d <= meters; d += step)
        GpsFix(lat: lat0 + d * _degPerM, lng: 107.6, time: start.add(Duration(milliseconds: (d / 1000 * pace * 1000).round())), altitude: 700),
    ];

class MemoryDrafts implements DraftStore {
  Map<String, dynamic>? saved;
  int saves = 0;
  @override
  Future<void> save(RecorderState s) async {
    saves++;
    final t = s.track!;
    saved = {
      'clientRunId': s.clientRunId,
      'startedAt': t.startedAt.toUtc().toIso8601String(),
      'activeSeconds': s.activeSeconds,
      'segments': t.segmentsJson(),
      'finished': s.status == RecorderStatus.finished,
      'endedAt': s.endedAt?.toUtc().toIso8601String(),
    };
  }

  @override
  Future<Map<String, dynamic>?> load() async => saved;
  @override
  Future<void> clear() async => saved = null;
}

void main() {
  final start = DateTime.utc(2026, 11, 10, 6);

  group('Track', () {
    test('lari 5 km terhitung 5 km dengan pace 6:00/km', () {
      final t = Track(startedAt: start);
      for (final f in straight(start)) {
        t.add(f);
      }
      expect(t.distanceM, closeTo(5000, 10));
      expect(t.movingSeconds, closeTo(1800, 1));
      expect(t.avgPaceSPerKm, closeTo(360, 2));
      expect(formatPaceS(t.avgPaceSPerKm), '6:00');
      expect(t.currentPaceSPerKm, closeTo(360, 5));
    });

    test('titik dengan akurasi buruk dan lompatan GPS diabaikan', () {
      final t = Track(startedAt: start);
      final pts = straight(start, meters: 1000);
      for (var i = 0; i < pts.length; i++) {
        t.add(pts[i]);
        if (i == 30) {
          expect(t.add(GpsFix(lat: -6.0, lng: 107.6, time: pts[i].time.add(const Duration(seconds: 1)))), isFalse); // lompat ~100 km
          expect(t.add(GpsFix(lat: pts[i].lat, lng: pts[i].lng, time: pts[i].time.add(const Duration(seconds: 1)), accuracy: 80)), isFalse);
        }
      }
      expect(t.distanceM, closeTo(1000, 5));
    });

    test('jeda: jarak antar-segmen tidak dihitung', () {
      final t = Track(startedAt: start);
      for (final f in straight(start, meters: 1000)) {
        t.add(f);
      }
      t.newSegment();
      final later = start.add(const Duration(hours: 1));
      for (final f in straight(later, meters: 1000, lat0: -6.89)) {
        t.add(f);
      }
      expect(t.distanceM, closeTo(2000, 10));
      expect(t.segments, hasLength(2));
    });

    test('pulih dari draf menghasilkan statistik yang sama', () {
      final t = Track(startedAt: start);
      for (final f in straight(start, meters: 3000)) {
        t.add(f);
      }
      final restored = Track.restore(start, t.segmentsJson());
      expect(restored.distanceM, closeTo(t.distanceM, 1));
      expect(restored.pointCount, t.pointCount);
    });
  });

  group('Recorder', () {
    late StreamController<GpsFix> gps;
    late MemoryDrafts drafts;
    late ProviderContainer container;

    setUp(() {
      gps = StreamController<GpsFix>.broadcast();
      drafts = MemoryDrafts();
      container = ProviderContainer(overrides: [
        gpsSourceProvider.overrideWithValue(() => gps.stream),
        draftStoreProvider.overrideWithValue(drafts),
      ]);
    });
    tearDown(() async {
      container.dispose();
      await gps.close();
    });

    Future<void> feed(List<GpsFix> fixes) async {
      for (final f in fixes) {
        gps.add(f);
      }
      await Future<void>.delayed(Duration.zero);
    }

    test('rekam 5 km dengan jeda: titik saat jeda diabaikan, draf tersimpan berkala', () async {
      final rec = container.read(recorderProvider.notifier);
      await rec.start(now: start, clientRunId: '11111111-1111-4111-8111-111111111111');
      final first = straight(start, meters: 2500);
      await feed(first);
      rec.pause();
      // Saat jeda, pelari berjalan 500 m: tidak boleh terhitung.
      await feed(straight(start.add(const Duration(minutes: 16)), meters: 500, lat0: -6.9 + 2500 * _degPerM));
      rec.resume();
      final resumeAt = start.add(const Duration(minutes: 20));
      await feed(straight(resumeAt, meters: 2500, lat0: -6.9 + 3000 * _degPerM));
      await rec.finish(now: start.add(const Duration(minutes: 40)));

      final s = container.read(recorderProvider);
      expect(s.status, RecorderStatus.finished);
      expect(s.track!.distanceM, closeTo(5000, 15));
      expect(s.track!.segments, hasLength(2));
      expect(drafts.saves, greaterThan(10)); // ditulis tiap 10 titik → aman jika aplikasi dimatikan
      expect(drafts.saved!['finished'], isTrue);

      // Draf bisa dipulihkan ke perekam baru dengan jarak yang sama.
      final other = ProviderContainer(overrides: [
        gpsSourceProvider.overrideWithValue(() => const Stream<GpsFix>.empty()),
        draftStoreProvider.overrideWithValue(drafts),
      ]);
      await other.read(recorderProvider.notifier).restore(drafts.saved!);
      expect(other.read(recorderProvider).track!.distanceM, closeTo(5000, 15));
      expect(other.read(recorderProvider).clientRunId, '11111111-1111-4111-8111-111111111111');
      other.dispose();
    });

    test('reset membuang rekaman dan draf', () async {
      final rec = container.read(recorderProvider.notifier);
      await rec.start(now: start);
      await feed(straight(start, meters: 200));
      await rec.reset();
      expect(container.read(recorderProvider).status, RecorderStatus.idle);
      expect(drafts.saved, isNull);
    });
  });

  group('arah karakter', () {
    test('bearing: utara 0°, timur 90°', () {
      expect(bearing(0, 0, 1, 0), closeTo(0, 0.01));
      expect(bearing(0, 0, 0, 1), closeTo(90, 0.01));
      expect(bearing(0, 0, -1, 0), closeTo(180, 0.01));
    });

    test('heading dari track mengabaikan derau < 15 m', () {
      final t = Track(startedAt: start);
      for (final f in straight(start, meters: 100)) {
        t.add(f);
      }
      expect(headingFromTrack(t.segments.last), closeTo(0, 1));
      expect(headingFromTrack(t.segments.last.sublist(0, 1)), isNull);
    });

    test('semua karakter punya id unik', () {
      expect(runnerCharacters.map((c) => c.id).toSet(), hasLength(runnerCharacters.length));
    });

    testWidgets('penanda karakter tergambar, berputar, dan berayun saat bergerak', (tester) async {
      for (final c in runnerCharacters) {
        await tester.pumpWidget(Center(child: RunnerMarker(character: c, heading: 90, moving: true)));
        await tester.pump(const Duration(milliseconds: 700));
        expect(tester.takeException(), isNull);
      }
      expect(find.byType(AnimatedRotation), findsOneWidget);
      await tester.pumpWidget(const SizedBox()); // timer ayunan dibatalkan saat dibuang
    });
  });

  test('format', () {
    expect(formatDuration(65), '01:05');
    expect(formatDuration(3725), '1:02:05');
    expect(formatDistanceKm(5012), '5.01');
    expect(formatPaceS(null), '--:--');
  });

  test('judul bawaan menurut jam', () {
    expect(defaultRunTitle(DateTime(2026, 1, 1, 5, 30)), 'Lari pagi');
    expect(defaultRunTitle(DateTime(2026, 1, 1, 16)), 'Lari sore');
    expect(defaultRunTitle(DateTime(2026, 1, 1, 20)), 'Lari malam');
  });

  test('parseRoute dan RunDetail.fromJson', () {
    final d = RunDetail.fromJson({
      'id': 'r1',
      'title': 'Lari pagi',
      'visibility': 'community',
      'startedAt': '2026-11-10T06:00:00Z',
      'distanceM': 5000,
      'movingTimeS': 1800,
      'avgPaceSPerKm': 360,
      'isOwner': true,
      'route': [
        [
          [-6.9, 107.6, 0, 700],
          [-6.8999, 107.6, 4, null],
        ],
      ],
      'publicRoute': <dynamic>[],
      'photos': [
        {'id': 'p1', 'url': '/v1/runs/r1/photos/p1'},
      ],
    });
    expect(d.route.single, hasLength(2));
    expect(d.route.single.first.$1, -6.9);
    expect(d.publicRoute, isEmpty);
    expect(d.photoIds, ['p1']);
    expect(d.summary.visibility, RunVisibility.community);
  });

  group('wearRunBody (lari dari jam Wear OS)', () {
    Map<String, dynamic> wear() => {
          'v': 1,
          'clientRunId': '3f2b8c1e-9a4d-4c2b-8e1f-0a1b2c3d4e5f',
          'startedAt': '2026-12-14T23:30:00.000Z',
          'endedAt': '2026-12-15T00:05:12.400Z',
          'segments': [
            [
              [-6.9, 107.6, 0.0, 700.0],
              [-6.8999, 107.6, 4.0, null],
            ],
          ],
        };

    test('menjadi body POST /v1/runs dengan judul dan visibilitas bawaan', () {
      final b = wearRunBody(wear())!;
      expect(b['clientRunId'], '3f2b8c1e-9a4d-4c2b-8e1f-0a1b2c3d4e5f');
      expect(b['title'], defaultRunTitle(DateTime.parse('2026-12-14T23:30:00.000Z').toLocal()));
      expect(b['notes'], '');
      expect(b['visibility'], 'community');
      expect(b['startedAt'], '2026-12-14T23:30:00.000Z');
      expect(b['endedAt'], '2026-12-15T00:05:12.400Z');
      expect((b['segments'] as List).single, hasLength(2));
    });

    test('berkas tidak dikenali ditolak', () {
      expect(wearRunBody({...wear(), 'v': 2}), isNull);
      expect(wearRunBody({...wear(), 'clientRunId': '../../etc'}), isNull);
      expect(wearRunBody({...wear(), 'startedAt': 'kemarin'}), isNull);
      expect(wearRunBody({...wear(), 'segments': 'x'}), isNull);
      expect(wearRunBody(<String, dynamic>{}), isNull);
    });
  });

  group('applyWatchMessage (lari langsung dari jam)', () {
    Map<String, dynamic> msg(String s, {int a = 0, double d = 0, double? lat, int? hr, int t = 1765000000000}) => {
          'v': 1,
          's': s,
          't': t,
          'a': a,
          'd': d,
          'hr': ?hr,
          if (lat != null) 'lat': lat,
          if (lat != null) 'lng': 107.6,
        };

    test('menyusun rute, jeda memulai segmen baru, stopped mengosongkan', () {
      var w = applyWatchMessage(null, msg('running', a: 2000, d: 0, lat: -6.9, hr: 140))!;
      expect(w.status, WatchRunStatus.running);
      expect(w.heartRate, 140);
      w = applyWatchMessage(w, msg('running', a: 4000, d: 10, lat: -6.8999))!;
      w = applyWatchMessage(w, msg('paused', a: 5000, d: 10))!;
      expect(w.status, WatchRunStatus.paused);
      expect(w.segments.single, hasLength(2));
      w = applyWatchMessage(w, msg('running', a: 7000, d: 20, lat: -6.8998))!;
      expect(w.segments, hasLength(2));
      expect(w.last!.lat, -6.8998);
      expect(w.activeSeconds, 7);
      expect(w.distanceM, 20);
      expect(applyWatchMessage(w, msg('stopped')), isNull);
    });

    test('lari baru di jam memulai rute baru; pesan tak dikenal diabaikan', () {
      final w = applyWatchMessage(null, msg('running', lat: -6.9))!;
      final other = applyWatchMessage(w, msg('running', lat: -6.8, t: 1765000999000))!;
      expect(other.segments.single.single.lat, -6.8);
      expect(applyWatchMessage(w, {...msg('running'), 'v': 2}), same(w));
      expect(applyWatchMessage(w, {...msg('running'), 't': 'x'}), same(w));
      expect(applyWatchMessage(w, {...msg('running'), 's': 'lompat'}), same(w));
      expect(applyWatchMessage(null, {...msg('running', lat: 200)})!.last, isNull);
    });
  });
}
