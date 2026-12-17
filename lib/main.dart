import 'app.dart';

/// Default entry point (iOS, and Android builds without -t). Collaboration features follow the
/// Android build flavor, so they are off on iOS and in `--flavor offline` builds.
void main() => runTurnBackApp(title: 'TurnBack', isOfflineOnly: false);
