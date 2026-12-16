// TrackAdapter.kt v1.9.8 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-16T08:31:54+08:00
// desc: 仅渲染本地音轨状态、选择和序号，删除缓存控件绑定。

package net.tech30.pplayer

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView

/**
 * 抽屉里的曲目行。编辑态显示复选框，普通态点击即播放。
 *
 * 用 BaseAdapter + convertView 复用：列表可能有几百条，逐条 new View 在
 * 软件渲染的模拟器上会掉帧。
 */
class TrackAdapter(private val context: Context) : BaseAdapter() {

    private var items: List<Track> = emptyList()
    private var playingKey: String? = null
    private var editMode = false
    private val checked = HashSet<String>()

    fun setItems(newItems: List<Track>, playingKey: String?) {
        items = newItems
        this.playingKey = playingKey
        // 列表变化后清掉失效勾选，避免移除到一半的 key 残留
        val valid = newItems.mapTo(HashSet()) { it.key }
        checked.retainAll(valid)
        notifyDataSetChanged()
    }

    fun setEditMode(enabled: Boolean) {
        editMode = enabled
        if (!enabled) checked.clear()
        notifyDataSetChanged()
    }

    val isEditMode: Boolean
        get() = editMode

    val checkedKeys: Set<String>
        get() = checked.toSet()

    val checkedCount: Int
        get() = checked.size

    fun toggleAll() {
        if (checked.size == items.size) checked.clear() else items.forEach { checked.add(it.key) }
        notifyDataSetChanged()
    }

    override fun getCount(): Int = items.size

    override fun getItem(position: Int): Track = items[position]

    override fun getItemId(position: Int): Long = position.toLong()

    override fun isEnabled(position: Int): Boolean = !editMode || true

    /**
     * 渲染本地曲目，平板额外显示桌面序号和当前曲目高亮。
     *
     * @param position 行号
     * @param convertView 复用视图，可能为 null 或布局不符
     * @param parent 宿主 AdapterView
     * @return 本地化的曲目行，无额外异常
     */
    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view = convertView ?: LayoutInflater.from(context)
            .inflate(R.layout.item_track, parent, false)
        val title = view.findViewById<TextView>(R.id.trackTitle)
        val subtitle = view.findViewById<TextView>(R.id.trackSubtitle)
        val checkBox = view.findViewById<CheckBox>(R.id.trackCheck)
        val badge = view.findViewById<ImageView>(R.id.nowPlayingIcon)

        val track = items[position]
        title.text = track.displayTitle(context)
        // 播放期失败过的曲目：副标题直接写原因并置灰，用户不必再点一次去撞墙
        val failure = if (track.isBuiltIn) null else DecoderProbe.failureOf(track.title)
        val detail = when {
            failure != null -> failure
            track.isBuiltIn -> context.getString(R.string.builtin_source)
            else -> AudioIndex.displayName(track.uri!!, context)
        }
        // 标题本身就是文件名时不再重复一遍，留白比复读清楚
        subtitle.text = if (detail == track.title) "" else detail
        val disabled = failure != null
        title.alpha = if (disabled) 0.4f else 1f
        subtitle.alpha = if (disabled) 0.55f else 1f
        badge.visibility = if (track.key == playingKey) View.VISIBLE else View.INVISIBLE
        if (context.resources.configuration.smallestScreenWidthDp >= 600) {
            val selected = track.key == playingKey
            val tint = if (selected) 0xff62ead5.toInt() else 0xfff6f7fa.toInt()
            title.setTextColor(tint)
            badge.visibility = View.GONE
            val row = view as android.widget.LinearLayout
            val number = row.tag as? TextView ?: TextView(context).also {
                row.tag = it
                row.addView(it, 0, android.widget.LinearLayout.LayoutParams(
                    (32 * context.resources.displayMetrics.density).toInt(), -2))
            }
            number.visibility = if (editMode) View.GONE else View.VISIBLE
            number.textSize = 12f
            number.text = if (selected) "▸" else (position + 1).toString().padStart(2, '0')
            number.setTextColor(if (selected) tint else 0xffa3a6b0.toInt())
            row.background = if (selected) android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 12 * context.resources.displayMetrics.density
                setColor(0xff1d262c.toInt())
            } else null
        }
        if (editMode) {
            checkBox.visibility = View.VISIBLE
            checkBox.isChecked = track.key in checked
            // 整行点击切换勾选，所以复选框自身不吃事件
            checkBox.isClickable = false
            view.setOnClickListener {
                if (track.key in checked) checked.remove(track.key) else checked.add(track.key)
                notifyDataSetChanged()
                onSelectionChanged?.invoke(checked.size)
            }
        } else {
            checkBox.visibility = View.GONE
            // 普通态的点击交给 AdapterView.OnItemClickListener：
            // 在 getView 里 setOnClickListener 会因 convertView 复用与 item id 混淆而选错行。
            view.setOnClickListener(null)
            view.isClickable = false
        }
        return view
    }

    var onSelectionChanged: ((Int) -> Unit)? = null
}
