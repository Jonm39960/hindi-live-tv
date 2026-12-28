package com.example.cleantv.ui

import android.app.UiModeManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.cleantv.R
import com.example.cleantv.data.Channel
import com.example.cleantv.data.EpgRepository
import com.example.cleantv.data.PlaylistRepository
import com.example.cleantv.data.PresetPlaylists
import com.example.cleantv.databinding.ActivityMainBinding
import com.example.cleantv.server.LocalWebServer
import com.example.cleantv.update.AppUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: PlaylistRepository
    private lateinit var epgRepository: EpgRepository
    private var webServer: LocalWebServer? = null

    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var channelAdapter: ChannelAdapter

    private var allChannels: List<Channel> = emptyList()
    private var selectedCategory: String = CATEGORY_ALL
    private var searchQuery: String = ""
    private var searchDebounceJob: Job? = null
    private var filterJob: Job? = null
    private var isEpgLoading: Boolean = false
    private var hasInitializedOnce: Boolean = false
    private var isTwoPane: Boolean = false
    private var isTvDevice: Boolean = false
    private var currentServerUrl: String = ""

    companion object {
        const val CATEGORY_ALL = "All"
        const val CATEGORY_FAVORITES = "Favorites"
        private const val STATE_CATEGORY = "state_category"
        private const val STATE_SEARCH = "state_search"

        const val EXTRA_CHANNEL_INDEX = "channel_index"
        const val EXTRA_CHANNEL_NAMES = "channel_names"
        const val EXTRA_CHANNEL_URLS = "channel_urls"
        const val EXTRA_CHANNEL_GROUPS = "channel_groups"
        const val EXTRA_CHANNEL_LOGOS = "channel_logos"
        const val EXTRA_CHANNEL_NOW = "channel_now"
        const val EXTRA_CHANNEL_NEXT = "channel_next"
        const val EXTRA_CHANNEL_NOW_START = "channel_now_start"
        const val EXTRA_CHANNEL_NOW_END = "channel_now_end"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        isTwoPane = resources.getBoolean(R.bool.is_two_pane)
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        isTvDevice = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

        if (savedInstanceState != null) {
            selectedCategory = savedInstanceState.getString(STATE_CATEGORY, CATEGORY_ALL)
            searchQuery = savedInstanceState.getString(STATE_SEARCH, "")
        }

        repository = PlaylistRepository(applicationContext)
        epgRepository = EpgRepository(applicationContext)
        setupLists()
        setupControls()

        if (searchQuery.isNotEmpty()) {
            binding.searchInput.setText(searchQuery)
            binding.searchInput.setSelection(searchQuery.length)
        }

        reloadChannels()

        lifecycleScope.launch {
            epgRepository.loadCachedIfNeeded()
            if (epgRepository.getEpgChannelCount() > 0) {
                updateFilteredList()
            }
            val savedUrl = epgRepository.getEpgUrl()
            val upgradeFromFallback = epgRepository.needsParserUpgrade() &&
                (savedUrl.isBlank() || savedUrl == PresetPlaylists.HINDI_EPG_FALLBACK.url)
            if (savedUrl.isBlank() || upgradeFromFallback) {
                loadDefaultEpg(isAutoLoad = true)
            } else if (epgRepository.getEpgChannelCount() == 0 || epgRepository.isCacheStale() || epgRepository.needsParserUpgrade()) {
                refreshEpgInBackground(isAutoLoad = true)
            }
        }

        if (allChannels.isEmpty() && repository.getSourceUrl().isBlank()) {
            loadHindiPlaylist(isAutoLoad = true)
        }

        // Silent background check for newer GitHub Releases APK
        AppUpdater.checkForUpdates(this, manual = false)
        hasInitializedOnce = true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_CATEGORY, selectedCategory)
        outState.putString(STATE_SEARCH, searchQuery)
    }

    override fun onResume() {
        super.onResume()
        if (hasInitializedOnce && allChannels.isNotEmpty() && epgRepository.getEpgChannelCount() > 0) {
            updateFilteredList()
        }
        // Automatically check every 15 min when returning to the app
        AppUpdater.checkForUpdates(this, manual = false)
    }

    override fun onStart() {
        super.onStart()
        startLocalServer()
    }

    override fun onStop() {
        super.onStop()
        stopLocalServer()
    }

    private fun startLocalServer() {
        if (webServer != null) return
        val server = LocalWebServer(repository, epgRepository, port = 8080) {
            runOnUiThread {
                reloadChannels()
                Toast.makeText(this, "TV data updated from local server", Toast.LENGTH_SHORT).show()
            }
        }
        val started = server.start()
        if (started) {
            webServer = server
            val ip = LocalWebServer.getLanIpAddress()
            currentServerUrl = "http://$ip:${server.port}"
            binding.serverBanner.text = if (isTwoPane) {
                "Setup Server: $currentServerUrl   |   PIN: ${server.pin}"
            } else {
                "Setup: $currentServerUrl  ·  PIN: ${server.pin}"
            }
        } else {
            currentServerUrl = ""
            binding.serverBanner.text = "Setup Server unavailable (port 8080 busy)"
        }
    }

    private fun stopLocalServer() {
        webServer?.stop()
        webServer = null
    }

    private fun setupLists() {
        categoryAdapter = CategoryAdapter(isHorizontal = !isTwoPane) { category ->
            selectedCategory = category
            submitCategories()
            updateFilteredList()
        }
        binding.categoryList.apply {
            layoutManager = LinearLayoutManager(
                this@MainActivity,
                if (isTwoPane) LinearLayoutManager.VERTICAL else LinearLayoutManager.HORIZONTAL,
                false
            )
            setHasFixedSize(true)
            itemAnimator = null
            adapter = categoryAdapter
        }

        channelAdapter = ChannelAdapter(
            onPlay = { _, index ->
                launchPlayer(channelAdapter.currentList, index)
            },
            onToggleFavorite = { channel ->
                val added = repository.toggleFavorite(channel.id)
                val msg = if (added) "Added to Favorites" else "Removed from Favorites"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                updateFilteredList()
            }
        )
        binding.channelList.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            setHasFixedSize(true)
            setItemViewCacheSize(20)
            itemAnimator = null
            adapter = channelAdapter
        }
    }

    private fun setupControls() {
        // Show current app version and allow manual update check anytime
        binding.versionBadge.text = "v${AppUpdater.getCurrentVersionName(this)}"
        binding.versionBadge.setOnClickListener {
            AppUpdater.checkForUpdates(this, manual = true)
        }

        // Tap server banner on phone/tablet to copy setup URL
        binding.serverBanner.setOnClickListener {
            if (currentServerUrl.isNotBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Setup URL", currentServerUrl))
                Toast.makeText(this, "Copied $currentServerUrl", Toast.LENGTH_SHORT).show()
            }
        }

        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val next = s?.toString()?.trim().orEmpty()
                if (next == searchQuery) return
                searchQuery = next
                searchDebounceJob?.cancel()
                searchDebounceJob = lifecycleScope.launch {
                    delay(120)
                    updateFilteredList()
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        binding.searchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard(v)
                searchDebounceJob?.cancel()
                updateFilteredList()
                true
            } else {
                false
            }
        }

        binding.loadHindiButton.setOnClickListener {
            loadHindiPlaylist(isAutoLoad = false)
        }

        binding.refreshButton.setOnClickListener {
            lifecycleScope.launch {
                val res = repository.refreshFromSavedUrl()
                isEpgLoading = true
                updateFilteredList()
                val epgRes = epgRepository.refreshSaved()
                isEpgLoading = false
                reloadChannels()
                res.fold(
                    onSuccess = {
                        val matched = epgRepository.countMatchedChannels(it)
                        val epgSuffix = if (epgRes.isSuccess) " · EPG: $matched live" else " · EPG failed"
                        Toast.makeText(
                            this@MainActivity,
                            "Refreshed ${it.size} channels$epgSuffix",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onFailure = {
                        if (epgRes.isSuccess) {
                            val matched = epgRepository.countMatchedChannels(allChannels)
                            Toast.makeText(
                                this@MainActivity,
                                "EPG refreshed ($matched channels matched)",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(
                                this@MainActivity,
                                it.message ?: "Load Hindi TV button dabayein ya browser se playlist add karein",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
            }
        }

        // Tap channelCount to inspect EPG status / error details if any
        binding.channelCount.setOnClickListener {
            val err = epgRepository.getLastError()
            val msg = if (err.isNotBlank()) {
                "EPG Error: $err"
            } else {
                "EPG feed: ${epgRepository.getEpgChannelCount()} channels (${epgRepository.getEpgUrl().ifBlank { "not set" }})"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }

        if (!isTvDevice && !isTwoPane) {
            binding.hintLabel.text = "Tap to play · Tap ★ to favorite"
        }
    }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
        view.clearFocus()
    }

    private fun loadDefaultEpg(isAutoLoad: Boolean) {
        if (isEpgLoading) return
        isEpgLoading = true
        updateFilteredList()
        lifecycleScope.launch {
            val res = epgRepository.loadDefaultWithFallback()
            isEpgLoading = false
            res.fold(
                onSuccess = {
                    updateFilteredList()
                    val matched = epgRepository.countMatchedChannels(allChannels)
                    if (matched > 0 || !isAutoLoad) {
                        Toast.makeText(
                            this@MainActivity,
                            "EPG loaded ($matched channels matched)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onFailure = { err ->
                    updateFilteredList()
                    val msg = epgRepository.getLastError().ifBlank { err.message ?: "Check internet" }
                    Toast.makeText(
                        this@MainActivity,
                        "EPG error: $msg",
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
        }
    }

    private fun refreshEpgInBackground(isAutoLoad: Boolean) {
        if (isEpgLoading) return
        isEpgLoading = true
        updateFilteredList()
        lifecycleScope.launch {
            val res = epgRepository.refreshSaved()
            isEpgLoading = false
            updateFilteredList()
            res.onFailure { err ->
                if (!isAutoLoad) {
                    Toast.makeText(
                        this@MainActivity,
                        "EPG refresh failed: ${err.message ?: "Check internet"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun loadHindiPlaylist(isAutoLoad: Boolean) {
        binding.loadHindiButton.isEnabled = false
        binding.emptyState.text = "Hindi channels loading from iptv-org..."
        lifecycleScope.launch {
            val res = repository.saveFromUrl(PresetPlaylists.HINDI.url)
            binding.loadHindiButton.isEnabled = true
            res.fold(
                onSuccess = { list ->
                    reloadChannels()
                    Toast.makeText(this@MainActivity, "Loaded ${list.size} Hindi channels", Toast.LENGTH_SHORT).show()
                },
                onFailure = { err ->
                    binding.emptyState.text = getString(R.string.empty_playlist_hint)
                    if (!isAutoLoad) {
                        Toast.makeText(
                            this@MainActivity,
                            "Load failed: ${err.message ?: "Check internet connection"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            )
        }
    }

    private fun buildCategories(): List<String> {
        val groups = allChannels.map { it.group }.distinct().sorted()
        return listOf(CATEGORY_ALL, CATEGORY_FAVORITES) + groups
    }

    private fun submitCategories() {
        val cats = buildCategories()
        if (selectedCategory !in cats) selectedCategory = CATEGORY_ALL
        categoryAdapter.submitList(cats.map { CategoryRow(it, it == selectedCategory) })
    }

    private fun reloadChannels() {
        allChannels = repository.getChannels()
        submitCategories()
        updateFilteredList()
    }

    private fun updateFilteredList() {
        val channelsSnapshot = allChannels
        val categorySnapshot = selectedCategory
        val querySnapshot = searchQuery
        val loadingSnapshot = isEpgLoading
        val favorites = repository.getFavorites()

        filterJob?.cancel()
        filterJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
                val nowMillis = System.currentTimeMillis()
                val filtered = channelsSnapshot.filter { ch ->
                    val categoryMatch = when (categorySnapshot) {
                        CATEGORY_ALL -> true
                        CATEGORY_FAVORITES -> favorites.contains(ch.id)
                        else -> ch.group == categorySnapshot
                    }
                    val queryMatch = querySnapshot.isBlank() ||
                        ch.name.contains(querySnapshot, ignoreCase = true) ||
                        ch.group.contains(querySnapshot, ignoreCase = true)
                    categoryMatch && queryMatch
                }

                var epgMatched = 0
                val rows = filtered.mapIndexed { idx, ch ->
                    val nn = epgRepository.getNowNext(ch.tvgId, ch.name, nowMillis)
                    val nowLabel = when {
                        nn.now != null -> {
                            epgMatched++
                            val start = timeFmt.format(Date(nn.now.startMillis))
                            val end = timeFmt.format(Date(nn.now.endMillis))
                            "Now ($start-$end): ${nn.now.title}"
                        }
                        nn.next != null -> {
                            epgMatched++
                            val start = timeFmt.format(Date(nn.next.startMillis))
                            "Next ($start): ${nn.next.title}"
                        }
                        else -> null
                    }
                    ChannelRow(
                        channel = ch,
                        number = idx + 1,
                        isFavorite = favorites.contains(ch.id),
                        nowLabel = nowLabel
                    )
                }
                Pair(rows, epgMatched)
            }

            val (rows, epgMatched) = result
            val epgErr = epgRepository.getLastError()
            channelAdapter.submitList(rows)
            binding.channelCount.text = when {
                loadingSnapshot -> "${rows.size} channels · EPG loading..."
                epgMatched > 0 -> "${rows.size} channels · EPG: $epgMatched"
                epgErr.isNotBlank() -> "${rows.size} ch · EPG err"
                else -> "${rows.size} channels"
            }
            binding.emptyState.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            binding.channelList.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun launchPlayer(rows: List<ChannelRow>, startIndex: Int) {
        if (rows.isEmpty()) return
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val nowMillis = System.currentTimeMillis()
        val nowList = ArrayList<String>(rows.size)
        val nextList = ArrayList<String>(rows.size)
        val startList = LongArray(rows.size)
        val endList = LongArray(rows.size)

        rows.forEachIndexed { idx, row ->
            val nn = epgRepository.getNowNext(row.channel.tvgId, row.channel.name, nowMillis)
            if (nn.now != null) {
                nowList.add("Now: ${nn.now.title} (${timeFmt.format(Date(nn.now.startMillis))}-${timeFmt.format(Date(nn.now.endMillis))})")
                startList[idx] = nn.now.startMillis
                endList[idx] = nn.now.endMillis
            } else {
                nowList.add("")
            }
            nextList.add(nn.next?.let { "Next: ${it.title} (${timeFmt.format(Date(it.startMillis))})" }.orEmpty())
        }

        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(EXTRA_CHANNEL_INDEX, startIndex.coerceIn(0, rows.lastIndex))
            putStringArrayListExtra(EXTRA_CHANNEL_NAMES, ArrayList(rows.map { it.channel.name }))
            putStringArrayListExtra(EXTRA_CHANNEL_URLS, ArrayList(rows.map { it.channel.streamUrl }))
            putStringArrayListExtra(EXTRA_CHANNEL_GROUPS, ArrayList(rows.map { it.channel.group }))
            putStringArrayListExtra(EXTRA_CHANNEL_LOGOS, ArrayList(rows.map { it.channel.logoUrl.orEmpty() }))
            putStringArrayListExtra(EXTRA_CHANNEL_NOW, nowList)
            putStringArrayListExtra(EXTRA_CHANNEL_NEXT, nextList)
            putExtra(EXTRA_CHANNEL_NOW_START, startList)
            putExtra(EXTRA_CHANNEL_NOW_END, endList)
        }
        startActivity(intent)
    }
}
