import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:turnback/services/exercise_stats_service.dart';
import 'package:turnback/widgets/interactive_telemetry_graph.dart';
import 'package:turnback/widgets/telemetry_bottom_sheet.dart';

void main() {
  testWidgets(
      'TelemetryBottomSheet displays glanceable speed, distance, splits and time',
      (tester) async {
    tester.view.physicalSize = const Size(800, 1400);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(() => tester.view.resetPhysicalSize());

    bool pauseTapped = false;
    bool markerTapped = false;

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: Stack(
            children: [
              TelemetryBottomSheet(
                currentSpeedMps: 5.0, // 18 km/h
                avgSpeedMps: 4.5,
                maxSpeedMps: 8.0,
                distanceKm: 4.52,
                elapsed: const Duration(minutes: 25, seconds: 30),
                movingDuration: const Duration(minutes: 23, seconds: 15),
                altitude: 120.0,
                totalAscent: 45.0,
                totalDescent: 12.0,
                activityType: 'run',
                isSpeedMode: true,
                isPaused: false,
                splits: const [
                  SplitLap(
                    number: 1,
                    distanceKm: 1.0,
                    duration: Duration(minutes: 5, seconds: 10),
                    avgSpeedKmh: 11.6,
                    paceMinKm: '5:10',
                    elevationGainMeters: 10,
                    elevationLossMeters: 2,
                  ),
                ],
                graphPoints: const [
                  GraphPoint(
                      distanceKm: 0.0,
                      elapsedSeconds: 0,
                      speedKmh: 10,
                      altitudeMeters: 100),
                  GraphPoint(
                      distanceKm: 2.0,
                      elapsedSeconds: 600,
                      speedKmh: 18,
                      altitudeMeters: 120),
                ],
                onTogglePause: () => pauseTapped = true,
                onFinish: () {},
                onAddWaypoint: () => markerTapped = true,
                brightness: Brightness.dark,
                accentColor: Colors.blue,
              ),
            ],
          ),
        ),
      ),
    );

    // Verify distance and time are displayed in the collapsed header
    expect(find.text('4.52'), findsOneWidget);
    expect(find.text('25:30'), findsOneWidget);

    // Tap pause button in glanceable header
    final pauseBtn = find.byIcon(Icons.pause_rounded);
    expect(pauseBtn, findsOneWidget);
    await tester.tap(pauseBtn);
    expect(pauseTapped, isTrue);

    // Drag sheet upward on the glanceable header
    await tester.drag(find.text('TIME'), const Offset(0, -600));
    await tester.pumpAndSettle();

    // Tap marker button now visible in expanded sheet
    final markerBtn = find.text('MARKER');
    expect(markerBtn, findsOneWidget);
    await tester.tap(markerBtn);
    expect(markerTapped, isTrue);

    // Verify elevation card is displayed
    expect(find.text('ELEVATION & INCLINE'), findsOneWidget);

    // Verify moving time is displayed
    expect(find.text('MOVING TIME'), findsOneWidget);
    expect(find.text('STOPPED TIME'), findsOneWidget);

    // Scroll down inside the sheet's ListView to reveal lap splits card
    await tester.scrollUntilVisible(
      find.text('LAP SPLITS'),
      200,
      scrollable: find.byType(Scrollable).first,
    );
    expect(find.text('LAP SPLITS'), findsOneWidget);
  });

  Widget sheet({VoidCallback? onOpenComms, required VoidCallback onFinish}) => MaterialApp(
        home: Scaffold(
          body: Stack(
            children: [
              TelemetryBottomSheet(
                currentSpeedMps: 3.0,
                avgSpeedMps: 3.0,
                maxSpeedMps: 4.0,
                distanceKm: 1.0,
                elapsed: const Duration(minutes: 5),
                altitude: 10.0,
                totalAscent: 0.0,
                totalDescent: 0.0,
                activityType: 'run',
                isSpeedMode: false,
                isPaused: false,
                graphPoints: const [],
                onTogglePause: () {},
                onFinish: onFinish,
                onAddWaypoint: () {},
                onOpenComms: onOpenComms,
                brightness: Brightness.dark,
                accentColor: Colors.blue,
              ),
            ],
          ),
        ),
      );

  testWidgets('group comms button shows only with a callback, and FINISH calls onFinish', (tester) async {
    tester.view.physicalSize = const Size(800, 1400);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(() => tester.view.resetPhysicalSize());

    var finished = false;
    await tester.pumpWidget(sheet(onFinish: () => finished = true));
    expect(find.byTooltip('Group comms'), findsNothing);
    await tester.tap(find.text('FINISH'));
    expect(finished, isTrue);

    var opened = false;
    await tester.pumpWidget(sheet(onOpenComms: () => opened = true, onFinish: () {}));
    await tester.tap(find.byTooltip('Group comms'));
    expect(opened, isTrue);
  });
}
