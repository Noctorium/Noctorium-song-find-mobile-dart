package app.noctorium.songfind

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import kotlin.math.ceil

/**
 * Records for the few seconds asked for, then stops itself: the microphone, or what the phone is playing.
 *
 * Both happen in a foreground service, with a notification counting down for as long as it lasts, so that
 * listening goes on when the listener switches to the app playing the song. Android cuts an app that is not
 * on screen off from the microphone unless a foreground service of the microphone kind holds it; and it only
 * lets an app record another's sound through a media projection, from Android 14 only inside a foreground
 * service of the media-projection kind that is already running when the projection is made.
 *
 * After listening to what the phone plays, the projection is kept for [KEEP_MS], with a Stop button in the
 * notification: Android's "share your screen" question needs a screen of Song Find's own on top, which pauses the
 * app playing the song (TikTok stops its video), so every search but the first in that time skips it.
 */
class CaptureService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SHARING) {
            stopSharing()
            return START_NOT_STICKY
        }
        val request = pending
        if (intent == null || request == null) {
            if (kept == null) stopSelf()
            return START_NOT_STICKY
        }
        pending = null
        val playback = request.playback
        main.removeCallbacksAndMessages(null)
        goForeground(playback, request.seconds)

        // The notification counts down with the recording, at most a few times a second.
        var lastShown = 0L
        val progress: (Float, Float) -> Unit = { level, fraction ->
            request.progress(level, fraction)
            val now = SystemClock.elapsedRealtime()
            if (now - lastShown > 400 || fraction >= 1f) {
                lastShown = now
                showProgress(playback, request.seconds, fraction)
            }
        }
        val recorder = Recorder(request.seconds, progress)
        Companion.recorder = recorder

        if (!playback) {
            Thread {
                val outcome = runCatching { recorder.recordMicrophone() }
                Companion.recorder = null
                request.done(outcome)
                finish()
            }.start()
            return START_NOT_STICKY
        }

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection: MediaProjection? = kept ?: request.data?.let { data ->
            runCatching { manager.getMediaProjection(request.resultCode, data) }.getOrNull()
        }
        if (projection == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Companion.recorder = null
            request.done(Result.failure(IllegalStateException("Android did not hand over what the phone is playing.")))
            finish()
            return START_NOT_STICKY
        }
        if (projection !== kept) {
            // Android 14 wants to be told who to tell when the projection ends, before anything is captured.
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    ended = projection
                    Companion.recorder?.stop()
                    if (kept === projection) {
                        kept = null
                        finish()
                    }
                }
            }, main)
        }

        if (request.keepOnly) {
            kept = projection
            Companion.recorder = null
            request.done(Result.success(ByteArray(0)))
            finish()
            return START_NOT_STICKY
        }

        Thread {
            val outcome = runCatching { recorder.recordPlayback(projection) }
            // A projection that failed, or that Android ended meanwhile, is not kept for the next search.
            if (outcome.isSuccess && ended !== projection) {
                kept = projection
            } else {
                runCatching { projection.stop() }
                kept = null
            }
            Companion.recorder = null
            request.done(outcome)
            finish()
        }.start()
        return START_NOT_STICKY
    }

    private fun notification(playback: Boolean, seconds: Int, fraction: Float): Notification {
        val left = ceil(seconds * (1 - fraction)).toInt().coerceAtLeast(0)
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this))
        // Android 12 and later hold a foreground service's notification back for ten seconds unless told
        // otherwise, which is about as long as the whole countdown.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder
            .setContentTitle(if (playback) "Listening to what's playing · ${seconds}s" else "Listening to the room · ${seconds}s")
            .setContentText(if (fraction >= 1f) "Asking who knows the song…" else "${left}s left")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setProgress(100, (fraction * 100).toInt(), false)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    /** Between searches, while the projection is kept: what it is for, and how to end it at once. */
    private fun ready(): Notification {
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP_SHARING),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this))
        return builder
            .setContentTitle("Ready to hear what's playing")
            .setContentText(
                if (keepUntilStopped) "Until you press Stop, so the power button hears what plays"
                else "For ${KEEP_MS / 60_000} minutes, so the next search doesn't ask to share the screen again",
            )
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    private fun stopSharing() {
        kept?.let { runCatching { it.stop() } }
        kept = null
        finish()
    }

    private fun goForeground(playback: Boolean, seconds: Int) {
        val notifications = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // The quiet channel the countdown used to have, left over from an earlier version.
            runCatching { notifications.deleteNotificationChannel("listening") }
            notifications.createNotificationChannel(
                // Default, silent: in the status bar while it counts down, where the quiet "low" kept it out of sight.
                NotificationChannel(CHANNEL, "Listening", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Shown while Song Find listens, counting down the seconds."
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
            )
        }
        val notification = notification(playback, seconds, 0f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // A kept projection needs its kind kept too, or Android ends it when the microphone is used.
            val type = when {
                playback -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                kept != null -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION, notification, type)
        } else {
            startForeground(NOTIFICATION, notification)
        }
    }

    private fun showProgress(playback: Boolean, seconds: Int, fraction: Float) {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(playback, seconds, fraction))
        }
    }

    /** Stops, or with a projection kept, waits [KEEP_MS] for the next search. */
    private fun finish() {
        main.post {
            if (kept != null) {
                runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION, ready()) }
                // One countdown at a time; none with "Keep hearing the phone's sound" on, only Stop ends it.
                main.removeCallbacksAndMessages(null)
                if (!keepUntilStopped) main.postDelayed(::stopSharing, KEEP_MS)
                return@post
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
            stopSelf()
        }
    }

    private val main = Handler(Looper.getMainLooper())

    private class Request(
        val playback: Boolean,
        val resultCode: Int,
        /** The media projection's grant; null for the microphone, and for a projection already kept. */
        val data: Intent?,
        val seconds: Int,
        val progress: (Float, Float) -> Unit,
        val done: (Result<ByteArray>) -> Unit,
        /** Only keep the grant, for the power button's card to listen with; nothing is recorded. */
        val keepOnly: Boolean = false,
    )

    companion object {
        /** "countdown", not the old "listening": a channel's importance is fixed once it exists. */
        private const val CHANNEL = "countdown"
        private const val NOTIFICATION = 27
        private const val ACTION_STOP_SHARING = "app.noctorium.songfind.STOP_SHARING"
        private const val KEEP_MS = 10 * 60_000L

        /** The "Keep hearing the phone's sound" setting, as the last search said: the share kept until Stop. */
        @Volatile
        var keepUntilStopped = false

        @Volatile
        private var pending: Request? = null

        /** The projection from the last "share your screen", while it is kept. */
        @Volatile
        private var kept: MediaProjection? = null

        /** The last projection Android ended, so that it is not kept. */
        @Volatile
        private var ended: MediaProjection? = null

        /** Whether what the phone plays can be heard now, without asking Android again. */
        fun sharing() = kept != null

        /** What the phone plays, through the projection kept from the last time. */
        fun startKept(
            context: Context,
            seconds: Int,
            progress: (Float, Float) -> Unit,
            done: (Result<ByteArray>) -> Unit,
        ) = start(context, Request(true, 0, null, seconds, progress, done))

        @Volatile
        private var recorder: Recorder? = null

        /** What the phone plays, with the grant Android's question gave. */
        fun startPlayback(
            context: Context,
            resultCode: Int,
            data: Intent,
            seconds: Int,
            progress: (Float, Float) -> Unit,
            done: (Result<ByteArray>) -> Unit,
        ) = start(context, Request(true, resultCode, data, seconds, progress, done))

        /** Keeps the grant Android's question gave, recording nothing, so the next search uses it. */
        fun keepShare(context: Context, resultCode: Int, data: Intent, done: (Result<ByteArray>) -> Unit) =
            start(context, Request(true, resultCode, data, 1, { _, _ -> }, done, keepOnly = true))

        /** The microphone. */
        fun startMicrophone(
            context: Context,
            seconds: Int,
            progress: (Float, Float) -> Unit,
            done: (Result<ByteArray>) -> Unit,
        ) = start(context, Request(false, 0, null, seconds, progress, done))

        private fun start(context: Context, request: Request) {
            pending = request
            val intent = Intent(context, CaptureService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop() {
            recorder?.stop()
        }
    }
}
