// MainActivity.kt v1.9.5 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-15T22:53:39+08:00
// desc: 连接列表卡片直接续播并收起侧栏，在主播放键显示加载和取消状态。

package net.tech30.pplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import net.tech30.pplayer.databinding.ActivityMainBinding

class MainActivity : Activity() {

    private lateinit var binding: ActivityMainBinding
    private var playback: PlaybackService? = null
    private val stage get() = binding.vinylView.parent as PlayerStage
    private val player get() = playback?.player
    private val repeatMode get() = playback?.repeatMode ?: RepeatMode.OFF
    private var serviceBound = false
    private var resumed = false
    private lateinit var library: Library
    private lateinit var trackAdapter: TrackAdapter
    private lateinit var playlistAdapter: PlaylistAdapter
    private lateinit var onlinePanel: OnlinePanel

    private var tablet: TabletLayout? = null
    private var sheetOpen = false
    /** 抽屉当前停在第二层（曲目页）还是第一层（列表清单）。 */
    private var onTrackPage = false
    private var onOnlinePage = false
    private var seeking = false
    private var isVinylSpinning = false
    private var lastRenderedPositionMs = -1
    /** 抽屉打开时刻，用于忽略「打开」那一下被补派成列表点击的幽灵事件。 */
    private var sheetOpenedAtMs = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ticker = Handler(Looper.getMainLooper())

    private enum class PickKind { Files, Folder }

