import 'dart:math';

import 'package:flutter_test/flutter_test.dart';
import 'package:turnback/services/return_path.dart';

void main() {
  // Straight outbound leg north: 0.001° of latitude ≈ 111.2 m, 10 steps ≈ 1.112 km.
  final outbound = List.generate(11, (i) => Point<double>(10.0 + i * 0.001, 20.0));

  test('remaining equals the outbound length at the turnaround', () {
    final path = ReturnPath.fromTrack(outbound, 10);
    expect(path.outboundKm, closeTo(1.112, 0.002));
    expect(path.remainingKm(10.010, 20.0), closeTo(1.112, 0.002));
  });

  test('remaining shrinks while heading back and reaches zero at the start', () {
    final path = ReturnPath.fromTrack(outbound, 10);
    final halfway = path.remainingKm(10.005, 20.0);
    final nearStart = path.remainingKm(10.001, 20.0);
    expect(halfway, closeTo(0.556, 0.002));
    expect(nearStart, lessThan(halfway));
    expect(path.remainingKm(10.000, 20.0), closeTo(0.0, 0.0001));
  });

  test('return-leg points after the turnaround are not part of the outbound match', () {
    // Track continues back south after index 10; only indices 0..10 are outbound.
    final track = [...outbound, ...List.generate(5, (i) => Point<double>(10.009 - i * 0.001, 20.0))];
    final path = ReturnPath.fromTrack(track, 10);
    expect(path.outboundKm, closeTo(1.112, 0.002));
  });

  test('empty track yields zero', () {
    final path = ReturnPath.fromTrack(const [], 0);
    expect(path.remainingKm(10, 20), 0.0);
  });
}
