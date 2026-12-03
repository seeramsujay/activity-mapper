import UIKit
import Flutter

/// Hosts the `org.opensource.tracker/control` method channel and the
/// `org.opensource.tracker/telemetry` event channel. Every method `PlatformService` calls is
/// answered here: iOS equivalents where they exist, an explicit `false` for Android-only features.
@main
@objc class AppDelegate: FlutterAppDelegate {

  private var eventSink: FlutterEventSink?

  /// Completes saveFileToDownloads once the user confirms or cancels the Files picker.
  private var pendingSaveResult: FlutterResult?

  override func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?
  ) -> Bool {

    let controller: FlutterViewController = window?.rootViewController as! FlutterViewController

    let controlChannel = FlutterMethodChannel(
      name: "org.opensource.tracker/control",
      binaryMessenger: controller.binaryMessenger
    )
    let telemetryChannel = FlutterEventChannel(
      name: "org.opensource.tracker/telemetry",
      binaryMessenger: controller.binaryMessenger
    )

    controlChannel.setMethodCallHandler({ [weak self] (call: FlutterMethodCall, result: @escaping FlutterResult) -> Void in
      guard let self = self else { return }
      let args = call.arguments as? [String: Any] ?? [:]

      switch call.method {
      case "checkPermissions":
        result(LocationService.shared.hasLocationPermission)

      case "requestPermissions":
        LocationService.shared.requestPermission { granted in result(granted) }

      case "startTracking":
        self.handleStartTracking(args: args, result: result)

      case "getTrackingState":
        let service = LocationService.shared
        if service.isTracking {
          result([
            "isRunning": true,
            "sessionId": service.sessionId,
            "elapsedMs": service.activeElapsedMs(),
            "turnBackAlerted": service.turnBackAlerted,
          ])
        } else {
          result(["isRunning": false])
        }

      case "stopTracking":
        let wasTracking = LocationService.shared.isTracking
        LocationService.shared.stopTracking()
        result(wasTracking)

      case "setGoogleMapsMode":
        LocationService.shared.setGoogleMapsMode(enabled: args["enabled"] as? Bool ?? false)
        result(true)

      case "triggerTurnBackAlert":
        LocationService.fireTurnBackAlert(
          activityType: args["activityType"] as? String ?? "run",
          audio: args["audioAlarms"] as? Bool ?? true,
          haptics: args["hapticAlarms"] as? Bool ?? true
        )
        result(true)

      case "shareFile":
        self.handleShareFile(args: args, controller: controller, result: result)

      case "saveFileToDownloads":
        self.handleSaveToFiles(args: args, controller: controller, result: result)

      case "launchMusicApp":
        // Third-party players cannot be addressed by package name on iOS; open Apple Music.
        guard let url = URL(string: "music://") else { result(false); return }
        UIApplication.shared.open(url, options: [:]) { opened in result(opened) }

      case "openUrl":
        // Only web links: this channel must not open arbitrary URL schemes.
        guard let raw = args["url"] as? String, raw.hasPrefix("https://"), let url = URL(string: raw) else {
          result(false)
          return
        }
        UIApplication.shared.open(url, options: [:]) { opened in result(opened) }

      case "requestIgnoreBatteryOptimizations":
        // iOS has no per-app battery exemption; background location mode already covers tracking.
        result(true)

      case "sendMediaAction", "setPowerSaveDisplay":
        // No public iOS API controls other apps' playback or the display refresh rate.
        result(false)

      default:
        result(FlutterMethodNotImplemented)
      }
    })

    telemetryChannel.setStreamHandler(self)

    GeneratedPluginRegistrant.register(with: self)
    return super.application(application, didFinishLaunchingWithOptions: launchOptions)
  }

  /// Starts GPS logging, asking for location permission first if it has not been granted.
  private func handleStartTracking(args: [String: Any], result: @escaping FlutterResult) {
    guard let sessionId = (args["sessionId"] as? NSNumber)?.intValue,
          let targetDurationSeconds = (args["targetDurationSeconds"] as? NSNumber)?.intValue else {
      result(FlutterError(code: "INVALID_ARGUMENTS", message: "sessionId and targetDurationSeconds are required", details: nil))
      return
    }

    let start = {
      LocationService.shared.startTracking(
        sessionId: sessionId,
        activityType: args["activityType"] as? String ?? "run",
        targetDurationSeconds: targetDurationSeconds,
        safetyBufferPct: (args["safetyBufferPct"] as? NSNumber)?.doubleValue ?? 8.0,
        gpsIntervalMs: (args["gpsIntervalMs"] as? NSNumber)?.intValue ?? 1000,
        elapsedBaseMs: Int64((args["elapsedBaseSeconds"] as? NSNumber)?.intValue ?? 0) * 1000,
        maxAccuracyMeters: (args["maxAccuracyM"] as? NSNumber)?.doubleValue ?? 50.0,
        minDistanceMeters: (args["minDistanceM"] as? NSNumber)?.doubleValue ?? 0.0,
        audioAlarms: args["audioAlarms"] as? Bool ?? true,
        hapticAlarms: args["hapticAlarms"] as? Bool ?? true,
        googleMapsMode: args["googleMapsMode"] as? Bool ?? false
      )
      result(true)
    }

    if LocationService.shared.hasLocationPermission {
      start()
      return
    }
    LocationService.shared.requestPermission { granted in
      if granted {
        start()
      } else {
        result(FlutterError(code: "PERMISSION_DENIED", message: "Location permission is required for GPS tracking", details: nil))
      }
    }
  }

  private func handleShareFile(args: [String: Any], controller: FlutterViewController, result: @escaping FlutterResult) {
    guard let filePath = args["filePath"] as? String else {
      result(FlutterError(code: "INVALID_ARGUMENTS", message: "filePath is required", details: nil))
      return
    }
    guard FileManager.default.fileExists(atPath: filePath) else {
      result(FlutterError(code: "FILE_NOT_FOUND", message: "File does not exist: \(filePath)", details: nil))
      return
    }
    let activityVC = UIActivityViewController(activityItems: [URL(fileURLWithPath: filePath)], applicationActivities: nil)
    if let popover = activityVC.popoverPresentationController {
      popover.sourceView = controller.view
      popover.sourceRect = CGRect(x: controller.view.bounds.midX, y: controller.view.bounds.midY, width: 0, height: 0)
      popover.permittedArrowDirections = []
    }
    controller.present(activityVC, animated: true, completion: nil)
    result(true)
  }

  /// iOS has no public Downloads folder: presents the system "Save to Files" picker so the user
  /// chooses where the copy goes (iCloud Drive, On My iPhone, ...). Answers only after the user
  /// confirms (with the chosen location) or cancels (CANCELLED error). The app's own Documents
  /// folder, with the live database, stays private.
  private func handleSaveToFiles(args: [String: Any], controller: FlutterViewController, result: @escaping FlutterResult) {
    guard let filePath = args["filePath"] as? String else {
      result(FlutterError(code: "INVALID_PATH", message: "File path is required", details: nil))
      return
    }
    guard FileManager.default.fileExists(atPath: filePath) else {
      result(FlutterError(code: "FILE_NOT_FOUND", message: "File does not exist: \(filePath)", details: nil))
      return
    }
    // A previous picker that never reported back: release its caller before starting another.
    pendingSaveResult?(FlutterError(code: "CANCELLED", message: "Superseded by a new save", details: nil))
    pendingSaveResult = result
    let picker = UIDocumentPickerViewController(forExporting: [URL(fileURLWithPath: filePath)], asCopy: true)
    picker.delegate = self
    controller.present(picker, animated: true, completion: nil)
  }
}

