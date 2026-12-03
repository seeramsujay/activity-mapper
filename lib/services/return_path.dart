import 'dart:math';

import 'db_service.dart';

/// Distance still to cover on the return leg of an out-and-back route.
///
/// The outbound track is `track[0..turnIndex]` (x = latitude, y = longitude). The user's
/// position is matched to the nearest outbound point, and the remaining distance is the
/// outbound length from the start to that point plus the gap from the user to it. As the user
/// heads home the value shrinks to zero at the start line.
class ReturnPath {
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
    int best = 0;
    double bestKm = double.infinity;
    for (int i = 0; i < _outbound.length; i++) {
      final d = DbService.calculateDistanceKm(lat, lng, _outbound[i].x, _outbound[i].y);
      if (d < bestKm) {
        bestKm = d;
        best = i;
      }
    }
    return _cumulativeKm[best] + bestKm;
  }
}
