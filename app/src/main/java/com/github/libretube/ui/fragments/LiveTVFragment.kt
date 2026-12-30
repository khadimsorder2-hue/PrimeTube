package com.github.libretube.ui.fragments

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.libretube.R
import com.github.libretube.databinding.FragmentLiveTvBinding
import com.github.libretube.helpers.LiveTvHealthChecker
import com.github.libretube.helpers.LiveTvHealthChecker.ChannelHealth
import com.github.libretube.helpers.LiveTvHelper
import com.github.libretube.helpers.ThemeHelper
import com.github.libretube.ui.activities.LiveTVPlayerActivity
import com.github.libretube.ui.adapters.LiveTVAdapter
import com.github.libretube.ui.models.LiveChannel
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PrimeTube: Live TV tab - plays the IPTV playlist channels in a numbered 3-column grid.
 * Supports instant channel search, category filtering, channel health checking with
 * "Working only" filter, favorites, and multiple playlist sources (M3U / M3U8 / JSON / SAF).
 */
class LiveTVFragment : Fragment(R.layout.fragment_live_tv) {

    private var _binding: FragmentLiveTvBinding? = null
    private val binding get() = _binding!!
    private var loaded = false

    /** PrimeTube: picked local playlist file (persisted read permission). */
    private var pickedFileUri: Uri? = null

    /** PrimeTube: weak reference to the active Add Source dialog's link input. */
    private var activeSourceLinkInput: WeakReference<EditText>? = null

    /** PrimeTube: active background channel health probe job. */
    private var healthJob: Job? = null

