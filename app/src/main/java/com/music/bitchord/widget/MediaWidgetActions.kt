package com.music.bitchord.widget

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.music.bitchord.playback.ACTION_TOGGLE_FAVORITE
import com.music.bitchord.playback.ACTION_TOGGLE_SHUFFLE
import com.music.bitchord.playback.PlaybackService
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The widget's transport buttons.
 *
 * Playback is reached by **binding** the session, never by starting it. On tap,
 * [ACTION_TOGGLE] also pushes an immediate optimistic glyph flip via
 * [MediaWidget.pushToggleImmediate] so widgets feel instant, and waits briefly
 * if the service is still restoring its persisted queue before sending the command.
 * [PlaybackService.publishWidgetState] reconciles the authoritative state right after.
 */
class MediaWidgetActions : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action?.takeIf { it in ACTIONS } ?: return
        val app = context.applicationContext

        // Optimistic immediate visual response for Play/Pause taps so the widget
        // never looks stuck while the controller binds.
        if (action == ACTION_TOGGLE) {
            val snap = MediaWidgetSnapshot.load(app)
            if (snap.hasTrack) {
                MediaWidget.pushToggleImmediate(app, !snap.isPlaying)
            }
        }

        val pending = goAsync()
        val handler = Handler(Looper.getMainLooper())
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()

        val done = AtomicBoolean(false)
        var attachedController: MediaController? = null
        var timelineListener: Player.Listener? = null

        fun release() {
            if (!done.compareAndSet(false, true)) return
            timelineListener?.let { l -> attachedController?.removeListener(l) }
            timelineListener = null
            attachedController = null
            MediaController.releaseFuture(future)
            runCatching { pending.finish() }
        }

        future.addListener(
            {
                val controller = runCatching { future.get() }.getOrNull()
                if (controller == null) {
                    // Failed to connect — restore authoritative snapshot state.
                    MediaWidget.refresh(app)
                    release()
                    return@addListener
                }
                if (controller.mediaItemCount > 0) {
                    runCatching { controller.execute(app, action) }
                    handler.postDelayed(::release, SETTLE_MS)
                } else {
                    // Cold start: service may still be restoring its persisted queue.
                    // Wait briefly for the timeline to populate instead of dropping the tap.
                    attachedController = controller
                    val listener = object : Player.Listener {
                        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                            if (controller.mediaItemCount > 0 && !done.get()) {
                                controller.removeListener(this)
                                timelineListener = null
                                runCatching { controller.execute(app, action) }
                                handler.postDelayed(::release, SETTLE_MS)
                            }
                        }
                    }
                    timelineListener = listener
                    controller.addListener(listener)
                    handler.postDelayed({
                        if (timelineListener != null) {
                            // Queue genuinely empty — re-sync widget icon from real state.
                            MediaWidget.refresh(app)
                            release()
                        }
                    }, RESTORE_WAIT_MS)
                }
            },
            ContextCompat.getMainExecutor(app),
        )
        handler.postDelayed(::release, GIVE_UP_MS)
    }

    private fun MediaController.execute(app: Context, action: String) {
        if (mediaItemCount == 0) return
        when (action) {
            ACTION_TOGGLE -> {
                val shouldPause = playWhenReady && playbackState != Player.STATE_ENDED
                if (shouldPause) {
                    MediaWidget.pushToggleImmediate(app, false)
                    pause()
                } else {
                    MediaWidget.pushToggleImmediate(app, true)
                    if (playbackState == Player.STATE_ENDED) seekTo(0L)
                    prepareIfIdle()
                    play()
                }
            }
            ACTION_NEXT -> {
                seekToNextMediaItem()
                prepareIfIdle()
            }
            ACTION_PREVIOUS -> {
                seekToPreviousMediaItem()
                prepareIfIdle()
            }
            ACTION_LIKE -> sendCustomCommand(
                SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY),
                Bundle.EMPTY,
            )
            ACTION_SHUFFLE -> sendCustomCommand(
                SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY),
                Bundle.EMPTY,
            )
        }
    }

    private fun MediaController.prepareIfIdle() {
        if (playbackState == Player.STATE_IDLE) prepare()
    }

    companion object {

        const val ACTION_TOGGLE = "com.music.bitchord.widget.TOGGLE"
        const val ACTION_NEXT = "com.music.bitchord.widget.NEXT"
        const val ACTION_PREVIOUS = "com.music.bitchord.widget.PREVIOUS"
        const val ACTION_LIKE = "com.music.bitchord.widget.LIKE"
        const val ACTION_SHUFFLE = "com.music.bitchord.widget.SHUFFLE"

        fun pendingIntent(context: Context, action: String): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                REQUEST_BASE + ACTIONS.indexOf(action),
                Intent(context, MediaWidgetActions::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        private val ACTIONS =
            listOf(ACTION_TOGGLE, ACTION_NEXT, ACTION_PREVIOUS, ACTION_LIKE, ACTION_SHUFFLE)

        private const val REQUEST_BASE = 100
        private const val RESTORE_WAIT_MS = 2_500L
        private const val SETTLE_MS = 2_000L
        private const val GIVE_UP_MS = 7_000L
    }
}
