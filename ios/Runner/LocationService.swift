import Foundation
import CoreLocation
import AudioToolbox
import UIKit
import UserNotifications

/// iOS counterpart of the Android `GpsLoggingService`.
///
/// - Requests location authorization (when-in-use, then always for locked-screen tracking).
/// - Logs Kalman-smoothed fixes to the shared SQLite file and streams them to Flutter.
/// - Tracks active workout time (elapsed base + current segment) and accumulated distance.
/// - Fires the asymmetric-fatigue turn-back alarm natively, so it sounds with the screen locked.
///   The `sessions.turn_back_triggered_at` flag is shared with the Flutter HUD: whichever side
///   claims it first sounds the alarm, the other stays silent.
class LocationService: NSObject, CLLocationManagerDelegate {
    static let shared = LocationService()

    // Direct in-memory event stream hook to AppDelegate (lat, lng, alt, acc, speed, timestampMs, distanceM)
    static var telemetryListener: ((Double, Double, Double, Double, Double, Double, Double) -> Void)?

    private static let tickInterval: TimeInterval = 3
    private static let elapsedSaveEveryTicks = 10 // ~30 s
    private static let restingSpeedMps = 0.2
    private static let minStepMeters = 0.5

    private let locationManager = CLLocationManager()
    private let kalmanFilter = KalmanFilter()

    // Session configuration
    private(set) var sessionId: Int = -1
    private(set) var isTracking = false
    private var activityType = "run"
    private var targetDurationSeconds = 0
    private var safetyBufferPct = 8.0
    private var minIntervalMs = 1000.0
    private var maxAccuracyMeters = 50.0
    private var minDistanceMeters = 0.0
    private var audioAlarms = true
    private var hapticAlarms = true

    // Live state
    private(set) var turnBackAlerted = false
    private var elapsedBaseMs: Int64 = 0
    private var segmentStart: Date?
    private var totalDistanceMeters = 0.0
    // Last point written to the DB, as stored (Kalman-filtered). Distance is measured between
    // stored points, so the live total equals any total rebuilt from the points table.
    private var lastStored: TrackCoordinate?
    private var lastAcceptedTimestampMs = 0.0
    private var tickTimer: Timer?
    private var ticksSinceElapsedSave = 0

    // Pending authorization callbacks (requestPermissions / startTracking waiting on the dialog)
    private var authorizationCallbacks: [(Bool) -> Void] = []

    // iOS 17+ background session tracker
    private var backgroundSession: Any?

    private override init() {
        super.init()
        locationManager.delegate = self
        locationManager.activityType = .fitness
    }

    // MARK: - Authorization

