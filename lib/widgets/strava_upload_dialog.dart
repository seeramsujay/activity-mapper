import 'package:flutter/material.dart';
import '../services/export_service.dart';
import '../services/platform_service.dart';

/// Strava hand-off: saves the activity as a TCX file and opens Strava's web upload page.
///
/// Direct API upload needs OAuth with a client secret held on a server, which this serverless
/// app does not have, so the user uploads the saved file themselves (two taps).
class StravaUploadDialog extends StatefulWidget {
  final int sessionId;
  final String activityName;
  final String activityType;

  const StravaUploadDialog({
    super.key,
    required this.sessionId,
    required this.activityName,
    required this.activityType,
  });

  /// Strava's manual file upload page (accepts GPX, TCX and FIT).
  static const String stravaUploadUrl = 'https://www.strava.com/upload/select';

  @override
  State<StravaUploadDialog> createState() => _StravaUploadDialogState();
}

class _StravaUploadDialogState extends State<StravaUploadDialog> {
  bool _isSaving = false;
  String? _savedLocation;
  String? _error;

  Future<void> _saveTcx() async {
    setState(() {
      _isSaving = true;
      _error = null;
    });
    try {
      // TCX keeps per-point distance and the sport type, which Strava imports cleanly.
      final file = await ExportService.instance.exportSingleFormat(
        sessionId: widget.sessionId,
        activityName: widget.activityName,
        format: 'tcx',
      );
      final dest = await PlatformService.instance.saveFileToDownloads(file.path);
      if (!mounted) return;
      setState(() {
        _isSaving = false;
        if (dest != null) {
          _savedLocation = dest;
        } else {
          // Also reached when the user cancels the iOS Files picker.
          _error = 'TCX file not saved. You can also use "Quick Share GPX File" from the track menu.';
        }
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _isSaving = false;
        _error = 'Could not create the TCX file: $e';
      });
    }
  }

  Future<void> _openStrava() async {
    final opened = await PlatformService.instance.openUrl(StravaUploadDialog.stravaUploadUrl);
    if (!opened && mounted) {
      setState(() => _error = 'Could not open a browser. Visit strava.com/upload on any device.');
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final saved = _savedLocation != null;

    return Dialog(
      backgroundColor: theme.scaffoldBackgroundColor,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
      child: Padding(
        padding: const EdgeInsets.all(24.0),
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Row(
                    children: [
                      Container(
                        padding: const EdgeInsets.all(6),
                        decoration: BoxDecoration(
                          color: const Color(0xFFFC4C02), // Strava Orange
                          borderRadius: BorderRadius.circular(8),
                        ),
                        child: const Icon(Icons.cloud_upload, color: Colors.white, size: 18),
                      ),
                      const SizedBox(width: 10),
                      Text(
                        'Send to Strava',
                        style: theme.textTheme.titleMedium?.copyWith(fontWeight: FontWeight.bold),
                      ),
                    ],
                  ),
                  IconButton(
                    icon: const Icon(Icons.close),
                    onPressed: () => Navigator.of(context).pop(),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              const Text(
                '1. Save this activity as a TCX file.\n2. Open Strava\'s upload page and choose that file.',
                style: TextStyle(fontSize: 13, height: 1.5),
              ),
              const SizedBox(height: 16),
              SizedBox(
                width: double.infinity,
                child: ElevatedButton.icon(
                  onPressed: _isSaving ? null : _saveTcx,
                  icon: _isSaving
                      ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                      : Icon(saved ? Icons.check_circle : Icons.download),
                  label: Text(saved ? 'TCX saved' : 'Save TCX file'),
                ),
              ),
              if (saved)
                Padding(
                  padding: const EdgeInsets.only(top: 8),
                  child: Text(
                    'Saved: $_savedLocation',
                    style: TextStyle(fontSize: 11, color: theme.textTheme.bodySmall?.color),
                  ),
                ),
              const SizedBox(height: 12),
              SizedBox(
                width: double.infinity,
                child: ElevatedButton.icon(
                  onPressed: _openStrava,
                  style: ElevatedButton.styleFrom(
                    backgroundColor: const Color(0xFFFC4C02),
                    foregroundColor: Colors.white,
                    padding: const EdgeInsets.symmetric(vertical: 14),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                  ),
                  icon: const Icon(Icons.open_in_new),
                  label: const Text('Open strava.com/upload', style: TextStyle(fontWeight: FontWeight.bold)),
                ),
              ),
              if (_error != null)
                Padding(
                  padding: const EdgeInsets.only(top: 12),
                  child: Text(_error!, style: const TextStyle(color: Colors.amber, fontSize: 12)),
                ),
            ],
          ),
        ),
      ),
    );
  }
}
