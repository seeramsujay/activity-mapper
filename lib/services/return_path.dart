import 'dart:math';

import 'db_service.dart';

/// Distance still to cover on the return leg of an out-and-back route.
///
/// The outbound track is `track[0..turnIndex]` (x = latitude, y = longitude). The user's
/// position is projected onto the nearest outbound segment, and the remaining distance is the
/// outbound length from the start to that projected point plus the gap from the user to it.
/// As the user heads home the value shrinks to zero at the start line.
class ReturnPath {
  static const double _metersPerDegree = 111320.0;

  final List<Point<double>> _outbound;
  final List<double> _cumulativeKm;

  ReturnPath._(this._outbound, this._cumulativeKm);

  /// Builds the matcher from the recorded track up to (and including) the turnaround point.
  factory ReturnPath.fromTrack(List<Point<double>> track, int turnIndex) {
    if (track.isEmpty) return ReturnPath._(const [], const []);
    final end = turnIndex.clamp(0, track.length - 1);
    final outbound = track.sublist(0, end + 1);
    final cumulative = <double>[];
    double total = 0.0;
    for (int i = 0; i < outbound.length; i++) {
      if (i > 0) {
        total += DbService.calculateDistanceKm(
            outbound[i - 1].x, outbound[i - 1].y, outbound[i].x, outbound[i].y);
      }
      cumulative.add(total);
    }
    return ReturnPath._(outbound, cumulative);
  }

  /// Outbound length (km) from the start to the turnaround point.
  double get outboundKm => _cumulativeKm.isEmpty ? 0.0 : _cumulativeKm.last;

  /// Remaining return distance (km) from the position ([lat], [lng]) back to the start.
  double remainingKm(double lat, double lng) {
    if (_outbound.isEmpty) return 0.0;
    if (_outbound.length == 1) {
      return DbService.calculateDistanceKm(lat, lng, _outbound.first.x, _outbound.first.y);
    }

    double bestGapKm = double.infinity;
    double bestAlongKm = 0.0;
    for (int i = 1; i < _outbound.length; i++) {
      final a = _outbound[i - 1];
      final b = _outbound[i];
      // Project onto segment a->b in a local equirectangular frame (metres), accurate for the
      // few-metre to few-hundred-metre segments a GPS track is made of.
      final cosLat = cos(a.x * pi / 180.0);
      final bx = (b.y - a.y) * cosLat * _metersPerDegree;
      final by = (b.x - a.x) * _metersPerDegree;
      final px = (lng - a.y) * cosLat * _metersPerDegree;
      final py = (lat - a.x) * _metersPerDegree;
      final lenSq = bx * bx + by * by;
      final double t = lenSq == 0 ? 0.0 : ((px * bx + py * by) / lenSq).clamp(0.0, 1.0).toDouble();
      final gapKm = sqrt(pow(px - t * bx, 2) + pow(py - t * by, 2)) / 1000.0;
      if (gapKm < bestGapKm) {
        bestGapKm = gapKm;
        final segmentKm = _cumulativeKm[i] - _cumulativeKm[i - 1];
        bestAlongKm = _cumulativeKm[i - 1] + t * segmentKm;
      }
    }
    return bestAlongKm + bestGapKm;
  }
}
