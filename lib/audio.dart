/// Listening, which is Android's to do: the microphone, or what the phone itself is playing. Kotlin records
/// (MainActivity.kt, Recorder.kt, CaptureService.kt) and hands back 16 kHz mono samples.
library;

import 'package:flutter/services.dart';

import 'providers.dart';
import 'store.dart';

/// What the app needs from the phone. A fake stands in for it in the tests.
abstract class Phone {
  Future<Clip> record(Source source, int seconds, void Function(double level, double fraction) progress, {bool keepSharing = false});
  Future<void> stop();
  Future<bool> systemAudioSupported();
  Future<String> updatesFolder();

  /// Null when Android's installer opened; why not, otherwise.
  Future<String?> install(String path);

  /// A notification saying how a search went, which opens Song Find when tapped; [cover] is a picture's
  /// address to show with it.
  Future<void> notify(String title, String body, {String? cover});

  /// While the providers are asked: which one, and for how many seconds the search has gone on.
  Future<void> searching(String provider, int seconds);

  /// Whether Android lets Song Find show notifications at all.
  Future<bool> notificationsAllowed();

  /// Android's page of Song Find's notifications, to allow them.
  Future<void> openNotificationSettings();

  /// Whether Song Find was opened to listen at once -- from the power button, as the phone's assistant, or from its
  /// quick settings tile -- and [then] for each time it is opened so again while running.
  Future<bool> openedToListen(void Function() then);

  /// Whether Song Find is the phone's digital assistant, which holding the power button opens.
  Future<bool> assistantHeld();

  /// Android's page for choosing the digital assistant.
  Future<void> openAssistantSettings();

  /// Android's Settings, where the power button's long press is chosen; false if it could not be opened.
  Future<bool> openSettings();

  /// The home screen's icon: the classic one, or the new one.
  Future<void> setIcon({required bool classic});

  /// Whether Noctorium is installed on this phone.
  Future<bool> noctoriumInstalled();

  /// Shares [text] -- a song's link, or its artist and title -- with Noctorium, which plays or searches it.
  Future<bool> openInNoctorium(String text);

  /// Ends this window: the power button's card.
  Future<void> close();

  /// Opens Song Find's own window, from the power button's card.
  Future<void> openApp();
}

class AndroidPhone implements Phone {
  AndroidPhone() {
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'listenNow') {
        _listenNow?.call();
      } else if (call.method == 'progress') {
        final args = call.arguments as Map;
        _progress?.call((args['level'] as num).toDouble(), (args['fraction'] as num).toDouble());
      }
    });
  }

  static const _channel = MethodChannel('noctorium/song-find');
  void Function(double, double)? _progress;
  void Function()? _listenNow;

  @override
  Future<bool> openedToListen(void Function() then) async {
    _listenNow = then;
    return await _channel.invokeMethod<bool>('openedToListen') ?? false;
  }

  @override
  Future<Clip> record(Source source, int seconds, void Function(double, double) progress, {bool keepSharing = false}) async {
    _progress = progress;
    try {
      final bytes = await _channel.invokeMethod<Uint8List>('record', {
        'source': source == Source.system ? 'system' : 'mic',
        'seconds': seconds,
        'keepSharing': keepSharing,
      });
      return Clip.fromPcm(bytes ?? Uint8List(0));
    } on PlatformException catch (e) {
      throw ListenError(e.message ?? 'Nothing could be recorded.');
    } finally {
      _progress = null;
    }
  }

  @override
  Future<void> stop() => _channel.invokeMethod('stop');

  @override
  Future<bool> systemAudioSupported() async => await _channel.invokeMethod<bool>('systemAudioSupported') ?? false;

  @override
  Future<String> updatesFolder() async => (await _channel.invokeMethod<String>('updatesFolder'))!;

  @override
  Future<String?> install(String path) => _channel.invokeMethod<String>('install', {'path': path});

  @override
  Future<void> notify(String title, String body, {String? cover}) =>
      _channel.invokeMethod('notify', {'title': title, 'body': body, 'cover': cover});

  @override
  Future<void> searching(String provider, int seconds) =>
      _channel.invokeMethod('searching', {'provider': provider, 'seconds': seconds});

  @override
  Future<bool> notificationsAllowed() async => await _channel.invokeMethod<bool>('notificationsAllowed') ?? true;

  @override
  Future<void> openNotificationSettings() => _channel.invokeMethod('openNotificationSettings');

  @override
  Future<bool> assistantHeld() async => await _channel.invokeMethod<bool>('assistantHeld') ?? false;

  @override
  Future<void> openAssistantSettings() => _channel.invokeMethod('openAssistantSettings');

  @override
  Future<bool> openSettings() async => await _channel.invokeMethod<bool>('openSettings') ?? false;

  @override
  Future<void> setIcon({required bool classic}) => _channel.invokeMethod('setIcon', {'classic': classic});

  @override
  Future<bool> noctoriumInstalled() async => await _channel.invokeMethod<bool>('noctoriumInstalled') ?? false;

  @override
  Future<bool> openInNoctorium(String text) async =>
      await _channel.invokeMethod<bool>('openInNoctorium', {'text': text}) ?? false;

  @override
  Future<void> close() => _channel.invokeMethod('close');

  @override
  Future<void> openApp() => _channel.invokeMethod('openApp');
}

class ListenError implements Exception {
  ListenError(this.message);
  final String message;

  @override
  String toString() => message;
}
