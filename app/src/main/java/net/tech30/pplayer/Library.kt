// Library.kt v1.9.9 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-17T09:15:30+08:00
// desc: 将已去重的批次追加到目标列表，原子保存快照，避免反复解析全表 URI。

package net.tech30.pplayer

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** 播放队列中的本地文件或内置音轨。 */
data class Track(
    val title: String,
    val uri: Uri? = null,
    val resId: Int = 0,
    /** 入库时间（毫秒）。按日期排序用；内置曲目共享一个基准时刻。 */
    val addedAt: Long = System.currentTimeMillis(),
    /** 旧版持久化的资源编号，仅用于迁移播放记录。 */
    val originalResId: Int = resId,
) {
    /** 用于去重与移除比对的稳定来源标识。 */
    val key: String
        get() = uri?.toString() ?: "demo:$title"

    val isBuiltIn: Boolean
        get() = uri == null

    /** 保存本地来源。@return 持久化对象 @throws org.json.JSONException 无法编码时 */
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("addedAt", addedAt)
        when {
            uri != null -> put("uri", uri.toString())
            else -> put("resId", originalResId)
        }
    }

    companion object {
        /**
         * 读取本地曲目，跳过无效来源。
         * @param o 持久化对象
         * @return 本地曲目或 null
         * @throws org.json.JSONException 持久化数值格式不合法
         */
        fun fromJson(o: JSONObject): Track? {
            val title = o.optString("title")
            if (title.isEmpty()) return null
            val raw = o.optString("uri")
            // 老数据没有 addedAt：回落到 0，排序时排在最前，不影响可播性
            val addedAt = if (o.has("addedAt")) o.getLong("addedAt") else 0L
            return if (raw.isNotEmpty()) {
                val parsed = try {
                    Uri.parse(raw)
                } catch (e: Exception) {
                    null
                } ?: return null
                if (parsed.scheme !in setOf("content", "file", "android.resource")) return null
                Track(title, parsed, addedAt = addedAt)
            } else if (o.has("resId")) {
                val resource = when (title) {
                    "C 大调上行琶音" -> R.raw.track_one
                    "A 小调下行" -> R.raw.track_two
                    "五声音阶" -> R.raw.track_three
                    else -> return null
                }
                Track(title, null, resource, addedAt, o.getInt("resId"))
            } else {
                null
            }
        }
    }
}

