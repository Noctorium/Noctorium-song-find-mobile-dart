/// The power button's card: what holding it opens once Song Find is the phone's assistant. A card at the foot of
/// whatever was on the screen says the song is being found, then which song it is -- rather than the whole app.
library;

import 'package:flutter/material.dart';

import 'app.dart';
import 'finder.dart';
import 'theme.dart';
import 'widgets/mark.dart';

class AssistApp extends StatelessWidget {
  const AssistApp({super.key, required this.finder});

  final SongFinder finder;

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'Song Find',
    debugShowCheckedModeBanner: false,
    color: Colors.transparent,
    theme: finder.settings.expressive ? expressiveTheme() : nightTheme(),
    home: AssistCard(finder: finder),
  );
}

class AssistCard extends StatelessWidget {
  const AssistCard({super.key, required this.finder});

  final SongFinder finder;

  /// Stops listening, if it still is, and ends the window.
  Future<void> _close() async {
    if (finder.busy) await finder.phone.stop();
    await finder.phone.close();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    backgroundColor: Colors.black.withValues(alpha: .35),
    body: Stack(
      children: [
        // A tap outside the card closes it, as anywhere outside a sheet does.
        Positioned.fill(child: GestureDetector(behavior: HitTestBehavior.opaque, onTap: _close)),
        Align(
          alignment: Alignment.bottomCenter,
          child: SafeArea(
            child: Padding(
              padding: const EdgeInsets.all(12),
              child: ListenableBuilder(listenable: finder, builder: (context, _) => _card(context)),
            ),
          ),
        ),
      ],
    ),
  );

  Widget _card(BuildContext context) {
    final song = finder.busy || finder.problem != null ? null : finder.shown;
    final status = switch (finder.activity) {
      Activity.listening => 'Listening… ${(finder.settings.seconds * (1 - finder.fraction)).ceil()}s',
      Activity.asking => 'Asking ${finder.asking?.label ?? 'the providers'}…',
      Activity.idle => finder.problem ?? '',
    };
    return Card(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(18, 16, 18, 12),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                const Mark(size: 24),
                const SizedBox(width: 10),
                Text(
                  song != null ? 'Found it' : (finder.busy ? 'Finding the song…' : 'No song found'),
                  style: Theme.of(context).textTheme.titleMedium,
                ),
              ],
            ),
            const SizedBox(height: 14),
            if (song != null)
              Row(
                children: [
                  Cover(url: song.cover, size: 72),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(song.title, maxLines: 2, overflow: TextOverflow.ellipsis, style: Theme.of(context).textTheme.titleLarge),
                        Text(song.artist, maxLines: 1, overflow: TextOverflow.ellipsis),
                      ],
                    ),
                  ),
                ],
              )
            else ...[
              Text(status),
              if (finder.busy) ...[
                const SizedBox(height: 12),
                LinearProgressIndicator(
                  value: finder.activity == Activity.listening ? finder.fraction : null,
                  borderRadius: BorderRadius.circular(4),
                ),
              ],
            ],
            const SizedBox(height: 10),
            Wrap(
              alignment: WrapAlignment.end,
              spacing: 8,
              runSpacing: 4,
              children: [
                TextButton(onPressed: _close, child: Text(finder.busy ? 'Stop' : 'Close')),
                if (!finder.busy) TextButton(onPressed: finder.phone.openApp, child: const Text('Open Song Find')),
                if (!finder.busy && song == null) FilledButton(onPressed: finder.listen, child: const Text('Try again')),
                if (song != null && finder.noctorium)
                  FilledButton(
                    onPressed: () async {
                      await finder.openInNoctorium(song);
                      await finder.phone.close();
                    },
                    child: const Text('Open in Noctorium'),
                  ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}
