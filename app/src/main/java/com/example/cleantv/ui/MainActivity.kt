package com.example.cleantv.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    private var isEpgLoading: Boolean = false
    private var hasInitializedOnce: Boolean = false

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    companion object {
        const val CATEGORY_ALL = "All"
        const val CATEGORY_FAVORITES = "Favorites"
        const val EXTRA_CHANNEL_INDEX = "channel_index"
        const val EXTRA_CHANNEL_NAMES = "channel_names"
        const val EXTRA_CHANNEL_URLS = "channel_urls"
        const val EXTRA_CHANNEL_GROUPS = "channel_groups"
        const val EXTRA_CHANNEL_NOW = "channel_now"
        const val EXTRA_CHANNEL_NEXT = "channel_next"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = PlaylistRepository(applicationContext)
        epgRepository = EpgRepository(applicationContext)
        setupLists()
        setupControls()
        reloadChannels()

        lifecycleScope.launch {
            epgRepository.loadCachedIfNeeded()
            if (epgRepository.getEpgChannelCount() > 0) {
                updateFilteredList()
            }
            if (epgRepository.getEpgUrl().isBlank()) {
                loadDefaultEpg(isAutoLoad = true)
            } else if (epgRepository.getEpgChannelCount() == 0 || epgRepository.isCacheStale()) {
                refreshEpgInBackground(isAutoLoad = true)
            }
        }

        if (allChannels.isEmpty() && repository.getSourceUrl().isBlank()) {
            loadHindiPlaylist(isAutoLoad = true)
        }
        hasInitializedOnce = true
    }

    override fun onResume() {
        super.onResume()
        if (hasInitializedOnce && allChannels.isNotEmpty() && epgRepository.getEpgChannelCount() > 0) {
            updateFilteredList()
        }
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
            binding.serverBanner.text = "Setup Server: http://$ip:${server.port}   |   PIN: ${server.pin}"
        } else {
            binding.serverBanner.text = "Setup Server unavailable (port 8080 busy)"
        }
    }

    private fun stopLocalServer() {
        webServer?.stop()
        webServer = null
    }

    private fun setupLists() {
        categoryAdapter = CategoryAdapter { category ->
            selectedCategory = category
            submitCategories()
            updateFilteredList()
        }
        binding.categoryList.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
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
            itemAnimator = null
            adapter = channelAdapter
        }
    }

    private fun setupControls() {
        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                searchDebounceJob?.cancel()
                searchDebounceJob = lifecycleScope.launch {
                    delay(150)
                    updateFilteredList()
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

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
                    if (!isAutoLoad) {
                        Toast.makeText(
                            this@MainActivity,
                            "EPG load failed: ${err.message ?: "Check internet connection"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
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
        val favorites = repository.getFavorites()
        val nowMillis = System.currentTimeMillis()
        val filtered = allChannels.filter { ch ->
            val categoryMatch = when (selectedCategory) {
                CATEGORY_ALL -> true
                CATEGORY_FAVORITES -> favorites.contains(ch.id)
                else -> ch.group == selectedCategory
            }
            val queryMatch = searchQuery.isBlank() ||
                ch.name.contains(searchQuery, ignoreCase = true) ||
                ch.group.contains(searchQuery, ignoreCase = true)
            categoryMatch && queryMatch
        }

        var epgMatched = 0
        val rows = filtered.mapIndexed { idx, ch ->
            val nn = epgRepository.getNowNext(ch.tvgId, ch.name, nowMillis)
            val nowLabel = when {
                nn.now != null -> {
                    epgMatched++
                    val start = timeFormat.format(Date(nn.now.startMillis))
                    val end = timeFormat.format(Date(nn.now.endMillis))
                    "Now ($start-$end): ${nn.now.title}"
                }
                nn.next != null -> {
                    epgMatched++
                    val start = timeFormat.format(Date(nn.next.startMillis))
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

        channelAdapter.submitList(rows)
        binding.channelCount.text = when {
            isEpgLoading -> "${rows.size} channels · EPG loading..."
            epgMatched > 0 -> "${rows.size} channels · EPG: $epgMatched"
            else -> "${rows.size} channels"
        }
        binding.emptyState.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        binding.channelList.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun launchPlayer(rows: List<ChannelRow>, startIndex: Int) {
        if (rows.isEmpty()) return
        val nowMillis = System.currentTimeMillis()
        val nowList = ArrayList<String>(rows.size)
        val nextList = ArrayList<String>(rows.size)
        rows.forEach { row ->
            val nn = epgRepository.getNowNext(row.channel.tvgId, row.channel.name, nowMillis)
            nowList.add(nn.now?.let { "Now: ${it.title} (${timeFormat.format(Date(it.startMillis))}-${timeFormat.format(Date(it.endMillis))})" }.orEmpty())
            nextList.add(nn.next?.let { "Next: ${it.title} (${timeFormat.format(Date(it.startMillis))})" }.orEmpty())
        }

        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(EXTRA_CHANNEL_INDEX, startIndex.coerceIn(0, rows.lastIndex))
            putStringArrayListExtra(EXTRA_CHANNEL_NAMES, ArrayList(rows.map { it.channel.name }))
            putStringArrayListExtra(EXTRA_CHANNEL_URLS, ArrayList(rows.map { it.channel.streamUrl }))
            putStringArrayListExtra(EXTRA_CHANNEL_GROUPS, ArrayList(rows.map { it.channel.group }))
            putStringArrayListExtra(EXTRA_CHANNEL_NOW, nowList)
            putStringArrayListExtra(EXTRA_CHANNEL_NEXT, nextList)
        }
        startActivity(intent)
    }
}