    private var currentAuthorizationStatus: CLAuthorizationStatus {
        if #available(iOS 14.0, *) {
            return locationManager.authorizationStatus
        }
        return CLLocationManager.authorizationStatus()
    }

    /// True when the app may receive location fixes (when-in-use or always).
    var hasLocationPermission: Bool {
        let status = currentAuthorizationStatus
        return status == .authorizedWhenInUse || status == .authorizedAlways
    }

    /// Asks for location (and notification, for the locked-screen alarm) permission if needed.
    /// Calls back on the main thread with whether location fixes are now allowed.
    func requestPermission(completion: @escaping (Bool) -> Void) {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }

        switch currentAuthorizationStatus {
        case .authorizedAlways:
            completion(true)
        case .authorizedWhenInUse:
            // Escalate to "always" so tracking continues with the screen locked; the answer to
            // that prompt does not change the result (when-in-use plus the background location
            // mode is already enough while a session is active).
            locationManager.requestAlwaysAuthorization()
            completion(true)
        case .notDetermined:
            authorizationCallbacks.append(completion)
            locationManager.requestWhenInUseAuthorization()
        default:
            // Denied or restricted: only the Settings app can change this.
            completion(false)
        }
    }

    private func handleAuthorizationChange() {
        let status = currentAuthorizationStatus
        guard status != .notDetermined else { return }
        let granted = hasLocationPermission
        let callbacks = authorizationCallbacks
        authorizationCallbacks.removeAll()
        callbacks.forEach { $0(granted) }
        if granted && status == .authorizedWhenInUse && !callbacks.isEmpty {
            locationManager.requestAlwaysAuthorization()
        }
    }

    @available(iOS 14.0, *)
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        handleAuthorizationChange()
    }

    func locationManager(_ manager: CLLocationManager, didChangeAuthorization status: CLAuthorizationStatus) {
        // Pre-iOS 14 path; iOS 14+ uses locationManagerDidChangeAuthorization.
        if #available(iOS 14.0, *) { return }
        handleAuthorizationChange()
    }

    // MARK: - Session lifecycle

    /// Active workout time in milliseconds (excludes paused periods).
    func activeElapsedMs() -> Int64 {
        guard let start = segmentStart else { return elapsedBaseMs }
        return elapsedBaseMs + max(0, Int64(Date().timeIntervalSince(start) * 1000))
    }

    func startTracking(
        sessionId: Int,
        activityType: String,
        targetDurationSeconds: Int,
        safetyBufferPct: Double,
        gpsIntervalMs: Int,
        elapsedBaseMs: Int64,
        maxAccuracyMeters: Double,
        minDistanceMeters: Double,
        audioAlarms: Bool,
        hapticAlarms: Bool,
        googleMapsMode: Bool
    ) {
        if isTracking { stopTracking() }

        self.sessionId = sessionId
        self.activityType = activityType.lowercased()
        self.targetDurationSeconds = targetDurationSeconds
        self.safetyBufferPct = safetyBufferPct
        self.minIntervalMs = Double(min(max(gpsIntervalMs, 1000), 15_000))
        self.maxAccuracyMeters = min(max(maxAccuracyMeters, 5), 500)
        self.minDistanceMeters = min(max(minDistanceMeters, 0), 100)
        self.audioAlarms = audioAlarms
        self.hapticAlarms = hapticAlarms
        self.elapsedBaseMs = max(0, elapsedBaseMs)
        self.segmentStart = Date()
        // Continue from the last stored point: a gap covered while paused is then counted live
        // exactly as accumulatedDistanceMeters / DbService.trackDistanceKm count it later.
        self.lastStored = DatabaseHelper.shared.lastPoint(sessionId: sessionId)
        self.lastAcceptedTimestampMs = 0
        self.ticksSinceElapsedSave = 0
        self.turnBackAlerted = DatabaseHelper.shared.isTurnBackTriggered(sessionId: sessionId)
        self.totalDistanceMeters = DatabaseHelper.shared.accumulatedDistanceMeters(sessionId: sessionId)
        self.isTracking = true

        kalmanFilter.reset()
        setGoogleMapsMode(enabled: googleMapsMode)
        locationManager.distanceFilter = kCLDistanceFilterNone
        locationManager.allowsBackgroundLocationUpdates = true
        locationManager.pausesLocationUpdatesAutomatically = false
        locationManager.showsBackgroundLocationIndicator = true

        if #available(iOS 17.0, *) {
            // Keeps location tracking active even if the user closes/suspends the foreground app
            self.backgroundSession = CLBackgroundActivitySession()
        }

        locationManager.startUpdatingLocation()

        tickTimer?.invalidate()
        tickTimer = Timer.scheduledTimer(withTimeInterval: LocationService.tickInterval, repeats: true) { [weak self] _ in
            self?.tick()
        }
    }

    func stopTracking() {
        guard isTracking else { return }
        DatabaseHelper.shared.saveActiveElapsed(sessionId: sessionId, elapsedMs: activeElapsedMs())
        isTracking = false
        segmentStart = nil
        tickTimer?.invalidate()
        tickTimer = nil
        locationManager.stopUpdatingLocation()
        if #available(iOS 17.0, *) {
            if let session = backgroundSession as? CLBackgroundActivitySession {
                session.invalidate()
            }
            self.backgroundSession = nil
        }
    }

    func setGoogleMapsMode(enabled: Bool) {
        if enabled {
            locationManager.activityType = .automotiveNavigation
            locationManager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        } else {
            locationManager.activityType = .fitness
            locationManager.desiredAccuracy = kCLLocationAccuracyBest
        }
    }

    private func tick() {
        guard isTracking else { return }
        // Time-based check: the alarm must fire even if no GPS fix arrives (tunnel, poor sky view).
        checkTurnBackThreshold()
        ticksSinceElapsedSave += 1
        if ticksSinceElapsedSave >= LocationService.elapsedSaveEveryTicks {
            ticksSinceElapsedSave = 0
            DatabaseHelper.shared.saveActiveElapsed(sessionId: sessionId, elapsedMs: activeElapsedMs())
        }
    }

    // MARK: - Location ingest

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard isTracking else { return }
        for location in locations {
            process(location)
        }
    }

    private func process(_ location: CLLocation) {
        // Reject invalid or low-quality fixes (cold start, Wi-Fi positioning) that add distance spikes.
        if location.horizontalAccuracy < 0 || location.horizontalAccuracy > maxAccuracyMeters {
            return
        }

        let timestampMs = location.timestamp.timeIntervalSince1970 * 1000.0
        // CoreLocation has no polling interval: honour the user's sampling rate by dropping
        // fixes that arrive sooner than it.
        if lastAcceptedTimestampMs > 0 && timestampMs - lastAcceptedTimestampMs < minIntervalMs - 50 {
            return
        }
        lastAcceptedTimestampMs = timestampMs

        let speed = max(0.0, location.speed)

        let (filteredLat, filteredLng) = kalmanFilter.filter(
            measuredLat: location.coordinate.latitude,
            measuredLng: location.coordinate.longitude,
            measuredAccuracyMeters: location.horizontalAccuracy,
            timestampMs: timestampMs,
            speedMetersPerSec: speed
        )

        // Minimum distance between stored points, and distance accumulation that ignores
        // stationary drift (same thresholds as the Android service), both on stored coordinates.
        let current = TrackCoordinate(lat: filteredLat, lng: filteredLng)
        if let previous = lastStored {
            let step = previous.distance(to: current)
            if minDistanceMeters > 0 && step < minDistanceMeters {
                checkTurnBackThreshold()
                return
            }
            if speed > LocationService.restingSpeedMps && step > LocationService.minStepMeters {
                totalDistanceMeters += step
            }
        }
        lastStored = current

        // CLLocation.altitude is already mean-sea-level on iOS.
        DatabaseHelper.shared.insertPoint(
            sessionId: sessionId,
            timestamp: Int64(timestampMs),
            lat: filteredLat,
            lng: filteredLng,
            altitude: location.altitude,
            accuracy: location.horizontalAccuracy,
            speed: speed
        )

        LocationService.telemetryListener?(
            filteredLat,
            filteredLng,
            location.altitude,
            location.horizontalAccuracy,
            speed,
            timestampMs,
            totalDistanceMeters
        )

        checkTurnBackThreshold()
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        print("TurnBack GPS: iOS CoreLocation failed: \(error.localizedDescription)")
    }

    // MARK: - Turn-back alarm

    private var isMotorVehicle: Bool {
        ["vehicle", "drive", "car", "motor"].contains { activityType.contains($0) }
    }

    /// T_outbound = T_target / (1 + S * gamma), S = 1 + buffer/100, gamma = 1.15 (1.0 for vehicles).
    /// Mirrors GpsLoggingService.checkTurnBackThreshold() and AdaptivePacingService.
    private func checkTurnBackThreshold() {
        guard !turnBackAlerted, targetDurationSeconds > 0 else { return }
        let gamma = isMotorVehicle ? 1.0 : 1.15
        let sBuffer = 1.0 + safetyBufferPct / 100.0
        let outboundLimitSeconds = (Double(targetDurationSeconds) / (1.0 + sBuffer * gamma)).rounded()
        guard Double(activeElapsedMs() / 1000) >= outboundLimitSeconds else { return }

        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        // The Flutter HUD may have fired already (it claims the same flag): never double-alarm.
        // Latch locally only once the database confirms a claim, so a failed write is retried.
        switch DatabaseHelper.shared.claimTurnBack(sessionId: sessionId, timestampMs: nowMs) {
        case .claimed:
            turnBackAlerted = true
            LocationService.fireTurnBackAlert(activityType: activityType, audio: audioAlarms, haptics: hapticAlarms)
        case .alreadyClaimed:
            turnBackAlerted = true
        case .failed:
            break
        }
    }

    /// Turn-back alarm: a system alert sound (skipped for walks/hikes, like Android), a haptic
    /// pulse, and a local notification so it is noticed with the screen locked.
    static func fireTurnBackAlert(activityType: String, audio: Bool, haptics: Bool) {
        let type = activityType.lowercased()
        let isWalking = type.contains("walk") || type.contains("hike")

        DispatchQueue.main.async {
            if audio && !isWalking {
                AudioServicesPlayAlertSound(SystemSoundID(1005))
            }
            if haptics {
                AudioServicesPlaySystemSound(kSystemSoundID_Vibrate)
                UINotificationFeedbackGenerator().notificationOccurred(.warning)
            }
        }

        let content = UNMutableNotificationContent()
        content.title = "TURN BACK"
        content.body = "You have reached your turn-around point. Head back now."
        if audio && !isWalking {
            content.sound = .default
        }
        let request = UNNotificationRequest(identifier: "turnback.alert", content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request, withCompletionHandler: nil)
    }
}
