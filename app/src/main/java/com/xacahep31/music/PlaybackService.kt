package com.xacahep31.music

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

class PlaybackService : MediaSessionService() {

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var titleView: TextView? = null
    private var playPauseButton: ImageButton? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val exo = ExoPlayer.Builder(this).build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updateOverlayUi()
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    updateOverlayUi()
                }
            })
        }
        player = exo
        mediaSession = MediaSession.Builder(this, exo).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW_OVERLAY -> showMiniOverlay()
            ACTION_HIDE_OVERLAY -> removeMiniOverlay()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showMiniOverlay() {
        if (overlayView != null || !Settings.canDrawOverlays(this)) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 14, 14, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6141418"))
                cornerRadius = 36f
                setStroke(2, Color.parseColor("#55FFFFFF"))
            }
        }

        val trackTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = 340
            text = currentTitle()
        }

        val toggleBtn = ImageButton(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setColorFilter(Color.WHITE)
            setImageResource(
                if (player?.isPlaying == true) android.R.drawable.ic_media_pause
                else android.R.drawable.ic_media_play
            )
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else p.play()
            }
        }

        val closeBtn = ImageButton(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setColorFilter(Color.parseColor("#FFFF6B6B"))
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setOnClickListener { removeMiniOverlay() }
        }

        container.addView(trackTitle)
        container.addView(toggleBtn)
        container.addView(closeBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 32
            y = 180
        }

        var initialX = 0
        var initialY = 0
        var downX = 0f
        var downY = 0f

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    downX = event.rawX
                    downY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - downX).toInt()
                    params.y = initialY + (event.rawY - downY).toInt()
                    windowManager?.updateViewLayout(container, params)
                    true
                }
                else -> false
            }
        }

        titleView = trackTitle
        playPauseButton = toggleBtn
        overlayView = container
        windowManager?.addView(container, params)
    }

    private fun updateOverlayUi() {
        titleView?.text = currentTitle()
        playPauseButton?.setImageResource(
            if (player?.isPlaying == true) android.R.drawable.ic_media_pause
            else android.R.drawable.ic_media_play
        )
    }

    private fun currentTitle(): String {
        return player?.currentMediaItem?.mediaMetadata?.title?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: "XACAHEP31music"
    }

    private fun removeMiniOverlay() {
        overlayView?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        overlayView = null
        titleView = null
        playPauseButton = null
    }

    override fun onDestroy() {
        removeMiniOverlay()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        player = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_SHOW_OVERLAY = "com.xacahep31.music.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "com.xacahep31.music.HIDE_OVERLAY"
    }
}
