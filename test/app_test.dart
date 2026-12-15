import 'package:flutter/widgets.dart' show Scrollable;
import 'package:flutter_test/flutter_test.dart';
import 'package:noctorium_song_find/app.dart';
import 'package:noctorium_song_find/assist.dart';
import 'package:noctorium_song_find/finder.dart';
import 'package:noctorium_song_find/store.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support.dart';

Future<SongFinder> songFinder({FakePhone? phone, Object? shazam}) async {
  SharedPreferences.setMockInitialValues({});
  return SongFinder(
    store: await Store.open(),
    phone: phone ?? FakePhone(),
    client: shazam == null ? fakeNetwork() : fakeNetwork(shazam: shazam),
    version: '0.27.0',
  );
}

void main() {
  testWidgets('listening finds the song, shows it, and keeps it in the history', (tester) async {
    final f = await songFinder();
    await tester.pumpWidget(SongFindApp(finder: f));
    expect(find.text('Tap to find the song'), findsOneWidget);

    await tester.runAsync(() => f.listen());
    await tester.pumpAndSettle();
    expect(find.text('Found it'), findsOneWidget);
    expect(find.text('Never Gonna Give You Up'), findsWidgets);
    expect(find.text('Rick Astley'), findsOneWidget);
    expect(f.history.single.song.provider, 'Shazam');

    // Kept on the phone, across a restart.
    expect((await Store.open()).history.single.song.title, 'Never Gonna Give You Up');

    await tester.tap(find.text('History'));
    await tester.pumpAndSettle();
    expect(find.text('Never Gonna Give You Up'), findsOneWidget);
  });

  testWidgets('a song nobody knows says so, and nothing is kept', (tester) async {
    final f = await songFinder(shazam: const {'matches': []});
    await tester.pumpWidget(SongFindApp(finder: f));
    await tester.runAsync(() => f.listen());
    await tester.pumpAndSettle();
    expect(find.textContaining('No song was found'), findsOneWidget);
    expect(f.history, isEmpty);
  });

  test('a search says how it went in a notification, on screen or not, and counts its seconds', () async {
    final phone = FakePhone();
    final f = await songFinder(phone: phone);
    await f.listen();
    expect(phone.told.single.$1, 'Never Gonna Give You Up', reason: 'on screen too: it used to say nothing there');
    expect(phone.told.single.$2, contains('Rick Astley'));
    expect(phone.searched, isNotEmpty, reason: 'which provider is asked, while it is');
    expect(phone.searched.first.$2, greaterThanOrEqualTo(f.settings.seconds), reason: 'the seconds include the listening');

    f.away = true;
    await f.listen();
    expect(phone.told, hasLength(2));

    f.change(f.settings.copyWith(notifyWhenDone: false));
    final asked = phone.searched.length;
    await f.listen();
    expect(phone.told, hasLength(2), reason: 'switched off in Settings');
    expect(phone.searched, hasLength(asked), reason: 'no counting either');
  });

  test('opened from the power button or the tile, it listens at once, and again when opened so again', () async {
    final phone = FakePhone()..toListen = true;
    final f = await songFinder(phone: phone);
    f.change(f.settings.copyWith(checkForUpdates: false));
    await f.start();
    await pumpEventQueue();
    expect(phone.told, hasLength(1), reason: 'listened and found the song without a tap');
    phone.listenAgain!();
    await pumpEventQueue();
    expect(phone.told, hasLength(2));
  });

  test('"Keep hearing the phone\'s sound" reaches the recorder and is kept with the settings', () async {
    final phone = FakePhone();
    final f = await songFinder(phone: phone);
    await f.listen();
    expect(phone.lastKeepSharing, isFalse);
    f.change(f.settings.copyWith(keepSharing: true));
    await f.listen();
    expect(phone.lastKeepSharing, isTrue);
    expect(Settings.fromJson(f.settings.toJson()).keepSharing, isTrue);
  });
  test('opened the ordinary way, it waits for a tap', () async {
    final phone = FakePhone();
    final f = await songFinder(phone: phone);
    f.change(f.settings.copyWith(checkForUpdates: false));
    await f.start();
    await pumpEventQueue();
    expect(phone.told, isEmpty);
  });

  test('a new search does not leave the last song beside its problem', () async {
    final phone = FakePhone();
    final f = await songFinder(phone: phone);
    await f.listen();
    expect(f.shown, isNotNull);
    phone.error = 'The sound could not be opened.';
    await f.listen();
    expect(f.problem, 'The sound could not be opened.');
    expect(f.shown, isNull);
  });

  testWidgets('a microphone that may not be used says why', (tester) async {
    final f = await songFinder(phone: FakePhone(error: 'Song Find may not use the microphone.'));
    await tester.pumpWidget(SongFindApp(finder: f));
    await tester.runAsync(() => f.listen());
    await tester.pumpAndSettle();
    expect(find.text('Song Find may not use the microphone.'), findsOneWidget);
  });

  testWidgets('settings are kept, and the history can be turned off', (tester) async {
    final f = await songFinder();
    await tester.pumpWidget(SongFindApp(finder: f));
    await tester.tap(find.text('Settings'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('15 s'));
    await tester.pumpAndSettle();
    expect((await Store.open()).settings.seconds, 15);

    f.change(f.settings.copyWith(keepHistory: false));
    await tester.runAsync(() => f.listen());
    expect(f.history, isEmpty);
  });

  testWidgets('switching to phone audio is remembered', (tester) async {
    final f = await songFinder();
    await tester.pumpWidget(SongFindApp(finder: f));
    await tester.tap(find.text('Phone audio'));
    await tester.pumpAndSettle();
    expect(f.settings.source, Source.system);
    expect(find.textContaining('what this phone is playing'), findsOneWidget);
  });

  testWidgets('every page draws at twice the text size', (tester) async {
    tester.platformDispatcher.textScaleFactorTestValue = 2;
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    final f = await songFinder();
    await tester.pumpWidget(SongFindApp(finder: f));
    for (final page in ['History', 'Settings', 'Listen']) {
      await tester.tap(find.text(page).last);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
    }
  });
  testWidgets('a found song opens in Noctorium, by its link or by its name, only when Noctorium is there', (tester) async {
    final phone = FakePhone();
    final f = await songFinder(phone: phone);
    await tester.pumpWidget(SongFindApp(finder: f));
    await tester.runAsync(() => f.listen());
    await tester.pumpAndSettle();
    expect(find.text('Open in Noctorium'), findsNothing, reason: 'not installed');

    phone.noctorium = true;
    await tester.runAsync(f.refreshPhone);
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('Open in Noctorium'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Open in Noctorium'));
    expect(phone.shared.single, 'Rick Astley Never Gonna Give You Up', reason: 'Shazam gave no YouTube link here');
  });

  testWidgets('until Song Find is the assistant, Listen offers the power button, and the guide opens', (tester) async {
    final phone = FakePhone();
    final f = await songFinder(phone: phone);
    await tester.pumpWidget(SongFindApp(finder: f));
    await tester.runAsync(f.refreshPhone);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Use the power button'));
    await tester.pumpAndSettle();
    expect(find.text('Make Song Find your digital assistant'), findsOneWidget);

    phone.assistant = true;
    await tester.runAsync(f.refreshPhone);
    await tester.pumpAndSettle();
    expect(find.text('Song Find is your assistant  ✓'), findsOneWidget);
  });

  testWidgets('the power button card finds the song over the screen, and closes', (tester) async {
    final phone = FakePhone()..noctorium = true;
    final f = await songFinder(phone: phone);
    await tester.runAsync(f.refreshPhone);
    await tester.pumpWidget(AssistApp(finder: f));
    await tester.runAsync(() => f.listen());
    await tester.pumpAndSettle();
    expect(find.text('Found it'), findsOneWidget);
    expect(find.text('Never Gonna Give You Up'), findsOneWidget);
    expect(f.history, hasLength(1), reason: 'kept, as in the app');

    await tester.tap(find.text('Open in Noctorium'));
    await tester.pumpAndSettle();
    expect(phone.shared, hasLength(1));
    expect(phone.closed, isTrue);
  });

  testWidgets('Material 3 Expressive is off until chosen, and kept', (tester) async {
    final f = await songFinder();
    expect(f.settings.expressive, isFalse);
    await tester.pumpWidget(SongFindApp(finder: f));
    await tester.tap(find.text('Settings'));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('Material 3 Expressive'), 300, scrollable: find.byType(Scrollable).first);
    // Scrolled into view may still leave it under the bottom edge; brought fully in before the tap.
    await tester.ensureVisible(find.text('Material 3 Expressive'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Material 3 Expressive'));
    await tester.pumpAndSettle();
    expect((await Store.open()).settings.expressive, isTrue);
  });
}