package com.sleeptube

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch
import kotlin.math.abs

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    private lateinit var playerView: PlayerView
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingIntent: Intent? = null
    private var leftPipAt = 0L

    // ---- TV / kids style: swipe left/right between videos, thick progress bar always on top ----
    private lateinit var tvBar: ThickBarView
    private var tvMode = false
    private val barHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val barTick = object : Runnable {
        override fun run() {
            val c = controller
            val dur = c?.duration ?: C.TIME_UNSET
            tvBar.fraction = if (c != null && dur > 0) c.currentPosition.toFloat() / dur else 0f
            barHandler.postDelayed(this, 500)
        }
    }
    private var swipeIgnored = false
    private val swipeDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null || swipeIgnored) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                val minDist = 80 * resources.displayMetrics.density
                if (abs(dx) < minDist || abs(dx) < 2 * abs(dy) || abs(vx) < 500) return false
                val c = controller ?: return false
                // Right-to-left app: the next video comes from the left, like turning a page.
                if (dx > 0) {
                    if (c.hasNextMediaItem()) c.seekToNextMediaItem()
                } else {
                    if (c.hasPreviousMediaItem()) c.seekToPreviousMediaItem()
                }
                c.play()
                return true
            }
        })
    }

    /** Returns true when this event finished a swipe to another video. */
    private fun onTvTouch(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            // Dragging the seek bar must not count as a swipe to another video.
            val bar = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_progress)
            swipeIgnored = false
            if (playerView.isControllerFullyVisible && bar != null && bar.isShown) {
                val r = android.graphics.Rect()
                bar.getGlobalVisibleRect(r)
                val pad = (32 * resources.displayMetrics.density).toInt()
                r.inset(0, -pad)
                swipeIgnored = r.contains(ev.rawX.toInt(), ev.rawY.toInt())
            }
        }
        return swipeDetector.onTouchEvent(ev)
    }

    /** Reads the UI style; shows / hides the thick bar. */
    private fun applyTvMode() {
        tvMode = Prefs.tvMode
        val show = tvMode && !isInPictureInPictureMode
        tvBar.visibility = if (show) View.VISIBLE else View.GONE
        barHandler.removeCallbacks(barTick)
        if (show) barHandler.post(barTick)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        SleepTimer.ensureStarted()

        playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
            setShowNextButton(true)
            setShowPreviousButton(true)
            setShowFastForwardButton(true)
            setShowRewindButton(true)
            setShowSubtitleButton(false)
            setShowShuffleButton(false)
            controllerAutoShow = true
        }
        tvBar = ThickBarView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (10 * resources.displayMetrics.density).toInt(), Gravity.TOP
            )
        }
        val root = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (tvMode && !isInPictureInPictureMode && onTvTouch(ev) &&
                    ev.actionMasked == MotionEvent.ACTION_UP
                ) {
                    // A swipe to another video: don't let the lifted finger also toggle the controls.
                    ev.action = MotionEvent.ACTION_CANCEL
                }
                return super.dispatchTouchEvent(ev)
            }
        }
        root.addView(playerView)
        root.addView(tvBar)
        setContentView(root)
        // Keep the controller (seek bar + buttons) inside the safe area: it must never sit under
        // the navigation bar / cutout, whether the bars are currently hidden or shown on swipe.
        // The video itself stays edge to edge.
        ViewCompat.setOnApplyWindowInsetsListener(playerView) { _, insets ->
            applyControllerInsets(insets)
            insets
        }
        goImmersive()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (controller?.isPlaying == true && enterPip()) return
                closeSelf()
            }
        })

        lifecycleScope.launch { SleepTimer.expired.collect { closeSelf() } }
        lifecycleScope.launch { SleepTimer.closed.collect { closeSelf() } }

        pendingIntent = intent
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val c = try { future.get() } catch (_: Exception) { null } ?: return@addListener
            if (isDestroyed) {
                c.release()
                return@addListener
            }
            controller = c
            playerView.player = c
            c.addListener(playerListener)
            // A previous PlayerActivity may have turned video off when it went away.
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) setVideoEnabled(true)
            pendingIntent?.let { handleSelection(it) }
            pendingIntent = null
            updatePipParams()
            updateKeepScreenOn()
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (controller != null) handleSelection(intent) else pendingIntent = intent
    }

    private fun handleSelection(intent: Intent) {
        val c = controller ?: return
        val uris = intent.getStringArrayListExtra(EXTRA_URIS) ?: return
        val titles = intent.getStringArrayListExtra(EXTRA_TITLES) ?: arrayListOf()
        val index = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, (uris.size - 1).coerceAtLeast(0))
        // Consume extras so a recreate doesn't restart the selection.
        intent.removeExtra(EXTRA_URIS)
        if (uris.isEmpty()) return
        val target = uris[index]

        val currentIds = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }
        val sameItem = c.currentMediaItem?.mediaId == target
        val usable = c.playbackState == Player.STATE_READY || c.playbackState == Player.STATE_BUFFERING
        if (sameItem && usable && currentIds == uris) {
            c.play()
            return
        }

        // Save where we were on the previous item before replacing the list.
        val cur = c.currentMediaItem
        if (cur != null && usable) {
            Prefs.savePosition(cur.mediaId, c.currentPosition, c.duration.coerceAtLeast(0L))
        }
        val start = if (sameItem && usable) c.currentPosition else Prefs.startPosition(target)

        val items = uris.mapIndexed { i, u -> PlaybackService.mediaItemOf(u, titles.getOrNull(i) ?: "") }
        // Lets the service append files that land in this folder later (auto-advance keeps going).
        PlaybackService.sourceDir = intent.getStringExtra(EXTRA_DIR)?.ifEmpty { null }
        PlaybackService.sourceSet = intent.hasExtra(EXTRA_DIR)
        c.setMediaItems(items, index, start)
        c.prepare()
        c.play()
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePipParams()
            updateKeepScreenOn()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            updatePipParams()
        }
    }

    private fun updateKeepScreenOn() {
        if (controller?.isPlaying == true) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ------------------------------------------------------------------ PiP

    private fun aspectRatio(): Rational {
        val vs = controller?.videoSize
        if (vs == null || vs.width <= 0 || vs.height <= 0) return Rational(16, 9)
        val r = (vs.width * vs.pixelWidthHeightRatio / vs.height).coerceIn(1f / 2.39f, 2.39f)
        return Rational((r * 1000).toInt(), 1000)
    }

    private fun pipParams(): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(aspectRatio())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setAutoEnterEnabled(controller?.isPlaying == true)
            b.setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    private fun updatePipParams() {
        try { setPictureInPictureParams(pipParams()) } catch (_: Exception) {}
    }

    private fun enterPip(): Boolean {
        if (!packageManager.hasSystemFeature("android.software.picture_in_picture")) return false
        return try {
            playerView.useController = false
            playerView.hideController()
            enterPictureInPictureMode(pipParams())
        } catch (_: Exception) {
            playerView.useController = true
            false
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // API 31+ uses setAutoEnterEnabled instead.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && controller?.isPlaying == true) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        playerView.useController = !isInPictureInPictureMode
        applyTvMode()
        ViewCompat.getRootWindowInsets(playerView)?.let { applyControllerInsets(it) }
        ViewCompat.requestApplyInsets(playerView)
        SleepTimer.playerInPip = isInPictureInPictureMode
        if (!isInPictureInPictureMode) SleepTimer.playerLeftPipAt = android.os.SystemClock.elapsedRealtime()
        if (isInPictureInPictureMode) {
            playerView.hideController()
        } else if (lifecycle.currentState == Lifecycle.State.CREATED) {
            // Left PiP while stopped => the user dismissed the PiP window.
            onPipDismissed()
        } else {
            leftPipAt = android.os.SystemClock.elapsedRealtime()
            goImmersive()
        }
    }

    override fun onStart() {
        super.onStart()
        setVideoEnabled(true)
        applyTvMode()
    }

    /**
     * Battery: with no visible surface (screen locked, app in background, player closed while
     * audio continues) ExoPlayer would keep decoding video into a placeholder surface. Turning
     * the video track type off stops that; turning it back on re-selects the video track at the
     * current position (no position jump). PiP keeps video.
     */
    private fun setVideoEnabled(enabled: Boolean) {
        val c = controller ?: return
        if (!c.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) return
        val p = c.trackSelectionParameters
        val isDisabled = C.TRACK_TYPE_VIDEO in p.disabledTrackTypes
        if (isDisabled == !enabled) return
        c.trackSelectionParameters = p.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
            .build()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isInPictureInPictureMode) setVideoEnabled(false)
        barHandler.removeCallbacks(barTick)
        // Fallback for devices that report the PiP mode change before onStop on dismissal.
        if (!isInPictureInPictureMode && leftPipAt != 0L &&
            android.os.SystemClock.elapsedRealtime() - leftPipAt < 1500
        ) onPipDismissed()
    }

    override fun onResume() {
        super.onResume()
        leftPipAt = 0L
        SleepTimer.playerLeftPipAt = 0L
    }

    private fun onPipDismissed() {
        controller?.pause()
        closeSelf()
    }

    private fun applyControllerInsets(insets: WindowInsetsCompat) {
        val ctrl = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_controller) ?: return
        if (isInPictureInPictureMode) {
            ctrl.setPadding(0, 0, 0, 0)
            return
        }
        val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
        val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        (tvBar.layoutParams as? FrameLayout.LayoutParams)?.let {
            if (it.topMargin != cut.top || it.leftMargin != cut.left || it.rightMargin != cut.right) {
                it.setMargins(cut.left, cut.top, cut.right, 0)
                tvBar.layoutParams = it
            }
        }
        ctrl.setPadding(
            maxOf(bars.left, cut.left), maxOf(bars.top, cut.top),
            maxOf(bars.right, cut.right), maxOf(bars.bottom, cut.bottom)
        )
    }

    private fun goImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isInPictureInPictureMode) goImmersive()
    }

    private fun closeSelf() {
        if (isFinishing) return
        SleepTimer.markPlayerSelfFinish()
        finishAndRemoveTask()
    }

    override fun onDestroy() {
        SleepTimer.playerInPip = false
        if (!isChangingConfigurations) setVideoEnabled(false)
        barHandler.removeCallbacks(barTick)
        controller?.removeListener(playerListener)
        playerView.player = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URIS = "uris"
        const val EXTRA_TITLES = "titles"
        const val EXTRA_INDEX = "index"
        const val EXTRA_DIR = "dir"

        fun start(ctx: Context, items: List<VideoItem>, index: Int) {
            val i = Intent(ctx, PlayerActivity::class.java)
                .putStringArrayListExtra(EXTRA_URIS, ArrayList(items.map { it.key }))
                .putStringArrayListExtra(EXTRA_TITLES, ArrayList(items.map { it.title }))
                .putExtra(EXTRA_INDEX, index)
                .putExtra(EXTRA_DIR, items.getOrNull(index)?.dir ?: "")
            ctx.startActivity(i)
        }
    }
}

/** Thick progress bar for the TV / kids style (filled part in amber; follows RTL). */
class ThickBarView(ctx: Context) : View(ctx) {
    private val track = android.graphics.Paint().apply { color = 0x55FFFFFF }
    private val fill = android.graphics.Paint().apply { color = 0xFFFFC107.toInt() }

    var fraction: Float = 0f
        set(v) {
            val n = v.coerceIn(0f, 1f)
            if (n != field) { field = n; invalidate() }
        }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, track)
        val f = w * fraction
        if (layoutDirection == View.LAYOUT_DIRECTION_RTL) canvas.drawRect(w - f, 0f, w, h, fill)
        else canvas.drawRect(0f, 0f, f, h, fill)
    }
}
