package com.example.cleantv.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import coil.dispose
import coil.load
import coil.request.CachePolicy
import com.example.cleantv.databinding.ActivityPlayerBinding
import kotlin.math.abs

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private lateinit var gestureDetector: GestureDetector

    private var channelNames: List<String> = emptyList()
    private var channelUrls: List<String> = emptyList()
    private var channelGroups: List<String> = emptyList()
    private var channelLogos: List<String> = emptyList()
    private var channelNow: List<String> = emptyList()
    private var channelNext: List<String> = emptyList()
    private var channelNowStarts: LongArray = LongArray(0)
    private var channelNowEnds: LongArray = LongArray(0)

    private var currentIndex: Int = 0
    private var isTvDevice: Boolean = false
    private var hasAutoRetried: Boolean = false
    private var resizeModeIdx: Int = 0
    private var controlsVisible: Boolean = false
    private var isLandscapeLocked: Boolean = false

    private val numberBuffer = StringBuilder()

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideControlsRunnable = Runnable {
        setControlsVisible(false)
    }
    private val autoRetryRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            playIndex(currentIndex, isRetry = true)
        }
    }
    private val commitNumberRunnable = Runnable {
        val num = numberBuffer.toString().toIntOrNull()
        numberBuffer.setLength(0)
        binding.numberHud.visibility = View.GONE
        if (num != null && num in 1..channelUrls.size) {
            playIndex(num - 1)
        }
    }

    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
        AspectRatioFrameLayout.RESIZE_MODE_FILL
    )
    private val resizeLabels = arrayOf("Fit", "Zoom", "Fill")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        isTvDevice = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

        channelNames = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_NAMES).orEmpty()
        channelUrls = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_URLS).orEmpty()
        channelGroups = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_GROUPS).orEmpty()
        channelLogos = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_LOGOS).orEmpty()
        channelNow = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_NOW).orEmpty()
        channelNext = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_NEXT).orEmpty()
        channelNowStarts = intent.getLongArrayExtra(MainActivity.EXTRA_CHANNEL_NOW_START) ?: LongArray(0)
        channelNowEnds = intent.getLongArrayExtra(MainActivity.EXTRA_CHANNEL_NOW_END) ?: LongArray(0)
        currentIndex = intent.getIntExtra(MainActivity.EXTRA_CHANNEL_INDEX, 0)
            .coerceIn(0, (channelUrls.size - 1).coerceAtLeast(0))

        if (channelUrls.isEmpty()) {
            finish()
            return
        }

        isLandscapeLocked = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        enterImmersiveMode()
        setupControls()
        setupGestures()
    }

    override fun onStart() {
        super.onStart()
        initPlayer()
        playIndex(currentIndex)
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun setupControls() {
        if (isTvDevice) {
            binding.btnRotate.visibility = View.GONE
        }

        binding.btnBack.setOnClickListener { finish() }

        binding.btnResize.setOnClickListener {
            resizeModeIdx = (resizeModeIdx + 1) % resizeModes.size
            binding.playerView.resizeMode = resizeModes[resizeModeIdx]
            binding.btnResize.text = resizeLabels[resizeModeIdx]
            scheduleHideControls()
        }

        binding.btnRotate.setOnClickListener {
            isLandscapeLocked = !isLandscapeLocked
            requestedOrientation = if (isLandscapeLocked) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            scheduleHideControls()
        }

        binding.btnPrev.setOnClickListener {
            playIndex(currentIndex - 1)
        }

        binding.btnNext.setOnClickListener {
            playIndex(currentIndex + 1)
        }

        binding.btnRetry.setOnClickListener {
            playIndex(currentIndex, isRetry = true)
        }

        binding.btnErrorNext.setOnClickListener {
            playIndex(currentIndex + 1)
        }
    }

    private fun setupGestures() {
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setControlsVisible(!controlsVisible)
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val diffY = e2.y - e1.y
                val diffX = e2.x - e1.x
                if (abs(diffY) > abs(diffX) && abs(diffY) > 100f && abs(velocityY) > 200f) {
                    if (diffY < 0) {
                        // Swipe UP -> next channel
                        playIndex(currentIndex + 1)
                    } else {
                        // Swipe DOWN -> previous channel
                        playIndex(currentIndex - 1)
                    }
                    return true
                }
                return false
            }
        })

        binding.playerView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
        }
    }

    private fun initPlayer() {
        if (player != null) return
        // Balanced buffers for fast channel zapping and smooth playback on both TV & mobile
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                15_000, // minBufferMs
                50_000, // maxBufferMs
                1_500,  // bufferForPlaybackMs (fast start)
                3_000   // bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                binding.loadingSpinner.visibility =
                    if (playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (playbackState == Player.STATE_READY) {
                    binding.errorBox.visibility = View.GONE
                    hasAutoRetried = false
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!hasAutoRetried) {
                    hasAutoRetried = true
                    binding.loadingSpinner.visibility = View.VISIBLE
                    uiHandler.removeCallbacks(autoRetryRunnable)
                    uiHandler.postDelayed(autoRetryRunnable, 2_000)
                    return
                }
                binding.loadingSpinner.visibility = View.GONE
                binding.errorBox.visibility = View.VISIBLE
                binding.errorText.text =
                    "Stream unavailable (${error.errorCodeName}).\nRetry ya Next Channel dabayein."
                setControlsVisible(true)
            }
        })
        binding.playerView.player = exo
        player = exo
    }

    private fun releasePlayer() {
        uiHandler.removeCallbacks(hideControlsRunnable)
        uiHandler.removeCallbacks(autoRetryRunnable)
        uiHandler.removeCallbacks(commitNumberRunnable)
        binding.bannerLogo.dispose()
        binding.playerView.player = null
        player?.release()
        player = null
    }

    private fun playIndex(index: Int, isRetry: Boolean = false) {
        if (channelUrls.isEmpty()) return
        uiHandler.removeCallbacks(autoRetryRunnable)
        if (!isRetry) {
            hasAutoRetried = false
        }
        currentIndex = ((index % channelUrls.size) + channelUrls.size) % channelUrls.size
        val url = channelUrls[currentIndex]

        binding.errorBox.visibility = View.GONE
        binding.loadingSpinner.visibility = View.VISIBLE
        updateBannerContent()
        setControlsVisible(true)

        player?.apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
        }
    }

    private fun updateBannerContent() {
        val name = channelNames.getOrElse(currentIndex) { "Channel ${currentIndex + 1}" }
        val group = channelGroups.getOrElse(currentIndex) { "" }
        val logoUrl = channelLogos.getOrElse(currentIndex) { "" }
        val now = channelNow.getOrElse(currentIndex) { "" }
        val next = channelNext.getOrElse(currentIndex) { "" }
        val startMs = channelNowStarts.getOrElse(currentIndex) { 0L }
        val endMs = channelNowEnds.getOrElse(currentIndex) { 0L }

        binding.bannerTitle.text = "${currentIndex + 1}. $name"
        binding.bannerSubtitle.text = group

        binding.bannerLogoFallback.text = ChannelInitials.fromName(name)
        binding.bannerLogoFallback.visibility = View.VISIBLE
        if (logoUrl.startsWith("https://", ignoreCase = true)) {
            binding.bannerLogo.visibility = View.INVISIBLE
            binding.bannerLogo.load(logoUrl) {
                size(128, 128)
                crossfade(false)
                memoryCachePolicy(CachePolicy.ENABLED)
                diskCachePolicy(CachePolicy.ENABLED)
                listener(
                    onSuccess = { _, _ ->
                        binding.bannerLogo.visibility = View.VISIBLE
                        binding.bannerLogoFallback.visibility = View.GONE
                    },
                    onError = { _, _ ->
                        binding.bannerLogo.visibility = View.INVISIBLE
                        binding.bannerLogoFallback.visibility = View.VISIBLE
                    }
                )
            }
        } else {
            binding.bannerLogo.dispose()
            binding.bannerLogo.setImageDrawable(null)
            binding.bannerLogo.visibility = View.INVISIBLE
        }

        if (now.isNotBlank()) {
            binding.bannerNow.text = now
            binding.bannerNow.visibility = View.VISIBLE
            val nowMs = System.currentTimeMillis()
            if (endMs > startMs && nowMs in startMs..endMs) {
                val pct = (((nowMs - startMs) * 100L) / (endMs - startMs)).toInt().coerceIn(0, 100)
                binding.bannerProgress.progress = pct
                binding.bannerProgress.visibility = View.VISIBLE
            } else {
                binding.bannerProgress.visibility = View.GONE
            }
        } else {
            binding.bannerNow.visibility = View.GONE
            binding.bannerProgress.visibility = View.GONE
        }

        if (next.isNotBlank()) {
            binding.bannerNext.text = next
            binding.bannerNext.visibility = View.VISIBLE
        } else {
            binding.bannerNext.visibility = View.GONE
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        val vis = if (visible) View.VISIBLE else View.GONE
        binding.channelBanner.visibility = vis
        binding.topControls.visibility = if (visible && !isTvDevice) View.VISIBLE else View.GONE
        uiHandler.removeCallbacks(hideControlsRunnable)
        if (visible && binding.errorBox.visibility != View.VISIBLE) {
            scheduleHideControls()
        }
    }

    private fun scheduleHideControls() {
        uiHandler.removeCallbacks(hideControlsRunnable)
        uiHandler.postDelayed(hideControlsRunnable, 4500)
    }

    private fun handleDigitKey(digit: Int) {
        if (numberBuffer.length >= 4) return
        numberBuffer.append(digit)
        binding.numberHud.text = "Ch ${numberBuffer}_"
        binding.numberHud.visibility = View.VISIBLE
        uiHandler.removeCallbacks(commitNumberRunnable)
        uiHandler.postDelayed(commitNumberRunnable, 1100)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
                handleDigitKey(event.keyCode - KeyEvent.KEYCODE_0)
                return true
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    playIndex(currentIndex - 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    playIndex(currentIndex + 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (numberBuffer.isNotEmpty()) {
                        uiHandler.removeCallbacks(commitNumberRunnable)
                        commitNumberRunnable.run()
                        return true
                    }
                    if (binding.errorBox.visibility == View.VISIBLE) {
                        val focusId = currentFocus?.id
                        if (focusId == binding.btnRetry.id || focusId == binding.btnErrorNext.id) {
                            return super.dispatchKeyEvent(event)
                        }
                        playIndex(currentIndex, isRetry = true)
                    } else {
                        setControlsVisible(!controlsVisible)
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
