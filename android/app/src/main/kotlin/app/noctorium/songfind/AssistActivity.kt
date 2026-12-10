package app.noctorium.songfind

import io.flutter.embedding.android.FlutterActivityLaunchConfigs.BackgroundMode

/**
 * What holding the power button opens once Song Find is the phone's assistant: a card at the foot of whatever was on
 * the screen, saying the song is being found and then which song it is, rather than the whole app. Dart's
 * `assistMain` draws it; the channel is [MainActivity]'s, so it listens the same way.
 */
class AssistActivity : MainActivity() {
    override fun getDartEntrypointFunctionName() = "assistMain"

    override fun getBackgroundMode() = BackgroundMode.transparent
}