    private val filePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val uri = result.data?.data ?: return@registerForActivityResult
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            pickedFileUri = uri
            activeSourceLinkInput?.get()?.setText(uri.lastPathSegment ?: uri.toString())
        }

    private val adapter = LiveTVAdapter(
        onClick = { channel, _ ->
            // PrimeTube: resolve the index from the FULL list - the grid may be
            // sorted/filtered, so the adapter position is not the index
            val ctx = context
            if (ctx != null) {
                startActivity(
                    Intent(ctx, LiveTVPlayerActivity::class.java)
                        .putExtra(
                            LiveTVPlayerActivity.EXTRA_INDEX,
                            fullChannels.indexOfFirst { it.url == channel.url }
                        )
                        .putExtra(LiveTVPlayerActivity.EXTRA_NAME, channel.name)
                        .putExtra(LiveTVPlayerActivity.EXTRA_URL, channel.url)
                        .putExtra(LiveTVPlayerActivity.EXTRA_LOGO, channel.logo)
                )
            }
        },
        onFavoriteToggle = { channel -> toggleFavorite(channel) }
    )

    private var fullChannels: List<LiveChannel> = emptyList()

    /** PrimeTube: active category filter (null = All), search query, and health filter. */
    private var selectedCategory: String? = null
    private var searchQuery: String = ""
    private var workingOnly: Boolean = false
    private var currentHealthMap: Map<String, ChannelHealth> = emptyMap()

    /** PrimeTube: star toggle - re-sorts so favorites move to the top. */
    private fun toggleFavorite(channel: LiveChannel) {
        val context = context ?: return
        LiveTvHelper.toggleFavorite(context, channel.name)
        adapter.setFavorites(LiveTvHelper.getFavoriteNames(context))
        adapter.submitList(sortedFilteredChannels())
    }

    /** PrimeTube: favorites/recent ordering + active category + working-only + instant search. */
    private fun sortedFilteredChannels(): List<LiveChannel> {
        val context = context ?: return fullChannels
        var list = LiveTvHelper.sortChannels(context, fullChannels)
        if (workingOnly && currentHealthMap.isNotEmpty()) {
            list = list.filter { currentHealthMap[it.url] != ChannelHealth.DEAD }
        }
        val category = selectedCategory
        if (category != null) {
            list = list.filter { it.group == category }
        }
        val query = searchQuery.trim()
        if (query.isNotEmpty()) {
            list = list.filter {
                it.name.contains(query, ignoreCase = true) ||
                    it.group?.contains(query, ignoreCase = true) == true
            }
        }
        return list
    }

    private fun refreshHealthState() {
        val ctx = context?.applicationContext ?: return
        currentHealthMap = LiveTvHealthChecker.snapshot(ctx)
        adapter.setHealthMap(currentHealthMap)
        if (fullChannels.isNotEmpty()) {
            adapter.submitList(sortedFilteredChannels())
            updateSourceSubtitle()
        }
    }

    private fun updateSourceSubtitle() {
        val ctx = context ?: return
        val b = _binding ?: return
        if (fullChannels.isEmpty()) {
            b.liveSourceSubtitle.isVisible = false
            return
        }
        val activeSource = LiveTvHelper.getActiveSource(ctx)
        val visibleCount = if (workingOnly && currentHealthMap.isNotEmpty()) {
            fullChannels.count { currentHealthMap[it.url] != ChannelHealth.DEAD }
        } else {
            fullChannels.size
        }
        b.liveSourceSubtitle.text = getString(
            R.string.prime_live_channel_count,
            activeSource.name,
            visibleCount
        )
        b.liveSourceSubtitle.isVisible = true
    }

    /** PrimeTube: pill category chips from the channel groups of the playlist. */
    private fun buildCategoryChips() {
        val context = context ?: return
        val categories = fullChannels.mapNotNull { it.group?.trim()?.takeIf { g -> g.isNotBlank() } }
            .groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.take(12)
            .map { it.key }
            .sorted()
        val b = _binding ?: return
        b.liveCategories.removeAllViews()
        b.liveCategoriesScroll.isVisible = fullChannels.isNotEmpty()
        if (categories.isEmpty()) return

        fun addChip(label: String, category: String?, checked: Boolean) {
            val chip = Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = checked
                chipCornerRadius = resources.displayMetrics.density * 100f
                setTextAppearanceResource(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
                setOnClickListener { _ ->
                    selectedCategory = category
                    adapter.submitList(sortedFilteredChannels())
                }
            }
            b.liveCategories.addView(chip)
        }

        addChip(getString(R.string.prime_category_all), null, selectedCategory == null)
        categories.forEach { group -> addChip(group, group, selectedCategory == group) }
    }

    private fun startOrCancelHealthCheck() {
        val ctx = context ?: return
        if (healthJob?.isActive == true) {
            healthJob?.cancel()
            healthJob = null
            _binding?.liveHealthBanner?.isVisible = false
            toast(R.string.prime_health_cancelled)
            return
        }
        if (fullChannels.isEmpty()) return

        val appCtx = ctx.applicationContext
        val snapshotChannels = fullChannels.toList()
        val b = _binding ?: return
        b.liveHealthBanner.isVisible = true
        b.liveHealthProgress.max = snapshotChannels.size
        b.liveHealthProgress.progress = 0
        b.liveHealthText.text = getString(
            R.string.prime_health_checking,
            0,
            snapshotChannels.size,
            0,
            0
        )

        var lastUiUpdateMs = 0L
        healthJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val summary = LiveTvHealthChecker.checkAll(appCtx, snapshotChannels) { progress ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUiUpdateMs >= 180L || progress.checked == progress.total) {
                        lastUiUpdateMs = now
                        val latestMap = LiveTvHealthChecker.snapshot(appCtx)
                        launch(Dispatchers.Main) {
                            val bindingNow = _binding ?: return@launch
                            currentHealthMap = latestMap
                            adapter.setHealthMap(latestMap)
                            if (workingOnly) {
                                adapter.submitList(sortedFilteredChannels())
                                updateSourceSubtitle()
                            }
                            bindingNow.liveHealthProgress.progress = progress.checked
                            bindingNow.liveHealthText.text = getString(
                                R.string.prime_health_checking,
                                progress.checked,
                                progress.total,
                                progress.working,
                                progress.dead
                            )
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    val bindingNow = _binding ?: return@withContext
                    currentHealthMap = LiveTvHealthChecker.snapshot(appCtx)
                    adapter.setHealthMap(currentHealthMap)
                    adapter.submitList(sortedFilteredChannels())
                    updateSourceSubtitle()
                    bindingNow.liveHealthProgress.progress = summary.total
                    bindingNow.liveHealthText.text = getString(
                        R.string.prime_health_done,
                        summary.total,
                        summary.working,
                        summary.dead
                    )
                    bindingNow.liveHealthBanner.postDelayed({
                        _binding?.liveHealthBanner?.isVisible = false
                    }, 3500L)
                }
            } catch (_: CancellationException) {
                // User cancelled or view destroyed
            } finally {
                healthJob = null
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLiveTvBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // PrimeTube: fixed 3 cards per row, like a TV channel list
        binding.liveRecView.layoutManager = GridLayoutManager(requireContext(), 3)
        binding.liveRecView.adapter = adapter
        binding.liveRecView.addItemDecoration(spacingDecoration())

        binding.liveSwipe.setOnRefreshListener { loadChannels(forceRefresh = true) }
        binding.liveRetry.setOnClickListener { loadChannels(forceRefresh = true) }
        binding.liveSourcesBtn.setOnClickListener { showSourcesDialog() }
        binding.liveHealthBtn.setOnClickListener { startOrCancelHealthCheck() }
        binding.liveHealthCancel.setOnClickListener {
            healthJob?.cancel()
            healthJob = null
            binding.liveHealthBanner.isVisible = false
            toast(R.string.prime_health_cancelled)
        }

        // PrimeTube: persisted "Working only" filter chip
        val appCtx = requireContext().applicationContext
        workingOnly = LiveTvHealthChecker.isWorkingOnlyFilterEnabled(appCtx)
        currentHealthMap = LiveTvHealthChecker.snapshot(appCtx)
        adapter.setHealthMap(currentHealthMap)
        binding.liveWorkingOnlyChip.isChecked = workingOnly
        binding.liveWorkingOnlyChip.setOnCheckedChangeListener { _, isChecked ->
            workingOnly = isChecked
            LiveTvHealthChecker.setWorkingOnlyFilterEnabled(appCtx, isChecked)
            if (fullChannels.isNotEmpty()) {
                adapter.submitList(sortedFilteredChannels())
                updateSourceSubtitle()
            }
        }

        // PrimeTube: in-tab instant channel search
        binding.liveSearchInput.doAfterTextChanged { text ->
            searchQuery = text?.toString().orEmpty()
            binding.liveSearchClear.isVisible = searchQuery.isNotEmpty()
            if (fullChannels.isNotEmpty()) {
                adapter.submitList(sortedFilteredChannels())
            }
        }
        binding.liveSearchClear.setOnClickListener {
            binding.liveSearchInput.text?.clear()
        }

        loadChannels()
    }

    override fun onResume() {
        super.onResume()
        // Reflect any channels marked working or dead during live playback immediately
        refreshHealthState()
    }

    private fun spacingDecoration(): RecyclerView.ItemDecoration {
        val spacing = (resources.displayMetrics.density * 4).toInt()
        return object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: android.graphics.Rect,
                view: View,
                parent: RecyclerView,
                state: RecyclerView.State
            ) {
                outRect.set(spacing, spacing, spacing, spacing)
            }
        }
    }

    private fun loadChannels(forceRefresh: Boolean = false) {
        val context = context ?: return
        if (loaded && !forceRefresh) {
            updateSourceSubtitle()
            return
        }
        binding.liveProgress.isVisible = !loaded
        binding.liveError.isVisible = false
        binding.liveSwipe.isRefreshing = loaded

        viewLifecycleOwner.lifecycleScope.launch {
            val channels = runCatching {
                LiveTvHelper.fetchChannels(context.applicationContext, forceRefresh)
            }.getOrDefault(emptyList())

            // the fragment might be gone while the request is running
            val b = _binding ?: return@launch
            loaded = channels.isNotEmpty()
            fullChannels = channels
            if (selectedCategory != null &&
                fullChannels.none { it.group == selectedCategory }
            ) {
                // the new source may not have the previously chosen category
                selectedCategory = null
            }
            currentHealthMap = LiveTvHealthChecker.snapshot(context.applicationContext)
            adapter.setHealthMap(currentHealthMap)
            adapter.setFavorites(LiveTvHelper.getFavoriteNames(context.applicationContext))
            updateSourceSubtitle()
            buildCategoryChips()
            adapter.submitList(sortedFilteredChannels())
            b.liveSwipe.isRefreshing = false
            b.liveProgress.isVisible = false
            b.liveError.isVisible = channels.isEmpty()
            b.liveRecView.isVisible = channels.isNotEmpty()
            if (channels.isEmpty() && forceRefresh) {
                Toast.makeText(
                    requireContext(),
                    R.string.prime_source_load_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // ---------------- sources management ----------------

    /** PrimeTube: dialog listing every playlist source; tap = switch, trash = delete. */
    private fun showSourcesDialog() {
        val context = context ?: return
        val view = layoutInflater.inflate(R.layout.dialog_live_sources, null)
        val container = view.findViewById<LinearLayout>(R.id.sourcesContainer)
        val sources = LiveTvHelper.getSources(context)
        val activeId = LiveTvHelper.getActiveSource(context).id
        val primaryColor = ThemeHelper.getThemeColor(
            context,
            androidx.appcompat.R.attr.colorPrimary
        )

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.prime_sources_title)
            .setView(view)
            .setNegativeButton(R.string.prime_close, null)
            .create()

        sources.forEach { source ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(10), dp(4), dp(10))
                background = borderlessRipple(context)
            }

            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(TextView(context).apply {
                text = source.name
                setTextColor(
                    if (source.id == activeId) primaryColor
                    else ThemeHelper.getThemeColor(context, android.R.attr.textColorPrimary)
                )
                textSize = 14.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
            texts.addView(TextView(context).apply {
                text = typeLabel(source.type) + if (source.id == activeId) "  ·  " +
                    getString(R.string.prime_source_active) else ""
                textSize = 11.5f
                setTextColor(ThemeHelper.getThemeColor(context, android.R.attr.textColorSecondary))
            })
            row.addView(texts)

            if (source.id != LiveTvHelper.DEFAULT_SOURCE_ID) {
                row.addView(ImageButton(context).apply {
                    setImageResource(R.drawable.ic_trash)
                    background = borderlessRipple(context)
                    setColorFilter(ThemeHelper.getThemeColor(context, android.R.attr.textColorSecondary))
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    setOnClickListener {
                        LiveTvHelper.removeSource(context, source.id)
                        loaded = false
                        loadChannels(forceRefresh = true)
                        Toast.makeText(context, R.string.prime_source_deleted, Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    }
                })
            }

            row.setOnClickListener {
                LiveTvHelper.setActiveSource(context, source.id)
                loaded = false
                loadChannels(forceRefresh = true)
                dialog.dismiss()
            }
            container.addView(row)
        }

        view.findViewById<View>(R.id.btnPresetSources)?.setOnClickListener {
            dialog.dismiss()
            showPresetSourcesDialog()
        }

        view.findViewById<View>(R.id.btnAddSource).setOnClickListener {
            dialog.dismiss()
            showAddSourceDialog()
        }

        dialog.show()
    }

    /** PrimeTube: 1-tap curated GitHub public IPTV playlists picker (iptv-org/iptv & Free-TV/IPTV). */
    private fun showPresetSourcesDialog() {
        val context = context ?: return
        val presets = LiveTvHelper.GITHUB_PRESETS
        val labels = presets.map { it.name }.toTypedArray()
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.prime_github_iptv_presets)
            .setItems(labels) { _, which ->
                val preset = presets.getOrNull(which) ?: return@setItems
                val existing = LiveTvHelper.getSources(context)
                    .firstOrNull { it.uri.equals(preset.url, ignoreCase = true) }
                if (existing != null) {
                    LiveTvHelper.setActiveSource(context, existing.id)
                } else {
                    LiveTvHelper.addSource(context, preset.name, preset.type, preset.url)
                }
                loaded = false
                loadChannels(forceRefresh = true)
                toast(R.string.prime_source_added)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** PrimeTube: add a source - type toggle (M3U / M3U8 / JSON / FILE). */
    private fun showAddSourceDialog() {
        val context = context ?: return
        pickedFileUri = null
        val view = layoutInflater.inflate(R.layout.dialog_live_source_add, null)
        val typeGroup = view.findViewById<RadioGroup>(R.id.sourceTypeGroup)
        val nameEt = view.findViewById<EditText>(R.id.sourceName)
        val linkEt = view.findViewById<EditText>(R.id.sourceLink)
        val browseBtn = view.findViewById<View>(R.id.btnBrowse)
        val linkLabel = view.findViewById<TextView>(R.id.sourceLinkLabel)

        activeSourceLinkInput = WeakReference(linkEt)

        fun refreshForType() {
            val isFile = typeGroup.checkedRadioButtonId == R.id.rbFile
            browseBtn.isVisible = isFile
            linkLabel.setText(
                if (isFile) R.string.prime_source_file_label else R.string.prime_source_link
            )
            linkEt.hint = getString(
                when (typeGroup.checkedRadioButtonId) {
                    R.id.rbM3u8 -> R.string.prime_src_m3u8_hint
                    R.id.rbJson -> R.string.prime_src_json_hint
                    else -> R.string.prime_source_link_hint
                }
            )
        }
        typeGroup.setOnCheckedChangeListener { _, _ -> refreshForType() }

        browseBtn.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                addFlags(
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            runCatching { filePicker.launch(intent) }
                .onFailure { toast(R.string.prime_source_load_failed) }
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.prime_add_source)
            .setView(view)
            .setPositiveButton(R.string.prime_add) { _, _ ->
                val type = when (typeGroup.checkedRadioButtonId) {
                    R.id.rbM3u8 -> LiveTvHelper.TYPE_M3U8
                    R.id.rbJson -> LiveTvHelper.TYPE_JSON
                    R.id.rbFile -> LiveTvHelper.TYPE_FILE
                    else -> LiveTvHelper.TYPE_M3U
                }
                val uri = if (type == LiveTvHelper.TYPE_FILE) {
                    pickedFileUri?.toString().orEmpty()
                } else {
                    linkEt.text.toString().trim()
                }
                val ok = uri.isNotEmpty() &&
                    LiveTvHelper.addSource(context, nameEt.text.toString(), type, uri)
                if (ok) {
                    loaded = false
                    loadChannels(forceRefresh = true)
                    toast(R.string.prime_source_added)
                } else {
                    toast(R.string.prime_source_invalid)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { activeSourceLinkInput = null }
        dialog.show()
    }

    private fun typeLabel(type: String) = getString(
        when (type) {
            LiveTvHelper.TYPE_M3U8 -> R.string.prime_src_m3u8
            LiveTvHelper.TYPE_JSON -> R.string.prime_src_json
            LiveTvHelper.TYPE_FILE -> R.string.prime_src_file
            else -> R.string.prime_src_m3u
        }
    )

    private fun toast(resId: Int) {
        context?.let { Toast.makeText(it, resId, Toast.LENGTH_SHORT).show() }
    }

    private fun dp(value: Int): Int =
        (resources.displayMetrics.density * value).toInt()

    /** PrimeTube: theme-correct borderless ripple for programmatically built rows. */
    private fun borderlessRipple(context: android.content.Context): android.graphics.drawable.Drawable? {
        val value = android.util.TypedValue()
        context.theme.resolveAttribute(
            android.R.attr.selectableItemBackgroundBorderless, value, true
        )
        return ContextCompat.getDrawable(context, value.resourceId)
    }

    override fun onDestroyView() {
        healthJob?.cancel()
        healthJob = null
        _binding?.liveRecView?.adapter = null
        activeSourceLinkInput = null
        super.onDestroyView()
        _binding = null
    }
}