extension AppDelegate: UIDocumentPickerDelegate {
  func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
    pendingSaveResult?(urls.first?.path)
    pendingSaveResult = nil
  }

  func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
    pendingSaveResult?(FlutterError(code: "CANCELLED", message: "Save cancelled", details: nil))
    pendingSaveResult = nil
  }
}

extension AppDelegate: FlutterStreamHandler {
  func onListen(withArguments arguments: Any?, eventSink events: @escaping FlutterEventSink) -> FlutterError? {
    self.eventSink = events

    LocationService.telemetryListener = { [weak self] lat, lng, alt, acc, speed, timestamp, distanceM in
      // Dispatch back to main UI thread to prevent synchronization issues in Flutter
      DispatchQueue.main.async {
        self?.eventSink?([
          "lat": lat,
          "lng": lng,
          "alt": alt,
          "altitude": alt,
          "acc": acc,
          "accuracy": acc,
          "speed": speed,
          "time": Int64(timestamp),
          "timestamp": Int64(timestamp),
          // Drift-filtered distance; the HUD shows this instead of re-summing fixes.
          "distanceM": distanceM,
        ])
      }
    }
    return nil
  }

  func onCancel(withArguments arguments: Any?) -> FlutterError? {
    self.eventSink = nil
    LocationService.telemetryListener = nil
    return nil
  }
}
