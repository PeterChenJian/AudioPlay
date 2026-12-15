// PlaylistAdapter.kt v1.9.5 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-15T22:53:39+08:00
// desc: 分离卡片浏览、续播与管理操作，禁用空列表的播放按钮。

package net.tech30.pplayer

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView

/**
 * 「选播放列表」页的卡片：名称 + 曲数 + 正在播放标记，右侧 ⋮ 打开管理菜单。
 *
 * 换成竖向卡片是为了替掉原来的横向 pill 条 —— 列表一多就得左右滑，
 * 用户既看不见全貌也不知道自己在哪里。
 */
class PlaylistAdapter(private val context: Context) : BaseAdapter() {

    private var items: List<PlaylistModel> = emptyList()
    private var currentId: String = ""
    /** 正在播放的列表 id；只有它对应的卡片显示标记。 */
    private var playingId: String? = null

/**
     * 换入新一批列表并刷新。
     *
     * @param items 播放列表（顺序即展示顺序）
     * @param currentId 当前打开的列表 id，用于高亮
     * @param playingId 正在出声的列表 id；null 表示没有曲目在播
     */
    fun setItems(items: List<PlaylistModel>, currentId: String, playingId: String?) {
        this.items = items
        this.currentId = currentId
        this.playingId = playingId
        notifyDataSetChanged()
    }

    /** 整行点击 → 进入该列表。由 Activity 注入。 */
    var onPlayClick: ((PlaylistModel) -> Unit)? = null
    var onRowClick: ((PlaylistModel) -> Unit)? = null

/** 播放列表条数（无分页，全量常驻）。 */
    override fun getCount(): Int = items.size

/**
     * @param position 行号
     * @return 该行对应的 [PlaylistModel]
     */
    override fun getItem(position: Int): PlaylistModel = items[position]

    override fun getItemId(position: Int): Long = position.toLong()

/**
     * 渲染一行卡片：首字母徽标、名称、曲数、在播标记、⋮ 操作按钮。
     * ⋮ 的点击只作用于该行菜单，不冒泡成行点击（否则点菜单会顺带切歌）。
     *
     * @param position 行号
     * @param convertView 复用视图，可能为 null 或布局不符
     * @param parent 宿主 AdapterView
     * @return 本地化的列表卡片，无额外异常
     */
    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view = convertView ?: LayoutInflater.from(context)
            .inflate(R.layout.item_playlist, parent, false)
        val row = view.findViewById<View>(R.id.playlistCardRoot)
        val initial = view.findViewById<TextView>(R.id.playlistInitial)
        val name = view.findViewById<TextView>(R.id.playlistName)
        val meta = view.findViewById<TextView>(R.id.playlistMeta)
        val badge = view.findViewById<ImageView>(R.id.playlistNowPlaying)
        val rail = view.findViewById<View>(R.id.playlistRail)
        val play = view.findViewById<ImageButton>(R.id.playlistPlayButton)
        val menu = view.findViewById<ImageButton>(R.id.playlistMenuButton)

        val model = items[position]
        name.text = model.displayName(context)
        play.contentDescription = context.getString(R.string.play) + " · " + name.text
        play.isEnabled = model.tracks.isNotEmpty()
        play.alpha = if (play.isEnabled) 1f else 0.35f
        play.setOnClickListener { onPlayClick?.invoke(model) }
        meta.text = context.getString(R.string.playlist_tracks_format, model.tracks.size)
        val selected = model.id == currentId
        view.isSelected = selected
        rail.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        initial.text = name.text.toString().trim().take(1).ifEmpty { "♪" }
        // 徽底色随选中档位走，和卡片面保持同一层明暗关系
        (initial.background as? GradientDrawable)?.setColor(
            context.getColor(if (selected) R.color.surface_container_highest else R.color.surface_container_low),
        )
        initial.setTextColor(
            context.getColor(if (selected) R.color.accent else R.color.text_secondary),
        )
        badge.visibility = if (model.id == playingId) View.VISIBLE else View.INVISIBLE

        // 菜单按钮自己吃掉点击，避免一次操作同时触发「进入列表」
        menu.setOnClickListener { onMenuClick?.invoke(model) }
        // 行点击挂在内容层而不是 AdapterView：卡片根是 FrameLayout 且内含可聚焦的
        // ⋮ 按钮，AdapterView 在这种结构下不会把触摸派发成 item click。
        row.setOnClickListener { onRowClick?.invoke(model) }
        return view
    }

    var onMenuClick: ((PlaylistModel) -> Unit)? = null
}
