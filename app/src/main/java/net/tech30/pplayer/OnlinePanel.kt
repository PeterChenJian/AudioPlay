// OnlinePanel.kt v1.9.7 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-14T16:18:00+08:00
// updated: 2026-12-16T00:03:25+08:00
// desc: 分批展示已核实的免费作品，切页时丢弃未完成的目录结果。

package net.tech30.pplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.json.JSONArray

class OnlinePanel(
    private val activity: Activity,
    private val play: (List<Track>, Int) -> Boolean,
    private val selectBook: (Int, List<Track>, Boolean) -> Unit,
    private val queueChanged: (List<Track>, Set<Int>) -> Unit,
) : LinearLayout(activity) {
    private enum class Screen { CATALOG, CHAPTERS, QUEUE, BOOK_QUEUE }
    private data class Filter(val category: Ting55.Category? = null, val ranked: Boolean = false, val query: String = "")

    private val worker = Executors.newFixedThreadPool(2)
    private var request: Future<*>? = null
    private var generation = 0
    private val preferences = activity.getSharedPreferences("ting55_online_queue", Context.MODE_PRIVATE)
    private var queue = readOnlineQueue(activity)
    private var filter = Filter()
    private var page = 1
    private var catalog: Ting55.Catalog? = null
    private var preview: Ting55.Catalog? = null
    private var categories: List<Ting55.Category>? = null
    private var screen = Screen.CATALOG
    private var chapters = emptyList<OnlineEpisode>()
    private var book: Ting55.Book? = null
    private var returnToBookId: Int? = null
    private var opened = false
    private var selectedBookId: Int? = null
    private var playingBookId: Int? = null
    private var playingKey: String? = null
    private val bookAdapter = PlaylistAdapter(activity)
    private val chapterAdapter = TrackAdapter(activity)
    private var retry: (() -> Unit)? = null
    private val search = EditText(activity)
    private val searchBar = toolbar()
    private val actions = toolbar()
    private val cacheActions = toolbar()
    private val heading = TextView(activity)
    private val status = TextView(activity)
    private val cacheStatus = TextView(activity)
    private val list = ListView(activity)
    private val cacheQueueDialog = CacheQueueDialog(activity)
    private val cacheListener: () -> Unit = {
        cacheQueueDialog.refresh()
        if (screen == Screen.BOOK_QUEUE) {
            chapterAdapter.notifyDataSetChanged()
            renderCacheActions()
        }
    }
    private val cacheProgressListener: (OnlineEpisode) -> Unit = { episode ->
        cacheQueueDialog.updateProgress(episode)
        if (screen == Screen.BOOK_QUEUE && selectedBookId == episode.bookId) {
            val first = list.firstVisiblePosition
            for (index in 0 until list.childCount) {
                if (first + index >= chapterAdapter.count) break
                if (chapterAdapter.getItem(first + index).online == episode) {
                    chapterAdapter.bindCacheState(list.getChildAt(index), episode)
                    break
                }
            }
        }
    }

    /** 初始化目录和队列事件，允许立即打开核验通过的作品。无参数、返回值或额外异常。 */
    init {
        orientation = VERTICAL
        setPadding(dp(16), 0, dp(16), dp(8))
        val navigation = toolbar()
        addView(navigation)
        button(navigation, R.string.online_recommended, true) { loadCatalog(Filter(), 1) }
        button(navigation, R.string.online_categories, true) { chooseCategory(false) }
        button(navigation, R.string.online_top, true) { chooseCategory(true) }
        button(navigation, R.string.online_queue_short, true) { showQueue() }
        search.setSingleLine(true)
        search.setTextColor(color(R.color.text_primary))
        search.setHintTextColor(color(R.color.text_secondary))
        search.setHint(R.string.online_search_hint)
        search.imeOptions = EditorInfo.IME_ACTION_SEARCH
        search.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                searchCatalog()
                true
            } else false
        }
        searchBar.addView(search, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        button(searchBar, R.string.online_search, false) { searchCatalog() }
        addView(searchBar)
        heading.setTextColor(color(R.color.text_primary))
        heading.textSize = 17f
        heading.setPadding(dp(4), dp(8), dp(4), dp(4))
        addView(heading)
        addView(actions)
        cacheActions.visibility = View.GONE
        addView(cacheActions)
        cacheStatus.visibility = View.GONE
        cacheStatus.setTextColor(color(R.color.text_secondary))
        cacheStatus.setPadding(dp(4), dp(4), dp(4), dp(4))
        addView(cacheStatus)
        status.setTextColor(color(R.color.text_secondary))
        status.textSize = 14f
        status.setPadding(dp(4), dp(4), dp(4), dp(8))
        addView(status)
        list.dividerHeight = dp(1)
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        list.setOnItemClickListener { _, _, position, _ ->
            when (screen) {
                Screen.CATALOG -> (catalog ?: preview)?.books?.getOrNull(position)?.let { loadChapters(it) }
                Screen.CHAPTERS -> updateChapterActions()
                Screen.QUEUE -> Unit
                Screen.BOOK_QUEUE -> if (!chapterAdapter.isEditMode) {
                    val tracks = tracksForBook(selectedBookId)
                    if (position in tracks.indices && !play(tracks, position)) status.setText(R.string.online_unavailable)
                }
            }
        }
        bookAdapter.onRowClick = { model ->
            val id = model.id.toInt()
            selectBook(id, tracksForBook(id), false)
            showBookQueue(id)
        }
        bookAdapter.onPlayClick = { model ->
            val id = model.id.toInt()
            selectBook(id, tracksForBook(id), true)
        }
        bookAdapter.onMenuClick = ::showBookMenu
        chapterAdapter.onSelectionChanged = { renderQueueActions() }
        chapterAdapter.onCacheClick = { track -> startCache(track) }
        ChapterCache.onChanged = cacheListener
        ChapterCache.onActiveChanged = cacheProgressListener
    }

    /** 打开在线标签，首次显示时获取推荐书目。 */
    fun open() {
        if (!opened) {
            opened = true
            if (queue.isNotEmpty()) {
                showQueue()
                return
            }
        }
        if (screen == Screen.CATALOG && catalog == null && request == null && retry == null) loadCatalog(filter, page)
    }

    /** @return 是否从章节或队列返回了书目页 */
    fun back(): Boolean {
        if (screen == Screen.CATALOG || screen == Screen.QUEUE) return false
        if (screen == Screen.BOOK_QUEUE) {
            showQueue()
            return true
        }
        val originalBook = returnToBookId
        if (originalBook != null) {
            returnToBookId = null
            cancelRequest()
            showBookQueue(originalBook)
            return true
        }
        cancelRequest()
        if (catalog == null) loadCatalog(filter, page) else showCatalog()
        return true
    }

    /**
     * 在可播放队列上展示当前章节的网络或收费提示。
     * @param message 来自播放服务的错误文案
     */
    fun playbackError(message: String) {
        if (screen == Screen.BOOK_QUEUE && selectedBookId == playingBookId) status.text = message
    }

    /**
     * 同步书籍分组和章节上的当前播放标记。
     * @param bookId 当前在播的书籍 ID
     * @param key 当前章节的稳定键
     */
    fun updatePlaying(bookId: Int?, key: String?) {
        if (playingBookId == bookId && playingKey == key) return
        playingBookId = bookId
        playingKey = key
        if (screen == Screen.QUEUE) refreshBookCards()
        if (screen == Screen.BOOK_QUEUE) chapterAdapter.setItems(tracksForBook(selectedBookId), key)
    }

    /** 关闭在线入口时停止请求和缓存，保留已经完成的文件。返回 Unit，无额外异常。 */
    fun disable() {
        cancelRequest()
        cacheQueueDialog.dismiss()
        ChapterCache.cancel()
        opened = false
        showQueue()
    }

    /** 页面销毁时作废后台请求与回调。 */
    fun dispose() {
        cacheQueueDialog.dismiss()
        if (ChapterCache.onChanged === cacheListener) ChapterCache.onChanged = null
        if (ChapterCache.onActiveChanged === cacheProgressListener) ChapterCache.onActiveChanged = null
        cancelRequest()
        worker.shutdownNow()
    }

    /** 提交搜索词并收起键盘。 */
    private fun searchCatalog() {
        val query = search.text.toString().trim().take(80)
        if (query.isBlank()) return
        activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
        loadCatalog(Filter(query = query), 1)
    }

    /**
     * 请求并显示分类选择。
     * @param ranked 选择后加载分类排行还是普通分类
     */
    private fun chooseCategory(ranked: Boolean) {
        val cached = categories
        if (cached != null) {
            showCategoryDialog(cached, ranked)
            return
        }
        cancelRequest()
        showCatalog()
        fetch({ chooseCategory(ranked) }, Ting55::categories) { result ->
            categories = result
            showCatalog()
            if (isShown) showCategoryDialog(result, ranked)
        }
    }

    /**
     * 展示分类列表。
     * @param choices 网站的分类
     * @param ranked 是否按人气排行
     */
    private fun showCategoryDialog(choices: List<Ting55.Category>, ranked: Boolean) {
        AlertDialog.Builder(activity)
            .setTitle(if (ranked) R.string.online_top else R.string.online_categories)
            .setItems(choices.map { it.title }.toTypedArray()) { _, position ->
                loadCatalog(Filter(category = choices[position], ranked = ranked), 1)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * 载入指定书目页。
     * @param selected 分类或搜索参数
     * @param number 请求的页码
     * @return Unit，网络异常由 fetch 显示
     */
    private fun loadCatalog(selected: Filter, number: Int) {
        filter = selected
        page = number
        catalog = null
        preview = null
        showCatalog()
        val expected = generation + 1
        fetch({ loadCatalog(selected, number) }, {
            Ting55.catalog(selected.category, selected.ranked, selected.query, number) { partial ->
                activity.runOnUiThread {
                    if (expected != generation || activity.isDestroyed) return@runOnUiThread
                    preview = partial
                    val first = list.firstVisiblePosition
                    val offset = list.getChildAt(0)?.top ?: 0
                    setRows(partial.books.map { it.title })
                    list.setSelectionFromTop(first, offset)
                }
            }
        }) { result ->
            val first = list.firstVisiblePosition
            val offset = list.getChildAt(0)?.top ?: 0
            preview = null
            catalog = result
            showCatalog()
            list.setSelectionFromTop(first, offset)
        }
    }

    /** 切换到书目列表并刷新翻页控件。 */
    private fun showCatalog() {
        screen = Screen.CATALOG
        returnToBookId = null
        hideCacheActions()
        retry = null
        searchBar.visibility = View.VISIBLE
        actions.removeAllViews()
        heading.text = when {
            filter.query.isNotEmpty() -> activity.getString(R.string.online_results, filter.query)
            filter.category != null -> if (filter.ranked)
                activity.getString(R.string.online_rank_title, filter.category?.title)
            else filter.category?.title
            else -> activity.getString(R.string.online_recommended)
        }
        val current = catalog
        setRows(current?.books.orEmpty().map { it.title })
        if (page > 1) button(actions, R.string.online_previous_page, true) { loadCatalog(filter, page - 1) }
        if (current?.hasNextPage == true) button(actions, R.string.online_next_page, true) { loadCatalog(filter, page + 1) }
        status.text = when {
            current == null -> ""
            current.books.isEmpty() -> activity.getString(R.string.online_empty_results)
            else -> activity.getString(R.string.online_page, page)
        }
    }

    /**
     * 载入作品章节，按编号排列供用户勾选。
     * @param selected 用户选中的作品
     * @param fromBook 加章前所在的已保存分组，书目浏览时为 null
     */
    private fun loadChapters(selected: Ting55.Book, fromBook: Int? = null) {
        screen = Screen.CHAPTERS
        returnToBookId = fromBook
        hideCacheActions()
        book = selected
        chapters = emptyList()
        heading.text = selected.title
        searchBar.visibility = View.GONE
        setRows(emptyList(), multiple = true)
        updateChapterActions()
        fetch({ loadChapters(selected, fromBook) }, { Ting55.episodes(selected) }) { result ->
            chapters = result
            showChapterChoices()
            status.text = activity.resources.getQuantityString(R.plurals.online_chapters, result.size, result.size)
            updateChapterActions()
        }
    }

    /** 显示目录并标记队列中已有的章节。 */
    private fun showChapterChoices() {
        val ids = tracksForBook(book?.id).mapNotNull { it.online?.number }.toSet()
        setRows(chapters.map {
            activity.getString(if (it.number in ids) R.string.online_chapter_joined else R.string.online_chapter, it.number)
        }, multiple = true)
    }

    /** 更新章节勾选与批量加入按钮。 */
    private fun updateChapterActions() {
        actions.removeAllViews()
        button(actions, R.string.back, true) { back() }
        button(actions, R.string.online_add_selected, true) {
            addChapters(chapters.filterIndexed { position, _ -> list.isItemChecked(position) })
        }.isEnabled = list.checkedItemCount > 0
        button(actions, R.string.online_add_book, true) { addChapters(chapters) }.isEnabled = chapters.isNotEmpty()
    }

    /**
     * 将已选章节去重写入队列。
     * @param added 本次选择的章节
     */
    private fun addChapters(added: List<OnlineEpisode>) {
        val current = book ?: return
        if (added.isEmpty()) return
        val incoming = added.map { episode ->
            Track(activity.getString(R.string.online_track_title, current.title, episode.number), online = episode)
        }
        val ordered = (queue + incoming).distinctBy { it.key }.groupBy { it.online?.bookId }
            .values.flatMap { tracks -> tracks.sortedBy { it.online?.number } }
        val count = ordered.size - queue.size
        if (count > 0) saveQueue(ordered)
        if (returnToBookId != null) {
            returnToBookId = null
            showBookQueue(current.id)
        } else {
            showChapterChoices()
            updateChapterActions()
        }
        Toast.makeText(activity, activity.getString(R.string.online_added, count), Toast.LENGTH_SHORT).show()
    }

    /** 显示已加入的作品分组及跨书籍的缓存列表入口。 */
    private fun showQueue() {
        cancelRequest()
        screen = Screen.QUEUE
        returnToBookId = null
        hideCacheActions()
        searchBar.visibility = View.GONE
        heading.setText(R.string.online_queue)
        actions.removeAllViews()
        button(actions, R.string.online_cache_list, false) { cacheQueueDialog.show() }
        configureList(ColorDrawable(Color.TRANSPARENT), dp(10), ListView.CHOICE_MODE_NONE)
        list.adapter = bookAdapter
        refreshBookCards()
        status.setText(if (queue.isEmpty()) R.string.online_empty_queue else R.string.online_choose_book)
    }

    /** 刷新以书籍 ID 去重的分组及播放高亮。 */
    private fun refreshBookCards() {
        val groups = queue.groupBy { requireNotNull(it.online).bookId }.map { (id, tracks) ->
            PlaylistModel(id.toString(), bookTitle(id, tracks), tracks.toMutableList())
        }
        bookAdapter.setItems(groups, selectedBookId?.toString().orEmpty(), playingBookId?.toString())
    }

    /**
     * 显示一本书已加入队列的章节，沿用本地曲目页的点播和编辑。
     * @param id 当前书籍 ID
     */
    private fun showBookQueue(id: Int) {
        val tracks = tracksForBook(id)
        if (tracks.isEmpty()) {
            showQueue()
            return
        }
        selectedBookId = id
        screen = Screen.BOOK_QUEUE
        heading.text = bookTitle(id, tracks)
        chapterAdapter.setEditMode(false)
        chapterAdapter.setItems(tracks, playingKey)
        configureList(ColorDrawable(color(R.color.divider)), dp(1), ListView.CHOICE_MODE_NONE)
        list.adapter = chapterAdapter
        status.text = activity.resources.getQuantityString(R.plurals.online_saved_chapters, tracks.size, tracks.size)
        renderQueueActions()
    }

    /** 刷新与本地章节管理一致的编辑、全选与移除入口。 */
    private fun renderQueueActions() {
        actions.removeAllViews()
        button(actions, R.string.back, true) { showQueue() }
        button(actions, if (chapterAdapter.isEditMode) R.string.done else R.string.edit, true) {
            chapterAdapter.setEditMode(!chapterAdapter.isEditMode)
            renderQueueActions()
        }
        renderCacheActions()
        if (!chapterAdapter.isEditMode) {
            button(actions, R.string.online_add_chapters, true) {
                val id = selectedBookId ?: return@button
                val tracks = tracksForBook(id)
                val first = tracks.firstOrNull() ?: return@button
                val originalTitle = first.online?.bookTitle ?: first.title.substringBeforeLast(" · ")
                loadChapters(Ting55.Book(id, originalTitle), fromBook = id)
            }
            return
        }
        button(actions, R.string.select_all, true) {
            chapterAdapter.toggleAll()
            renderQueueActions()
        }
        button(actions, R.string.remove_from_list, true) {
            val id = selectedBookId ?: return@button
            val keys = chapterAdapter.checkedKeys
            if (keys.isEmpty()) return@button
            AlertDialog.Builder(activity)
                .setMessage(activity.getString(R.string.confirm_delete_tracks, keys.size))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.remove_from_list) { _, _ ->
                    saveQueue(queue.filterNot { it.key in keys })
                    showBookQueue(id)
                }.show()
        }.isEnabled = chapterAdapter.checkedCount > 0
    }

    /** 仅在已保存章节页显示缓存工具。 */
    private fun hideCacheActions() {
        cacheActions.visibility = View.GONE
        cacheStatus.visibility = View.GONE
    }

    /** 显示缓存进度和任务列表，移除所有批量操作。返回 Unit，无额外异常。 */
    private fun renderCacheActions() {
        cacheActions.visibility = View.VISIBLE
        cacheActions.removeAllViews()
        button(cacheActions, R.string.online_cache_list, true) { cacheQueueDialog.show() }
        val summary = cacheSummary(activity, ChapterCache.progress)
        cacheStatus.visibility = if (summary == null) View.GONE else View.VISIBLE
        cacheStatus.text = summary
    }

    /**
     * 缓存用户主动点选的单章。
     * @param track 章节行对应的曲目
     * @return Unit，无法排队时提示原因，无额外异常
     */
    private fun startCache(track: Track) {
        val chapter = track.online ?: return
        if (!ChapterCache.download(activity, chapter)) {
            val message = if (ChapterCache.isCoolingDown(activity)) R.string.online_cache_cooldown
                else R.string.online_cache_already_queued
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 复用本地播放列表的管理菜单，允许重命名或删除在线分组。
     * @param model 当前分组的卡片数据
     */
    private fun showBookMenu(model: PlaylistModel) {
        val choices = arrayOf(activity.getString(R.string.rename_current), activity.getString(R.string.delete_current),
            activity.getString(R.string.online_cache_clear))
        AlertDialog.Builder(activity).setTitle(model.name).setItems(choices) { _, index ->
            if (index == 0) renameBook(model)
            else if (index == 2) confirmClearCache(model)
            else AlertDialog.Builder(activity)
                .setMessage(activity.getString(R.string.online_remove_book, model.name))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete) { _, _ ->
                    val id = model.id.toInt()
                    saveQueue(queue.filterNot { it.online?.bookId == id })
                    preferences.edit().remove("book_title_$id").apply()
                    showQueue()
                }.show()
        }.setNegativeButton(R.string.cancel, null).show()
    }

    /**
     * 释放一本书的缓存空间并保留队列和收听记录。
     * @param model 当前书籍分组
     */
    private fun confirmClearCache(model: PlaylistModel) {
        AlertDialog.Builder(activity)
            .setMessage(activity.getString(R.string.online_cache_clear_confirm, model.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.online_cache_clear) { _, _ ->
                if (!ChapterCache.clearBook(activity, model.id.toInt())) {
                    Toast.makeText(activity, R.string.online_cache_busy, Toast.LENGTH_SHORT).show()
                }
            }.show()
    }

    /**
     * 更改分组显示名，保留原书籍 ID。
     * @param model 用户正在重命名的作品分组
     */
    private fun renameBook(model: PlaylistModel) {
        val input = EditText(activity).apply {
            setSingleLine(true)
            setText(model.name)
            setSelection(text.length)
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.rename_current)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) preferences.edit().putString("book_title_${model.id}", name).apply()
                refreshBookCards()
            }.show()
    }

    /**
     * 返回指定作品的队列快照，供恢复播放和队列展示使用。无异常。
     * @param id 书籍 ID
     * @return 按章号排序的已添加章节
     */
    fun tracksForBook(id: Int?): List<Track> = queue.filter { it.online?.bookId == id }

    /**
     * 读取用户重命名后的书名，默认保留站点书名。
     * @param id 书籍 ID
     * @param tracks 该书已加入的章节
     * @return 分组显示名
     */
    private fun bookTitle(id: Int, tracks: List<Track>): String =
        preferences.getString("book_title_$id", null)
            ?: tracks.firstNotNullOfOrNull { it.online?.bookTitle }
            ?: tracks.first().title.substringBeforeLast(" · ")

    /**
     * 按批次写入本地队列文件，并同步正在播放的服务。
     * @param tracks 写入的在线曲目
     * @return Unit，无额外异常
     */
    private fun saveQueue(tracks: List<Track>) {
        val removed = queue.mapNotNull { it.online?.bookId }.toSet() - tracks.mapNotNull { it.online?.bookId }.toSet()
        queue = tracks
        val data = JSONArray()
        tracks.forEach { data.put(it.toJson()) }
        preferences.edit().putString("tracks", data.toString()).apply()
        queueChanged(tracks, removed)
    }

    /**
     * 为列表切换单选浏览或多选模式。
     * @param titles 列表行标题
     * @param multiple 是否显示勾选框
     */
    private fun setRows(titles: List<String>, multiple: Boolean = false) {
        configureList(ColorDrawable(color(R.color.divider)), dp(1),
            if (multiple) ListView.CHOICE_MODE_MULTIPLE else ListView.CHOICE_MODE_NONE)
        list.adapter = ArrayAdapter(activity,
            if (multiple) android.R.layout.simple_list_item_multiple_choice else android.R.layout.simple_list_item_1,
            titles,
        )
    }

    /**
     * 按当前页面切换列表行间距和选择模型。
     * @param divider 分隔线样式
     * @param height 分隔线高度
     * @param choiceMode Android 列表选择模式
     */
    private fun configureList(divider: ColorDrawable, height: Int, choiceMode: Int) {
        list.clearChoices()
        list.divider = divider
        list.dividerHeight = height
        list.choiceMode = choiceMode
    }

    /**
     * 异步执行站点请求，切页时忽略旧回调。
     * @param repeat 请求失败时的重试操作
     * @param operation 后台工作
     * @param success 主线程结果处理
     * @return Unit，未授权时跳过请求，无额外异常
     */
    private fun <T> fetch(repeat: () -> Unit, operation: () -> T, success: (T) -> Unit) {
        if (!StoryAccess.enabled(activity)) return
        cancelRequest()
        val token = generation
        status.setText(R.string.online_loading)
        request = worker.submit {
            val result = runCatching(operation)
            activity.runOnUiThread {
                if (token != generation || activity.isDestroyed) return@runOnUiThread
                request = null
                result.fold(onSuccess = success, onFailure = { error ->
                    val message = (error as? Ting55.SiteException)?.messageRes ?: R.string.online_unavailable
                    status.setText(message)
                    retry = repeat
                    actions.removeAllViews()
                    if (screen == Screen.CHAPTERS) button(actions, R.string.back, true) { back() }
                    button(actions, R.string.online_retry, true) { retry?.invoke() }
                })
            }
        }
    }

    /** 作废后台请求与未完成书目。@return Unit，无异常。 */
    private fun cancelRequest() {
        generation++
        preview = null
        request?.cancel(true)
        request = null
        retry = null
    }

    /** @return 水平操作栏 */
    private fun toolbar() = LinearLayout(activity).apply { orientation = HORIZONTAL }

    /**
     * 向操作栏加入按钮。
     * @param parent 操作栏
     * @param label 文案资源
     * @param weighted 是否均分行宽
     * @param click 点击处理
     * @return 允许较长译文换行的按钮，无额外异常
     */
    private fun button(parent: LinearLayout, label: Int, weighted: Boolean, click: () -> Unit): Button =
        Button(activity).apply {
            setText(label)
            textSize = 14f
            isAllCaps = false
            minWidth = 0
            maxLines = 2
            setPadding(dp(4), 0, dp(4), 0)
            setTextColor(ColorStateList.valueOf(color(R.color.text_primary)))
            setOnClickListener { click() }
            parent.addView(this, if (weighted) LayoutParams(0, dp(48), 1f) else LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        }

    /** @param resource 颜色资源 @return 当前主题下的颜色 */
    @Suppress("DEPRECATION")
    private fun color(resource: Int): Int = resources.getColor(resource)

    /** @param value dp 值 @return 对应像素值 */
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}


/**
 * 从本地读取持久化章节，不触发联网，供页面和桌面播放共用。
 * @param context 应用或页面上下文
 * @return 有效的在线曲目，数据损坏时返回空列表，无额外异常
 */
internal fun readOnlineQueue(context: android.content.Context): List<Track> = runCatching {
    val preferences = context.getSharedPreferences("ting55_online_queue", android.content.Context.MODE_PRIVATE)
    val values = JSONArray(preferences.getString("tracks", "[]"))
    (0 until values.length()).mapNotNull { index -> values.optJSONObject(index)?.let(Track::fromJson) }
        .filter { it.online != null }
}.getOrDefault(emptyList())
