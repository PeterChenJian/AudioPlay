// AppLanguage.kt v1.8.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T13:55:08+08:00
// updated: 2026-12-15T16:10:04+08:00
// desc: 统一系统和应用语言选择，在保留原始曲目数据的同时本地化演示内容，迁入 PPlayer 包。

package net.tech30.pplayer

import android.app.Activity
import android.app.AlertDialog
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

object AppLanguage {
    private val tags = arrayOf("", "zh-Hans", "zh-Hant", "en", "ja", "ko", "es", "fr")

    /**
     * 在没有系统应用语言 API 的版本应用保存的语言。
     * @param base 原始上下文
     * @return 对应语言的上下文，跟随系统时返回原对象，无额外异常
     */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = base.getSharedPreferences("language", Context.MODE_PRIVATE).getString("tag", "").orEmpty()
        if (tag.isEmpty()) return base
        return base.createConfigurationContext(Configuration(base.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        })
    }

    /**
     * 以各语言自称展示单选列表，保存后重建界面。
     * @param activity 当前播放器页面
     * @return Unit，无额外异常
     */
    fun choose(activity: Activity) {
        val names = arrayOf(activity.getString(R.string.follow_system), "简体中文", "繁體中文", "English",
            "日本語", "한국어", "Español", "Français")
        val prefs = activity.getSharedPreferences("language", Context.MODE_PRIVATE)
        val current = if (Build.VERSION.SDK_INT >= 33)
            activity.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        else prefs.getString("tag", "")
        AlertDialog.Builder(activity).setTitle(R.string.language)
            .setSingleChoiceItems(names, tags.indexOf(current).coerceAtLeast(0)) { dialog, index ->
                dialog.dismiss()
                val tag = tags[index]
                if (Build.VERSION.SDK_INT >= 33) {
                    activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
                } else if (current != tag) {
                    prefs.edit().putString("tag", tag).apply()
                    activity.recreate()
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }
}

/**
 * 本地化演示曲目及章节编号，不改写保存在队列中的文件名。
 * @param context 当前界面或服务上下文
 * @return 显示标题，无额外异常
 */
fun Track.displayTitle(context: Context): String {
    online?.let { episode ->
        episode.bookTitle?.let { return context.getString(R.string.online_track_title, it, episode.number) }
    }
    return when (resId) {
        R.raw.track_one -> context.getString(R.string.demo_one)
        R.raw.track_two -> context.getString(R.string.demo_two)
        R.raw.track_three -> context.getString(R.string.demo_three)
        else -> title
    }
}

/**
 * 仅本地化初始演示列表，保留用户改名。
 * @param context 界面上下文
 * @return 列表显示名，无额外异常
 */
fun PlaylistModel.displayName(context: Context): String =
    if (id == "builtin-demo" && name == "内置演示") context.getString(R.string.demo_name) else name
