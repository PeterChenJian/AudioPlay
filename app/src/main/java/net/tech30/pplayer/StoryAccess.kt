// StoryAccess.kt v1.9.6 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T13:55:08+08:00
// updated: 2026-12-15T23:02:29+08:00
// desc: 撤回在线授权时停止临时传输并清理临时文件，保留用户手动缓存。

package net.tech30.pplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object StoryAccess {
    private const val TERMS_REVISION = 1

    /**
     * 检查当前条款是否已被主动接受。
     * @param context 应用或页面上下文
     * @return 在线故事是否已开启，无额外异常
     */
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences("story_access", Context.MODE_PRIVATE).getInt("revision", 0) == TERMS_REVISION

    /**
     * 记录同意版本或撤回同意。
     * @param context 应用或页面上下文
     * @param enabled 开启或关闭
     * @return Unit，无额外异常
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences("story_access", Context.MODE_PRIVATE).edit()
            .putInt("revision", if (enabled) TERMS_REVISION else 0).apply()
        if (!enabled) ListeningCache.clear(context)
    }

    /**
     * 只有勾选并确认全部条款后才开启，取消或返回保持关闭。
     * @param activity 当前播放页面
     * @param accepted 同意后打开在线标签的回调
     * @return Unit，无额外异常
     */
    fun request(activity: Activity, accepted: () -> Unit) {
        val pad = (22 * activity.resources.displayMetrics.density).toInt()
        val check = CheckBox(activity).apply { setText(R.string.terms_accept) }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(activity).apply {
                setText(R.string.terms_body)
                textSize = 15f
                setLineSpacing(0f, 1.15f)
            })
            addView(check)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.terms_title)
            .setView(ScrollView(activity).apply { addView(content) })
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.terms_enable) { _, _ ->
                if (check.isChecked) {
                    setEnabled(activity, true)
                    accepted()
                }
            }.show()
        val enable = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        enable.isEnabled = false
        check.setOnCheckedChangeListener { _, checked -> enable.isEnabled = checked }
    }
}