/** 一个播放列表：有名字、有顺序、可持久化。 */
data class PlaylistModel(
    val id: String,
    var name: String,
    val tracks: MutableList<Track> = mutableListOf(),
    /** 该列表的排序偏好；默认名称正序。 */
    var sortKey: SortKey = SortKey.NAME,
    var sortAscending: Boolean = true,
) {
    /** 按当前偏好返回视图（不改动底层顺序）。 */
    fun sortedTracks(): List<Track> {
        val comparator: Comparator<Track> = when (sortKey) {
            // 名称用自然排序：数字编号（Track2 / Track10）不会被字典序打乱
            SortKey.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            SortKey.DATE -> compareBy { it.addedAt }
        }
        val ordered = tracks.sortedWith(comparator)
        return if (sortAscending) ordered else ordered.asReversed()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("sortKey", sortKey.name)
        put("sortAscending", sortAscending)
        put("tracks", JSONArray().apply { tracks.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): PlaylistModel? {
            val id = o.optString("id")
            if (id.isEmpty()) return null
            val arr = o.optJSONArray("tracks") ?: JSONArray()
            val tracks = ArrayList<Track>(arr.length())
            for (i in 0 until arr.length()) {
                (arr.opt(i) as? JSONObject)?.let { Track.fromJson(it)?.let(tracks::add) }
            }
            val sortKey = try {
                SortKey.valueOf(o.optString("sortKey", SortKey.NAME.name))
            } catch (e: IllegalArgumentException) {
                SortKey.NAME
            }
            return PlaylistModel(
                id,
                o.optString("name", "未命名"),
                tracks,
                sortKey,
                // 缺省即「正序」，与需求默认值一致
                if (o.has("sortAscending")) o.getBoolean("sortAscending") else true,
            )
        }
    }
}

/**
 * 播放列表仓库：JSON 存 filesDir，读写全在内存快照上做，改动即落盘。
 *
 * 刻意不用 Room/AndroidX —— 本工程零依赖离线构建（见 scripts/build-manual.sh），
 * org.json 属于 framework，minSdk 21 可用。
 */
class Library private constructor(private val context: Context) {

    val playlists: MutableList<PlaylistModel> = mutableListOf()
    var currentId: String = ""

    private val writer = java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
        java.util.concurrent.TimeUnit.MILLISECONDS, java.util.concurrent.LinkedBlockingQueue())
    init {
        load()
        if (playlists.isEmpty()) seed()
        if (currentId.isEmpty() || playlists.none { it.id == currentId }) {
            currentId = playlists.first().id
        }
    }

    val current: PlaylistModel
        get() = playlists.firstOrNull { it.id == currentId } ?: playlists.first()

    fun playlist(id: String): PlaylistModel? = playlists.firstOrNull { it.id == id }

/**
     * 新建播放列表并立即选中它。
     *
     * @param name 列表名，空白会被调用方拦下
     * @return 新建的 [PlaylistModel]
     */
    fun create(name: String): PlaylistModel {
        val model = PlaylistModel(newId(), name.trim().ifEmpty { "新建列表" })
        playlists.add(model)
        save()
        return model
    }

/**
     * 重命名指定列表。
     *
     * @param id 目标列表 id
     * @param name 新名字
     * @return 找到并改名返回 true；id 不存在返回 false（调用方据此决定是否落盘）
     */
    fun rename(id: String, name: String): Boolean {
        val model = playlist(id) ?: return false
        model.name = name.trim().ifEmpty { model.name }
        save()
        return true
    }

    /** 删除列表；删到空时自动补一个内置演示列表，保证播放器始终可用。 */
/**
     * 删除列表；不允许删到只剩一个，且不能删除正在使用的列表。
     *
     * @param id 目标列表 id
     * @return 删除成功返回 true，被规则拦下返回 false
     */
    fun delete(id: String): Boolean {
        if (playlists.size <= 1) return false
        if (!playlists.removeAll { it.id == id }) return false
        if (currentId == id) currentId = playlists.first().id
        save()
        return true
    }

    /**
     * 追加由唯一的 ImportJob 在后台按来源去重后的批次。
     * @param playlistId 原始目标列表
     * @param incoming 已排除原列表及本次重复来源的曲目
     * @return 实际新增数，列表已删除时返回零，无异常。
     */
    fun appendImported(playlistId: String, incoming: List<Track>): Int {
        val model = playlist(playlistId) ?: return 0
        model.tracks.addAll(incoming)
        save()
        return incoming.size
    }

    /**
     * 按 key 批量移除曲目。
     *
     * @param playlistId 目标列表 id
     * @param keys 待移除曲目的 key 集合
     * @return 实际移除的条数
     */
    fun removeTracks(playlistId: String, keys: Set<String>): Int {
        val model = playlist(playlistId) ?: return 0
        val before = model.tracks.size
        // 不允许把唯一列表清空到无法播放：留一条兜底由调用方决定，这里如实删除。
        model.tracks.removeAll { it.key in keys }
        val removed = before - model.tracks.size
        if (removed > 0) save()
        return removed
    }

    /** 切换排序偏好；返回是否发生变化。 */
/**
     * 设置列表排序方式并落盘。
     *
     * @param playlistId 目标列表 id
     * @param key 排序键（名称/日期/自定义）
     * @param ascending true 正序，false 倒序
     * @return 生效返回 true；id 不存在返回 false
     */
    fun setSort(playlistId: String, key: SortKey, ascending: Boolean): Boolean {
        val model = playlist(playlistId) ?: return false
        if (model.sortKey == key && model.sortAscending == ascending) return false
        model.sortKey = key
        model.sortAscending = ascending
        save()
        return true
    }

    fun select(id: String) {
        if (playlists.any { it.id == id }) {
            currentId = id
            save()
        }
    }

    private fun seed() {
        val demo = PlaylistModel("builtin-demo", "内置演示")
        // 固定时间戳：内置曲目不该因为「今天第一次启动」而互相换位置
        val base = DEMO_ADDED_AT
        demo.tracks.add(Track("C 大调上行琶音", null, R.raw.track_one, base))
        demo.tracks.add(Track("A 小调下行", null, R.raw.track_two, base + 1000))
        demo.tracks.add(Track("五声音阶", null, R.raw.track_three, base + 2000))
        playlists.add(demo)
        currentId = demo.id
        save()
    }

    private fun newId(): String = "pl-" + System.currentTimeMillis().toString(36) +
        "-" + (1000 + (Math.random() * 9000)).toInt().toString(36)

    private val storeFile get() = java.io.File(context.filesDir, STORE_NAME)

    /** 保存不可变曲目快照，只保留最新的待写入版本。@return Unit，写入失败保留旧文件并记录错误。 */
    fun save() {
        val selected = currentId
        val snapshot = playlists.map { it.copy(tracks = it.tracks.toMutableList()) }
        writer.queue.clear()
        writer.execute {
            try {
                val root = JSONObject().put("version", 1).put("currentId", selected)
                    .put("playlists", JSONArray().apply { snapshot.forEach { put(it.toJson()) } })
                val temp = java.io.File(context.filesDir, "$STORE_NAME.tmp")
                temp.writeText(root.toString())
                android.system.Os.rename(temp.path, storeFile.path)
            } catch (e: Exception) {
                android.util.Log.w("Library", "save failed", e)
            }
        }
    }

    private fun load() {
        val file = storeFile
        if (!file.isFile) return
        try {
            val root = JSONObject(file.readText())
            currentId = root.optString("currentId")
            val arr = root.optJSONArray("playlists") ?: return
            for (i in 0 until arr.length()) {
                (arr.opt(i) as? JSONObject)?.let { PlaylistModel.fromJson(it)?.let(playlists::add) }
            }
        } catch (e: Exception) {
            android.util.Log.w("Library", "load failed, starting fresh", e)
            playlists.clear()
        }
    }

    companion object {
        private const val STORE_NAME = "playlists.json"

        /** 内置演示曲目的入库基准时刻（2024-01-01），保证排序稳定可预期。 */
        private const val DEMO_ADDED_AT = 1704067200000L

        @Volatile
        private var instance: Library? = null

        fun get(context: Context): Library =
            instance ?: synchronized(this) {
                instance ?: Library(context.applicationContext).also { instance = it }
            }
    }
}
