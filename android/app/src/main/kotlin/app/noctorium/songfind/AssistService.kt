package app.noctorium.songfind

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.view.View
import android.view.WindowManager
import io.flutter.FlutterInjector
import io.flutter.embedding.android.FlutterTextureView
import io.flutter.embedding.android.FlutterView
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.File

/**
 * Song Find as the phone's assistant, the way Android's own assistants are: holding the power button shows the card in
 * the assistant's layer over whatever is on the screen. Unlike [AssistActivity], an activity on top, this does not
 * pause the app underneath, so a TikTok or a video goes on playing while its song is found.
 *
 * Android asks every assistant of this kind for a speech recognizer too; Song Find has none, and says so at once.
 */
class AssistService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        current = this
    }

    override fun onShutdown() {
        current = null
        super.onShutdown()
    }

    companion object {
        @Volatile
        private var current: AssistService? = null

        /** Opens the card again, which listens as it opens; false when Song Find is not the running assistant. */
        fun showCard(): Boolean = current?.runCatching { showSession(Bundle(), 0) }?.isSuccess == true
    }
}

class AssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistSession(this)
}

/** No speech recognition: every request ends at once, so whoever asked can fall back to another recognizer. */
class AssistRecognitionService : RecognitionService() {
    override fun onStartListening(intent: Intent?, listener: Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onCancel(listener: Callback?) {}

    override fun onStopListening(listener: Callback?) {}
}

/**
 * The card: Dart's `assistMain` (assist.dart) on an engine of its own, in a see-through view. It answers the same
 * channel as [MainActivity], for what the card uses; listening to what the phone plays, or a microphone not yet
 * allowed, needs an activity to ask, and is handed to [AssistActivity] as before.
 */
private class AssistSession(context: Context) : VoiceInteractionSession(context) {
    private val main = Handler(Looper.getMainLooper())
    private var engine: FlutterEngine? = null
    private var view: FlutterView? = null
    private lateinit var channel: MethodChannel
    private var recorder: Recorder? = null

    override fun onCreate() {
        super.onCreate()
        window.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        // TikTok, Reels and the like pause when their window loses focus (as with the notification shade pulled
        // down). The card takes no typing, so it never takes the focus: the video underneath goes on playing.
        window.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
    }

    override fun onCreateContentView(): View {
        val engine = FlutterEngine(context).also { engine = it }
        channel = MethodChannel(engine.dartExecutor.binaryMessenger, "noctorium/song-find")
        channel.setMethodCallHandler(::handle)
        engine.dartExecutor.executeDartEntrypoint(
            DartExecutor.DartEntrypoint(FlutterInjector.instance().flutterLoader().findAppBundlePath(), "assistMain"),
        )
        return FlutterView(context, FlutterTextureView(context)).also {
            it.attachToFlutterEngine(engine)
            view = it
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        engine?.lifecycleChannel?.appIsResumed()
    }

    override fun onHide() {
        super.onHide()
        recorder?.stop()
        finish()
    }

    override fun onDestroy() {
        recorder?.stop()
        view?.detachFromFlutterEngine()
        engine?.lifecycleChannel?.appIsDetached()
        engine?.destroy()
        engine = null
        super.onDestroy()
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "record" -> {
                val system = call.argument<String>("source") == "system"
                val allowed = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                val seconds = (call.argument<Int>("seconds") ?: 10).coerceIn(3, 20)
                val keepSharing = call.argument<Boolean>("keepSharing") == true
                CaptureService.keepUntilStopped = keepSharing
                val progress: (Float, Float) -> Unit = { level, fraction ->
                    main.post { channel.invokeMethod("progress", mapOf("level" to level.toDouble(), "fraction" to fraction.toDouble())) }
                }
                if (system && allowed && CaptureService.sharing()) {
                    // Shared within the last minutes: heard from here, with nothing on top of the app playing.
                    CaptureService.startKept(context, seconds, progress) { outcome ->
                        main.post {
                            outcome.fold(result::success) { result.error("record", it.message ?: "What the phone is playing could not be recorded.", null) }
                        }
                    }
                    return
                }
                // Asking to share the screen needs an activity on top, and that pauses the app playing (TikTok and the
                // like). So without a kept share the overlay listens with the microphone, which hears the speaker;
                // only "Keep hearing the phone's sound" asks, once, and keeps the share until Stop.
                if (!allowed || (system && keepSharing)) {
                    // Android asks those questions only of an activity: the card that is one, as before.
                    result.error("handed", "Opening Song Find to listen.", null)
                    runCatching { startAssistantActivity(Intent(context, AssistActivity::class.java).setAction(Intent.ACTION_ASSIST)) }
                    hide()
                    return
                }
                val recording = Recorder(seconds, progress)
                recorder = recording
                // Straight from the microphone: the card is on the screen, so Song Find may hear it without a service.
                Thread {
                    val outcome = runCatching { recording.recordMicrophone() }
                    main.post {
                        outcome.fold(result::success) { result.error("record", it.message ?: "The microphone could not be recorded.", null) }
                    }
                }.start()
            }
            "stop" -> {
                recorder?.stop()
                CaptureService.stop()
                result.success(null)
            }
            "systemAudioSupported" -> result.success(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            "updatesFolder" -> result.success(File(context.filesDir, "updates").apply { mkdirs() }.absolutePath)
            "openedToListen" -> result.success(false)
            "assistantHeld" -> result.success(true)
            "notificationsAllowed" -> result.success(true)
            "noctoriumInstalled" -> result.success(context.packageManager.getLaunchIntentForPackage("app.noctorium") != null)
            "openInNoctorium" -> {
                val send = Intent(Intent.ACTION_SEND)
                    .setPackage("app.noctorium")
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, call.argument<String>("text") ?: "")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                result.success(runCatching { context.startActivity(send) }.isSuccess)
            }
            "openApp" -> {
                runCatching { startAssistantActivity(Intent(context, MainActivity::class.java)) }
                result.success(null)
                hide()
            }
            "close" -> {
                result.success(null)
                hide()
            }
            // The card is on the screen: the notifications that say how a search went are for when it is not.
            else -> result.success(null)
        }
    }
}