    /**
     * 旧版 Android 在创建控件前应用本地语言。
     * @param newBase 系统提供的基础上下文
     * @return Unit，无额外异常
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    private val playbackConnection = object : ServiceConnection {
        /**
         * 连接现有播放或恢复与桌面组件共享的队列。
         * @param name 服务组件名
         * @param binder 同进程播放服务 Binder
         * @return Unit，无异常
         */
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val service = (binder as PlaybackService.LocalBinder).service
            playback = service
            service.onChanged = ::renderPlayback
            if (service.currentTrack == null) service.restore()
            else renderPlayback(null)
            if (tablet != null && service.currentTrack?.online != null) showOnlinePage()
        }

        /** @param name 已断开的服务组件名 */
        override fun onServiceDisconnected(name: ComponentName) {
            playback = null
            renderPlayback(null)
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateProgress()
            ticker.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    /** 初始化播放器并按最小宽度装配平板。@param savedInstanceState 系统页面状态 @return Unit，无额外异常。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        library = Library.get(this)
        wireControls()
        wireSheet()
        if (resources.configuration.smallestScreenWidthDp >= 600) {
            tablet = TabletLayout(binding).also { it.install() }
            binding.playlistButton.setOnClickListener {
                if (sheetOpen) closeSheet() else {
                    sheetOpen = true
                    binding.scrim.visibility = View.VISIBLE
                }
            }
            binding.localPlaylistTab.setOnClickListener { selectLocal(); showTrackPage() }
            sheetOpen = true
            binding.scrim.visibility = View.VISIBLE
            showTrackPage()
        } else if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            arrangeLandscapePhone()
        }
        renderState()
        serviceBound = bindService(Intent(this, PlaybackService::class.java), playbackConnection, Context.BIND_AUTO_CREATE)
    }

    /**
     * 手机横屏时将唱盘与两排控制并排摆放，保留独立的全屏列表。
     * @return Unit，复用已绑定控件，无额外异常。
     */
    private fun arrangeLandscapePhone() {
        val deck = stage.parent as LinearLayout
        val controls = binding.titleText.parent as LinearLayout
        deck.orientation = LinearLayout.HORIZONTAL
        deck.gravity = Gravity.CENTER_VERTICAL
        val width = resources.configuration.screenWidthDp
        val compact = width < 615 || resources.configuration.screenHeightDp < 350
        val controlWidth = maxOf(width * 59 / 100, if (compact) 292 else 356).coerceAtMost(width - 100)
        stage.layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
        stage.setPadding(dp(6),dp(6),dp(6),dp(24))
        controls.layoutParams = LinearLayout.LayoutParams(dp(controlWidth), -2)
        controls.setPadding(dp(12), dp(6), dp(12), dp(6))
        val size = dp(if (compact) 48 else 58)
        binding.playPauseButton.layoutParams = LinearLayout.LayoutParams(size, size)
        val inset = (size - dp(28)) / 2
        binding.playPauseButton.setPadding(inset, inset, inset, inset)
        if (compact) {
            for (button in listOf(binding.previousButton, binding.nextButton)) {
                button.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                button.setPadding(dp(10), dp(10), dp(10), dp(10))
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // region 播放控制

    private val audioPermission = android.Manifest.permission.RECORD_AUDIO

    /** 检查音频会话采样权限。@return 是否获准，无异常 */
    private fun canVisualize() = android.os.Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(audioPermission) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** 连接播放控制，仅首次切换频谱时请求采样授权。返回 Unit，无异常。 */
    private fun wireControls() {
        stage.onSwitch = {
            val prefs = getPreferences(MODE_PRIVATE)
            if (stage.spectrum && android.os.Build.VERSION.SDK_INT >= 23 && !canVisualize() &&
                !prefs.getBoolean("askedVisualizer", false)) {
                prefs.edit().putBoolean("askedVisualizer", true).apply()
                requestPermissions(arrayOf(audioPermission), 4103)
            }
            if (resumed) syncVinylAnimation()
        }
        binding.playPauseButton.setOnClickListener {
            val service = playback ?: return@setOnClickListener
            if (service.queue.isEmpty) {
                setStatus(getString(R.string.empty_list_cannot_play))
                return@setOnClickListener
            }
            service.toggle()
        }
        binding.previousButton.setOnClickListener { playback?.previous() }
        binding.nextButton.setOnClickListener { playback?.advance() }
        binding.rewindFiveButton.setOnClickListener { seekBy(-SEEK_STEP_MS) }
        binding.forwardFiveButton.setOnClickListener { seekBy(SEEK_STEP_MS) }
        binding.versionText.text = getString(R.string.version_footer, appVersion())
        binding.versionText.setOnClickListener { showAboutDialog() }
        binding.repeatButton.setOnClickListener {
            val service = playback ?: return@setOnClickListener
            service.repeatMode = when (repeatMode) {
                RepeatMode.OFF -> RepeatMode.ALL
                RepeatMode.ALL -> RepeatMode.ONE
                RepeatMode.ONE -> RepeatMode.SHUFFLE
                RepeatMode.SHUFFLE -> RepeatMode.OFF
            }
            service.saveProgress()
            renderState()
        }
        if (android.os.Build.VERSION.SDK_INT >= 23) binding.statusText.setOnClickListener {
            val service = playback ?: return@setOnClickListener
            val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
            AlertDialog.Builder(this).setSingleChoiceItems(speeds.map { "$it×" }.toTypedArray(),
                speeds.indexOf(service.player.speed)) { dialog, index ->
                service.changeSpeed(speeds[index])
                dialog.dismiss()
            }.show()
        }
        binding.playlistButton.setOnClickListener { openSheet() }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) renderStatus(positionMs = progress)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                seeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                seeking = false
                bar?.let { playback?.seek(it.progress) }
                renderState()
            }
        })
    }

    /**
     * 用当前列表重建服务队列。
     * @param startAt 起始曲目的位置
     * @param autoplay 准备完成后是否播放
     */
    private fun loadQueue(startAt: Int, autoplay: Boolean) {
        playback?.load(library.current.sortedTracks(), startAt, autoplay)
    }

    /** 仅高亮当前本地列表播放的条目。@return 曲目标识或空，无异常。 */
    private fun playingKey(): String? = playback?.takeIf { it.listId == library.currentId }?.currentTrack?.key

    /**
     * 快退或快进到轨道范围内。
     * @param deltaMs 毫秒位移，负数表示回退
     * @return Unit，支持待恢复章节，无异常
     */
    private fun seekBy(deltaMs: Int) {
        val service = playback ?: return
        val engine = service
        if (engine.durationMs <= 0) return
        service.seek((engine.positionMs + deltaMs).coerceIn(0, engine.durationMs))
    }

    /**
     * 根据服务的当前曲目刷新页面。
     * @param error 播放失败详情，正常状态为 null
     * @return Unit，显示服务保存的进度，无异常
     */
    private fun renderPlayback(error: String?) {
        val service = playback
        val track = service?.currentTrack
        binding.titleText.text = if (track == null) getString(R.string.app_name)
        else if (tablet != null) track.displayTitle(this)
        else getString(R.string.track_index_format, service.queue.index + 1, service.queue.size, track.displayTitle(this))
        if (service != null && track != null) {
            tablet?.update(if (track.online != null) getString(R.string.online_stories) else library.current.displayName(this),
                service.queue.index + 1, service.queue.size)
        }
        binding.seekBar.max = playback?.durationMs ?: 0
        onlinePanel.updatePlaying(track?.online?.bookId, track?.takeIf { it.online != null }?.key)
        if (!seeking) binding.seekBar.progress = playback?.positionMs ?: 0
        renderState()
        if (resumed) syncVinylAnimation()
        if (error != null) {
            val name = track?.title ?: getString(R.string.unknown_track)
            if (track?.online != null) {
                val message = getString(R.string.error_format, error)
                setStatus(message)
                onlinePanel.playbackError(message)
                if (resumed) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            } else {
                DecoderProbe.markUnplayable(name, getString(R.string.err_undecodable))
                setStatus(getString(R.string.play_failed_format, name))
            }
        }
        trackAdapter.setItems(library.current.sortedTracks(), playingKey())
    }

    // endregion

    // region 状态渲染

    /** 仅在可见页面同步播放进度。 */
    private fun updateProgress() {
        val engine = player
        if (!seeking && engine?.isPrepared == true) {
            val position = engine.positionMs
            binding.seekBar.progress = position
            if (position / 1000 != lastRenderedPositionMs / 1000) {
                lastRenderedPositionMs = position
                renderStatus(positionMs = position)
            }
        }
        syncVinylAnimation()
    }

    /** 仅运行当前可见的播放动画。返回 Unit，无异常。 */
    private fun syncVinylAnimation() {
        val playing = resumed && player?.isPlaying == true
        val spinning = playing && !stage.spectrum
        val showEq = playing && stage.spectrum
        stage.listen(showEq, if (showEq && canVisualize()) player?.sessionId ?: 0 else 0)
        if (spinning != isVinylSpinning) {
            if (spinning) binding.vinylView.startSpinning() else binding.vinylView.stopSpinning()
            isVinylSpinning = spinning
        }
        renderPlayPauseIcon(playing)
    }

    private fun setStatus(text: String) {
        binding.statusText.text = text
    }

    /**
     * 更新状态和进度文本。
     * @param positionMs 当前或正在拖动的进度
     * @return Unit，无异常
     */
    private fun renderStatus(positionMs: Int = playback?.positionMs ?: 0) {
        val duration = playback?.durationMs ?: 0
        lastRenderedPositionMs = positionMs
        val mode = getString(repeatModeLabel()) + if (android.os.Build.VERSION.SDK_INT >= 23)
            " · ${playback?.player?.speed ?: 1f}×" else ""
        binding.statusText.text = if (tablet != null) mode else getString(
            R.string.status_format,
            formatTime(positionMs),
            formatTime(duration),
            mode,
        )
        // 进度条两端的时间：右侧显示剩余秒数（带负号），比总时长更能看出还剩多少
        binding.elapsedText.text = formatTime(positionMs)
        binding.remainingText.text = if (tablet != null) formatTime(duration) else if (duration > 0) {
            "-${formatTime(duration - positionMs)}"
        } else {
            getString(R.string.status_default_time)
        }
    }

    /** 更新播放及循环按钮。 */
    private fun renderState() {
        renderPlayPauseIcon(player?.isPlaying == true)
        binding.repeatButton.setImageResource(
            if (repeatMode == RepeatMode.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
        )
        val color = resources.getColor(
            if (repeatMode == RepeatMode.OFF) R.color.text_secondary else R.color.accent,
            theme,
        )
        binding.repeatButton.imageTintList = ColorStateList.valueOf(color)
        renderStatus()
    }

    /** 显示可取消的加载圆环，重复刷新时保持旋转相位。@param playing 是否正在播放 @return Unit，无额外异常。 */
    private fun renderPlayPauseIcon(playing: Boolean) {
        val button: ImageButton = binding.playPauseButton
        if (playback?.isLoading == true) {
            if (button.animation == null) {
                button.setImageResource(R.drawable.ic_loading)
                button.contentDescription = getString(R.string.play_loading)
                val center = android.view.animation.Animation.RELATIVE_TO_SELF
                button.startAnimation(android.view.animation.RotateAnimation(0f, 360f, center, 0.5f, center, 0.5f).apply {
                    duration = 850L
                    repeatCount = android.view.animation.Animation.INFINITE
                    interpolator = android.view.animation.LinearInterpolator()
                })
            }
            return
        }
        button.clearAnimation()
        button.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        button.contentDescription = getString(if (playing) R.string.pause else R.string.play)
    }

    /**
     * 读取由构建链路注入的应用版本。
     * @return 与 Android 清单一致的版本名
     */
    private fun appVersion(): String = BuildConfig.VERSION_NAME

    /**
     * 展示 PPlayer 全称和应用信息，支持的桌面可快捷添加组件。
     * @return Unit，无参数，无额外异常。
     */
    private fun showAboutDialog() {
        val lines = listOf(
            getString(R.string.brand_full),
            getString(R.string.slogan),
            "",
            getString(R.string.about_author, BuildConfig.APP_AUTHOR),
            getString(R.string.about_description, BuildConfig.APP_DESCRIPTION),
            getString(R.string.about_version, appVersion()),
            getString(R.string.about_updated, BuildConfig.APP_UPDATED.substringBefore('T')),
            getString(R.string.about_copyright, BuildConfig.APP_COPYRIGHT),
            getString(R.string.about_email),
        ).joinToString("\n")
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.about_title) + " · " + getString(R.string.app_name))
            .setMessage(lines)
            .apply {
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    val manager = android.appwidget.AppWidgetManager.getInstance(this@MainActivity)
                    if (manager.isRequestPinAppWidgetSupported) {
                        setNeutralButton(R.string.widget_add) { _, _ ->
                            manager.requestPinAppWidget(ComponentName(this@MainActivity, PlaybackWidget::class.java), null, null)
                        }
                    }
                }
            }
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    /** 获取当前列表的播放模式名称。@return 字符串资源，无异常。 */
    private fun repeatModeLabel(): Int = when (repeatMode) {
        RepeatMode.OFF -> R.string.repeat_off
        RepeatMode.ALL -> R.string.repeat_all
        RepeatMode.ONE -> R.string.repeat_one
        RepeatMode.SHUFFLE -> R.string.repeat_shuffle
    }

    private fun formatTime(ms: Int): String {
        val totalSeconds = ms / 1000
        return "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)
    }

    // endregion

    // region 播放列表抽屉

    /** 连接语言、在线许可和两种播放队列。返回 Unit，无额外异常。 */
    private fun wireSheet() {
        trackAdapter = TrackAdapter(this)
        binding.trackList.adapter = trackAdapter
        playlistAdapter = PlaylistAdapter(this)
        binding.playlistList.adapter = playlistAdapter
        onlinePanel = OnlinePanel(this, play = { tracks, position ->
            val service = playback
            if (service != null && position in tracks.indices) {
                if (tablet == null) closeSheet()
                service.load(tracks, position, autoplay = true)
                true
            } else false
        }, selectBook = { id, tracks, playNow ->
            playback?.select("book:$id", tracks, playNow)
            if (playNow) closeSheet()
        }, queueChanged = { tracks, removed ->
            val service = playback
            val current = service?.currentTrack
            if (service != null && current?.online != null) {
                val bookTracks = tracks.filter { it.online?.bookId == current.online.bookId }
                if (bookTracks.any { it.key == current.key }) service.updateQueue(bookTracks)
                else if (bookTracks.isEmpty()) service.openStories(tracks)
                else service.load(bookTracks, startAt = 0, autoplay = false)
            } else if (service?.listId == "book:0") service.openStories(tracks)
            removed.forEach { service?.forget("book:$it") }
        })
        binding.onlinePlaylistPage.addView(onlinePanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        binding.localPlaylistTab.setOnClickListener { selectLocal(); showPickerPage() }
        binding.languageButton.setOnClickListener { AppLanguage.choose(this) }
        binding.onlinePlaylistTab.setOnClickListener { showOnlinePage() }
        binding.storySwitch.isChecked = StoryAccess.enabled(this)
        binding.storySwitch.setOnClickListener {
            val enabled = StoryAccess.enabled(this)
            binding.storySwitch.isChecked = enabled
            if (enabled) {
                StoryAccess.setEnabled(this, false)
                binding.storySwitch.isChecked = false
                onlinePanel.disable()
                selectLocal()
                if (tablet == null) showPickerPage() else showTrackPage()
            } else showOnlinePage()
        }

        trackAdapter.onSelectionChanged = { count -> renderEditActions(count) }
        binding.trackList.setOnItemClickListener { parent, _, position, _ ->
            if (trackAdapter.isEditMode) {
                // 编辑态由行内复选框逻辑处理（见 TrackAdapter），这里不播放
                return@setOnItemClickListener
            }
            // 抽屉刚打开时列表还在布局，模拟器软渲染下会把「打开抽屉」那一下
            // 补派成某一行点击。用时间窗吃掉这扇窗口内的首次点击。
            if (SystemClock.uptimeMillis() - sheetOpenedAtMs < SHEET_TAP_GRACE_MS) {
                return@setOnItemClickListener
            }
            // 取曲一律用 parent.getItemAtPosition：它来自 ListView 实际渲染的那一行，
            // 不会因队列快照与列表视图短暂不同步而播到隔壁的歌。
            val track = parent.getItemAtPosition(position) as? Track ?: return@setOnItemClickListener
            if (tablet == null) closeSheet()
            val service = playback ?: return@setOnItemClickListener
            val tracks = library.current.sortedTracks()
            val index = tracks.indexOfFirst { it.key == track.key }
            if (index >= 0) service.load(tracks, index, autoplay = true)
        }

        binding.closeButton.setOnClickListener { closeSheet() }
        // 点遮罩空白处收起；sheet 自己吃掉点击避免穿透
        binding.scrim.setOnClickListener { closeSheet() }
        binding.sheet.isClickable = true

        binding.editButton.setOnClickListener {
            val enable = !trackAdapter.isEditMode
            trackAdapter.setEditMode(enable)
            binding.editButton.text = getString(if (enable) R.string.done else R.string.edit)
            renderEditActions(trackAdapter.checkedCount)
        }
        binding.selectAllButton.setOnClickListener { trackAdapter.toggleAll() }
        binding.removeSelectedButton.setOnClickListener { confirmRemoveSelected() }

        binding.sortButton.setOnClickListener { showSortMenu() }
        binding.backButton.setOnClickListener { showPickerPage() }
        binding.createPlaylistButton.setOnClickListener { promptCreatePlaylist() }
        playlistAdapter.onMenuClick = { model -> showPlaylistMenu(model) }
        playlistAdapter.onRowClick = { model -> enterPlaylist(model.id) }
        playlistAdapter.onPlayClick = { model ->
            library.select(model.id)
            playback?.select(model.id, model.sortedTracks(), playNow = true)
            if (tablet != null) showTrackPage()
            closeSheet()
        }

        binding.addFileButton.setOnClickListener { launchPicker(PickKind.Files) }
        binding.addFolderButton.setOnClickListener { launchPicker(PickKind.Folder) }
    }

    /** 抽屉打开时先停在「选播放列表」页，避免一进来就面对一屏曲目。 */
    private fun openSheet() {
        sheetOpen = true
        sheetOpenedAtMs = SystemClock.uptimeMillis()
        binding.scrim.visibility = View.VISIBLE
        renderPlaylists()
        if (playback?.currentTrack?.online != null || onOnlinePage) showOnlinePage() else showPickerPage()
    }

    /** 隐藏列表并退出编辑态。@return Unit，无异常。 */
    private fun closeSheet() {
        sheetOpen = false
        binding.scrim.visibility = View.GONE
        if (trackAdapter.isEditMode) {
            trackAdapter.setEditMode(false)
            binding.editButton.text = getString(R.string.edit)
            renderEditActions(0)
        }
    }

    /** 展示播放列表清单。@return Unit，无额外异常。 */
    private fun showPickerPage() {
        onTrackPage = false
        onOnlinePage = false
        binding.playlistTabs.visibility = View.VISIBLE
        binding.onlinePlaylistPage.visibility = View.GONE
        renderTabs()
        binding.pickerHeader.visibility = View.VISIBLE
        binding.trackHeader.visibility = View.GONE
        binding.playlistPickerPage.visibility = View.VISIBLE
        binding.trackPage.visibility = View.GONE
        renderPlaylists()
    }

    /** 展示在线故事，未开启时先展示全部条款。返回 Unit，无额外异常。 */
    private fun showOnlinePage() {
        if (!StoryAccess.enabled(this)) {
            StoryAccess.request(this) {
                binding.storySwitch.isChecked = true
                showOnlinePage()
            }
            return
        }
        playback?.openStories(readOnlineQueue(this))
        onOnlinePage = true
        onTrackPage = false
        binding.pickerHeader.visibility = if (tablet == null) View.VISIBLE else View.GONE
        binding.trackHeader.visibility = View.GONE
        binding.playlistTabs.visibility = View.VISIBLE
        binding.playlistPickerPage.visibility = View.GONE
        binding.trackPage.visibility = View.GONE
        binding.onlinePlaylistPage.visibility = View.VISIBLE
        renderTabs()
        onlinePanel.open()
    }

    /** 标记所选标签并同步平板授权开关。@return Unit，无异常。 */
    private fun renderTabs() {
        val selected = resources.getColor(R.color.accent, theme)
        val unselected = resources.getColor(R.color.text_secondary, theme)
        if (tablet != null) {
            binding.storySwitch.visibility = if (onOnlinePage) View.VISIBLE else View.GONE
            for (tab in listOf(binding.localPlaylistTab, binding.onlinePlaylistTab)) {
                val active = (tab === binding.onlinePlaylistTab) == onOnlinePage
                tab.background = if (active) android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(0xff1d262c.toInt())
                } else null
            }
        }
        binding.localPlaylistTab.setTextColor(if (onOnlinePage) unselected else selected)
        binding.onlinePlaylistTab.setTextColor(if (onOnlinePage) selected else unselected)
        binding.localPlaylistTab.isSelected = !onOnlinePage
        binding.onlinePlaylistTab.isSelected = onOnlinePage
    }

    /** 显示当前语言的列表名及曲目，返回箭头回到第一层。返回 Unit，无额外异常。 */
    private fun showTrackPage() {
        onTrackPage = true
        onOnlinePage = false
        binding.playlistTabs.visibility = if (tablet == null) View.GONE else View.VISIBLE
        renderTabs()
        binding.onlinePlaylistPage.visibility = View.GONE
        binding.pickerHeader.visibility = View.GONE
        binding.trackHeader.visibility = View.VISIBLE
        binding.playlistPickerPage.visibility = View.GONE
        binding.trackPage.visibility = View.VISIBLE
        binding.trackHeaderTitle.text = library.current.displayName(this) + if (tablet == null) "" else "    ▾"
        if (tablet == null) refreshSheet() else {
            trackAdapter.setItems(library.current.sortedTracks(), playingKey())
            renderEmptyState()
        }
        renderEditActions(trackAdapter.checkedCount)
    }

    /** 恢复目标列表并显示曲目。@param id 本地列表标识 @return Unit，无异常。 */
    private fun enterPlaylist(id: String) {
        if (id != library.currentId || playback?.listId != id) switchPlaylist(id)
        showTrackPage()
    }

    /** 同步列表清单及平板选择器。@return Unit，无异常。 */
    private fun renderPlaylists() {
        if (tablet != null) binding.trackHeaderTitle.text = library.current.displayName(this) + "    ▾"
        playlistAdapter.setItems(library.playlists, library.currentId, playingPlaylistId())
        val empty = library.playlists.isEmpty()
        binding.playlistList.visibility = if (empty) View.GONE else View.VISIBLE
        binding.playlistEmptyText.visibility = if (empty) View.VISIBLE else View.GONE
    }

    /** 读取当前播放归属。@return 稳定列表标识，无曲目时为空，无异常。 */
    private fun playingPlaylistId(): String? =
        playback?.listId?.takeIf { playback?.currentTrack != null }

    /** 恢复最近选中的本地列表。@return Unit，无异常。 */
    private fun selectLocal() {
        playback?.select(library.currentId, library.current.sortedTracks())
    }

    /** 切换当前列表并刷新平板标题。@param id 列表标识 @return Unit，无异常。 */
    private fun switchPlaylist(id: String) {
        library.select(id)
        selectLocal()
        if (tablet != null) showTrackPage()
        renderPlaylists()
        renderEmptyState()
        setStatus(getString(R.string.tracks_count_format, library.current.sortedTracks().size))
    }

    /**
     * 排序菜单：维度 × 方向四个组合，勾选标记落在当前生效项上。
     *
     * 排序偏好随播放列表持久化，所以每个列表可以有各自顺序。
     */
    private fun showSortMenu() {
        val model = library.current
        val labels = arrayOf(
            getString(R.string.sort_name_asc),
            getString(R.string.sort_name_desc),
            getString(R.string.sort_date_asc),
            getString(R.string.sort_date_desc),
        )
        val choices = listOf(
            SortKey.NAME to true,
            SortKey.NAME to false,
            SortKey.DATE to true,
            SortKey.DATE to false,
        )
        val current = model.sortKey to model.sortAscending
        AlertDialog.Builder(this)
            .setTitle(R.string.sort)
            // 用单选列表，用户一眼能看出现在是哪一种
            .setSingleChoiceItems(labels, choices.indexOf(current)) { dialog, which ->
                val (key, asc) = choices[which]
                dialog.dismiss()
                if (library.setSort(model.id, key, asc)) {
                    refreshSheet()
                    setStatus(getString(R.string.sort_changed_format, labels[which]))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** 同步当前列表的排序和编辑，保留其他队列。@return Unit，无异常。 */
    private fun refreshSheet() {
        val tracks = library.current.sortedTracks()
        if (playback?.listId == library.currentId) playback?.updateQueue(tracks)
        trackAdapter.setItems(tracks, playingKey())
        renderEmptyState()
    }

    /** 用本地化标题展示当前列表的操作。返回 Unit，无额外异常。 */
    private fun showManageMenu() {
        val model = library.current
        val options = arrayOf(
            getString(R.string.rename_current),
            getString(R.string.delete_current),
        )
        AlertDialog.Builder(this)
            .setTitle(model.displayName(this))
            .setItems(options) { _, which ->
                if (which == 0) promptRenamePlaylist(model) else confirmDeletePlaylist(model)
            }
            .show()
    }

    /**
     * 展示指定列表的本地化菜单。
     * @param model 选中的列表
     * @return Unit，无额外异常
     */
    private fun showPlaylistMenu(model: PlaylistModel) {
        val options = arrayOf(getString(R.string.rename), getString(R.string.delete))
        AlertDialog.Builder(this)
            .setTitle(model.displayName(this))
            .setItems(options) { _, which ->
                if (which == 0) promptRenamePlaylist(model) else confirmDeletePlaylist(model)
            }
            .show()
    }

    private fun promptCreatePlaylist() {
        showNameDialog(
            title = getString(R.string.new_playlist_dialog),
            initial = "",
            positive = getString(R.string.create),
        ) { name ->
            switchPlaylist(library.create(name).id)
        }
    }

    /**
     * 用本地化列表名预填改名对话框。
     * @param model 当前列表
     * @return Unit，无额外异常
     */
    private fun promptRenamePlaylist(model: PlaylistModel) {
        showNameDialog(
            title = getString(R.string.rename_playlist_dialog),
            initial = model.displayName(this),
            positive = getString(R.string.save),
        ) { name ->
            library.rename(model.id, name)
            renderPlaylists()
            setStatus(getString(R.string.tracks_count_format, library.current.sortedTracks().size))
        }
    }

    /**
     * 确认删除前展示本地化列表名。
     * @param model 选中的列表
     * @return Unit，无额外异常
     */
    private fun confirmDeletePlaylist(model: PlaylistModel) {
        if (library.playlists.size <= 1) {
            setStatus(getString(R.string.cannot_delete_last))
            return
        }
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.confirm_delete_playlist, model.displayName(this)))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                library.delete(model.id)
                if (playback?.listId == model.id) selectLocal()
                playback?.forget(model.id)
                renderPlaylists()
                if (tablet != null) showTrackPage()
                renderEmptyState()
            }
            .show()
    }

    private fun showNameDialog(title: String, initial: String, positive: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            setSelection(text.length)
            hint = getString(R.string.playlist_name_hint)
            maxLines = 1
        }
        val wrap = FrameLayout(this).apply {
            val pad = dp(20)
            setPadding(pad, dp(8), pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrap)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(positive) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onOk(name)
            }
            .show()
    }

    private fun confirmRemoveSelected() {
        val keys = trackAdapter.checkedKeys
        if (keys.isEmpty()) return
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.confirm_delete_tracks, keys.size))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.remove_from_list) { _, _ ->
                val removedCurrent = keys.contains(playingKey())
                library.removeTracks(library.currentId, keys)
                setStatus(getString(R.string.tracks_count_format, library.current.sortedTracks().size))
                if (removedCurrent) loadQueue(startAt = 0, autoplay = false)
                else refreshSheet()
                renderEmptyState()
            }
            .show()
    }

    private fun renderEditActions(count: Int) {
        val visible = if (trackAdapter.isEditMode) View.VISIBLE else View.GONE
        binding.selectAllButton.visibility = visible
        binding.removeSelectedButton.visibility = visible
        binding.removeSelectedButton.isEnabled = count > 0
        renderEmptyState()
    }

    /**
     * 空列表引导及平板曲目计数。返回 Unit，无异常。必须在「打开抽屉 / 切列表 / 增删曲目」后各调一次 ——
     * 只在编辑态里刷会导致新建的空列表显示成一片纯黑，看不出该点哪里。
     */
    private fun renderEmptyState() {
        if (tablet != null) binding.sheetStatusText.text = getString(R.string.tracks_count_format, library.current.tracks.size)
        val empty = library.current.tracks.isEmpty()
        binding.emptyText.visibility = if (empty) View.VISIBLE else View.GONE
        binding.trackList.visibility = if (empty) View.GONE else View.VISIBLE
    }

    // endregion

    // region SAF 选取与导入

    /**
     * 启动 Android 文件或目录选择器。
     * @param kind 需要选择文件还是目录
     */
    private fun launchPicker(kind: PickKind) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        val intent = if (kind == PickKind.Folder) {
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(flags)
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(flags)
            }
        }
        try {
            startActivityForResult(intent, if (kind == PickKind.Folder) REQ_FOLDER else REQ_FILES)
        } catch (e: Exception) {
            setStatus(getString(R.string.add_failed))
        }
    }

    /**
     * 将文件选择结果交给统一导入流程。
     * @param requestCode 文件或目录选择请求码
     * @param resultCode 系统返回的操作结果
     * @param data 用户授权的内容 URI
     */
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return

        if (requestCode == REQ_FOLDER) {
            val tree = data.data ?: return
            persistPermission(tree)
            importAsync { AudioIndex.listAudioInDirectory(applicationContext, tree) }
            return
        }
        if (requestCode != REQ_FILES) return

        val targets = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) targets.add(clip.getItemAt(i).uri)
        } else {
            data.data?.let { targets.add(it) }
        }
        if (targets.isEmpty()) return
        targets.forEach { persistPermission(it) }
        importAsync { targets }
    }

    private fun persistPermission(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // 部分 provider 不支持持久化授权；本次会话内仍可用，忽略即可
        }
    }

    /**
     * 在后台扫描并探测文件，同一批次的结果独立统计并提交到原目标列表。
     * @param select 待探测的 URI，目录递归也在后台执行
     */
    private fun importAsync(select: () -> List<Uri>) {
        val targetId = library.currentId
        val context = applicationContext
        setStatus(getString(R.string.scanning))
        Thread {
            var encrypted = 0
            var unsupported = 0
            val candidates = runCatching(select).getOrDefault(emptyList()).distinct()
            val tracks = candidates.mapNotNull { uri ->
                val name = AudioIndex.displayName(uri, context)
                when (DecoderProbe.probe(context, uri, name)) {
                    DecoderProbe.Result.AUDIO -> Track(name, uri)
                    DecoderProbe.Result.ENCRYPTED -> { encrypted++; null }
                    DecoderProbe.Result.UNSUPPORTED -> { unsupported++; null }
                }
            }
            mainHandler.post { finishImport(targetId, tracks, encrypted, unsupported) }
        }.start()
    }

    /**
     * 将检查通过的曲目写入列表，并汇报本次实际导入结果。
     * @param targetId 发起导入时的列表 ID
     * @param tracks 通过检查的曲目
     * @param encrypted 已跳过的加密文件数
     * @param unsupported 其余未通过检查的文件数
     * @return Unit，无额外异常
     */
    private fun finishImport(targetId: String, tracks: List<Track>, encrypted: Int, unsupported: Int) {
        val added = library.addTracks(targetId, tracks)
        if (isDestroyed || isFinishing) return
        if (added > 0 && targetId == library.currentId) {
            if (playback?.listId == targetId && playback?.queue?.isEmpty == true) loadQueue(startAt = 0, autoplay = false)
            else refreshSheet()
            renderEditActions(trackAdapter.checkedCount)
        }
        val message = if (encrypted + unsupported > 0)
            getString(R.string.import_summary, added, encrypted, unsupported)
        else getString(if (added > 0) R.string.added_format else R.string.add_failed, added)
        setStatus(message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    // endregion

    // region 生命周期

    /** 回到前台时重建进度显示和动画状态。 */
    override fun onResume() {
        super.onResume()
        resumed = true
        updateProgress()
        ticker.postDelayed(tickRunnable, PROGRESS_INTERVAL_MS)
    }

    /** 离开页面时保存进度并释放频谱，服务继续播放。返回 Unit，无异常。 */
    override fun onPause() {
        super.onPause()
        resumed = false
        playback?.saveProgress()
        stage.listen(false, 0)
        ticker.removeCallbacks(tickRunnable)
        binding.vinylView.stopSpinning()
        isVinylSpinning = false
    }

    /** 断开页面和服务的连接，播放资源由服务释放。 */
    override fun onDestroy() {
        ticker.removeCallbacks(tickRunnable)
        onlinePanel.dispose()
        playback?.onChanged = null
        if (serviceBound) unbindService(playbackConnection)
        super.onDestroy()
    }

    /** 按设备层级处理返回键。@return Unit，无异常。 */
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            !sheetOpen -> super.onBackPressed()
            onOnlinePage -> if (!onlinePanel.back()) closeSheet()
            onTrackPage -> if (tablet == null) showPickerPage() else closeSheet()
            else -> closeSheet()
        }
    }

    // endregion

    companion object {
        private const val PROGRESS_INTERVAL_MS = 200L
        private const val REQ_FILES = 4101
        private const val REQ_FOLDER = 4102
        /** 抽屉打开后忽略列表点击的宽限期：足够盖住软渲染下的补派事件。 */
        private const val SHEET_TAP_GRACE_MS = 400L
        /** 快退 / 快进按钮的步长。 */
        private const val SEEK_STEP_MS = 5_000
    }
}
