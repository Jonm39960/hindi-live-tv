package com.example.cleantv.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import com.example.cleantv.databinding.ActivityPlayerBinding

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null

    private var channelNames: List<String> = emptyList()
    private var channelUrls: List<String> = emptyList()
    private var channelGroups: List<String> = emptyList()
    private var channelNow: List<String> = emptyList()
    private var channelNext: List<String> = emptyList()
    private var currentIndex: Int = 0

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideBannerRunnable = Runnable {
        binding.channelBanner.visibility = View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        channelNames = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_NAMES).orEmpty()
        channelUrls = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_URLS).orEmpty()
        channelGroups = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_GROUPS).orEmpty()
        channelNow = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_NOW).orEmpty()
        channelNext = intent.getStringArrayListExtra(MainActivity.EXTRA_CHANNEL_NEXT).orEmpty()
        currentIndex = intent.getIntExtra(MainActivity.EXTRA_CHANNEL_INDEX, 0)
            .coerceIn(0, (channelUrls.size - 1).coerceAtLeast(0))

        if (channelUrls.isEmpty()) {
            finish()
            return
        }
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

    private fun initPlayer() {
        if (player != null) return
        // Balanced buffers for fast channel zapping and smooth playback on Android TV
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                15_000, // minBufferMs
                50_000, // maxBufferMs
                1_500,  // bufferForPlaybackMs (fast start)
                3_000   // bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                binding.loadingSpinner.visibility =
                    if (playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (playbackState == Player.STATE_READY) {
                    binding.errorText.visibility = View.GONE
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                binding.loadingSpinner.visibility = View.GONE
                binding.errorText.visibility = View.VISIBLE
                binding.errorText.text =
                    "Stream unavailable (${error.errorCodeName}). Press UP/DOWN to switch or OK to retry."
            }
        })
        binding.playerView.player = exo
        player = exo
    }

    private fun releasePlayer() {
        uiHandler.removeCallbacks(hideBannerRunnable)
        binding.playerView.player = null
        player?.release()
        player = null
    }

    private fun playIndex(index: Int) {
        if (channelUrls.isEmpty()) return
        currentIndex = ((index % channelUrls.size) + channelUrls.size) % channelUrls.size
        val url = channelUrls[currentIndex]

        binding.errorText.visibility = View.GONE
        binding.loadingSpinner.visibility = View.VISIBLE
        showBannerForCurrent()

        player?.apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
        }
    }

    private fun showBannerForCurrent() {
        val name = channelNames.getOrElse(currentIndex) { "Channel ${currentIndex + 1}" }
        val group = channelGroups.getOrElse(currentIndex) { "" }
        val now = channelNow.getOrElse(currentIndex) { "" }
        val next = channelNext.getOrElse(currentIndex) { "" }

        binding.bannerTitle.text = "${currentIndex + 1}. $name"
        binding.bannerSubtitle.text = group

        if (now.isNotBlank()) {
            binding.bannerNow.text = now
            binding.bannerNow.visibility = View.VISIBLE
        } else {
            binding.bannerNow.visibility = View.GONE
        }

        if (next.isNotBlank()) {
            binding.bannerNext.text = next
            binding.bannerNext.visibility = View.VISIBLE
        } else {
            binding.bannerNext.visibility = View.GONE
        }

        binding.channelBanner.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideBannerRunnable)
        uiHandler.postDelayed(hideBannerRunnable, 4500)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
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
                    if (binding.errorText.visibility == View.VISIBLE) {
                        playIndex(currentIndex)
                    } else {
                        showBannerForCurrent()
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
