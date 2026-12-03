import 'package:flutter_test/flutter_test.dart';
import 'package:turnback/services/db_service.dart';

/// The HUD, dashboard and history all use DbService.trackDistanceKm, and the native services
/// use the same thresholds, so these rules define the distance the user sees everywhere.
void main() {
  Map<String, dynamic> pt(double lat, double lng, {double? speed}) =>
      {'lat': lat, 'lng': lng, if (speed != null) 'speed': speed};

  group('countsTowardDistance', () {
    test('moving steps count', () {
      expect(DbService.countsTowardDistance(3.0, 0.010), isTrue);
    });

    test('steps at resting speed are drift', () {
      expect(DbService.countsTowardDistance(0.1, 0.010), isFalse);
      expect(DbService.countsTowardDistance(0.2, 0.010), isFalse);
    });

    test('sub-half-metre steps are jitter', () {
      expect(DbService.countsTowardDistance(3.0, 0.0004), isFalse);
    });

    test('rows without speed are judged on step length only', () {
      expect(DbService.countsTowardDistance(null, 0.010), isTrue);
    });
  });

  group('trackDistanceKm', () {
    test('ignores drift while standing still', () {
      // ~111 m moving, then three ~11 m jitter steps at 0.05 m/s.
      final points = [
        pt(10.0000, 20, speed: 3.0),
        pt(10.0010, 20, speed: 3.0),
        pt(10.0011, 20, speed: 0.05),
        pt(10.0010, 20, speed: 0.05),
        pt(10.0011, 20, speed: 0.05),
      ];
      expect(DbService.trackDistanceKm(points), closeTo(0.1112, 0.001));
    });

    test('counts every step for rows without speed', () {
      final points = [pt(10.000, 20), pt(10.001, 20), pt(10.002, 20)];
      expect(DbService.trackDistanceKm(points), closeTo(0.2224, 0.001));
    });
  });

  group('nativeDistanceKm', () {
    test('reads distanceM from a telemetry event', () {
      expect(DbService.nativeDistanceKm({'distanceM': 1500.0}), 1.5);
    });

    test('is null when the platform does not send it', () {
      expect(DbService.nativeDistanceKm({'lat': 1.0}), isNull);
      expect(DbService.nativeDistanceKm(null), isNull);
    });
  });
}
