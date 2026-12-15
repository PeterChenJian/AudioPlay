// TabletLayout.kt v1.9.3 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T20:59:58+08:00
// updated: 2026-12-15T21:13:08+08:00
// desc: 为平板提供桌面顶部栏、七键播控和右侧曲目区，留出切页指示器空间。
package net.tech30.pplayer

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import net.tech30.pplayer.databinding.ActivityMainBinding

/** 平板复用手机原有控件及监听器，避免在两栏之间复制播放状态。 */
internal class TabletLayout(private val b: ActivityMainBinding) {
    private val context = b.root.context
    private val mint = Color.rgb(98,234,213)
    private val base = Color.rgb(16,17,22)
    private val panel = Color.rgb(23,24,31)
    private val surface = Color.rgb(34,36,45)
    private val album = TextView(context)
    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val stage = b.vinylView.parent as PlayerStage

    /** @param n 设计尺寸 @return 像素值，无异常。 */
    private fun dp(n: Int) = (n * context.resources.displayMetrics.density + 0.5f).toInt()

    /** @param color 背景色 @return 独立圆角背景，无异常。 */
    private fun tile(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(10).toFloat()
        setStroke(dp(1), 0x16ffffff)
    }

    /** @return 垂直居中的水平容器，无异常。 */
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }

    /**
     * 移动已有控件并更新布局参数。
     * @param child 被移动的视图
     * @param w 像素宽度或系统布局常量
     * @param h 像素高度或系统布局常量
     * @param weight 剩余空间权重
     * @return Unit，无异常。
     */
    private fun LinearLayout.put(child: View, w: Int, h: Int, weight: Float = 0f) {
        (child.parent as? ViewGroup)?.removeView(child)
        addView(child, LinearLayout.LayoutParams(w, h, weight))
    }

    /** 按桌面版组织顶栏、播放区和列表。@return Unit，无异常。 */
    fun install() {
        val shell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(base)
        }
        val header = row().apply {
            setBackgroundColor(0xff14151b.toInt())
            setPadding(dp(18), 0, dp(18), 0)
        }
        header.put(ImageView(context).apply { setImageResource(R.mipmap.ic_launcher) }, dp(30), dp(30))
        header.put(TextView(context).apply {
            text = "PPlayer"
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }, dp(84), match)
        b.versionText.gravity = Gravity.CENTER
        b.versionText.text = "v" + BuildConfig.VERSION_NAME
        header.put(b.versionText, -2, dp(44))
        header.put(Space(context), 0, 1, 1f)
        b.languageButton.background = tile(surface)
        header.put(b.languageButton, -2, dp(42))
        shell.put(header, match, dp(58))
        val body = row()
        shell.put(body, match, 0, 1f)
        val deck = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(base)
        }
        body.put(deck, 0, match, 1.43f)
        val width = context.resources.configuration.screenWidthDp
        body.put(b.scrim, dp(maxOf(width * 100 / 243, minOf(344, width / 2))), match)
        b.root.removeAllViews()
        b.root.addView(shell, FrameLayout.LayoutParams(match, match))
        stage.setPadding(dp(20),dp(20),dp(20),dp(42))
        deck.put(stage, match, 0, 1f)
        album.gravity = Gravity.CENTER
        album.textSize = 12f
        album.setTextColor(mint)
        album.setSingleLine()
        deck.put(album, match, dp(26))
        b.titleText.gravity = Gravity.CENTER
        b.titleText.textSize = 22f
        deck.put(b.titleText, match, dp(42))
        b.seekBar.progressTintList = ColorStateList.valueOf(mint)
        b.seekBar.thumbTintList = ColorStateList.valueOf(mint)
        deck.put(b.seekBar, match, dp(28))
        val times = row()
        times.setPadding(dp(16), 0, dp(16), 0)
        times.put(b.elapsedText, -2, -2)
        b.statusText.gravity = Gravity.CENTER
        times.put(b.statusText, 0, -2, 1f)
        times.put(b.remainingText, -2, -2)
        deck.put(times, match, dp(22))
        val controls = row()
        val buttons = listOf(b.repeatButton, b.previousButton, b.rewindFiveButton, b.playPauseButton,
            b.forwardFiveButton, b.nextButton, b.playlistButton)
        for (button in buttons) {
            val main = button === b.playPauseButton
            button.setPadding(dp(5),dp(5),dp(5),dp(5))
            button.scaleType = ImageView.ScaleType.CENTER
            if (main) {
                button.backgroundTintList = ColorStateList.valueOf(mint)
                button.imageTintList = ColorStateList.valueOf(base)
            }
            controls.put(button, if (main) dp(60) else 0, dp(if (main) 60 else 44), if (main) 0f else 1f)
        }
        deck.put(controls, minOf(dp(490), dp(context.resources.configuration.screenWidthDp * 49 / 100)), dp(94))
        installLibrary()
    }

    /** 将切换、创建、编辑与导入、排序分两行放置。@return Unit，无异常。 */
    private fun installLibrary() {
        b.sheet.setBackgroundColor(panel)
        b.sheet.removeView(b.playlistTabs)
        b.sheet.addView(b.playlistTabs, 0)
        b.localPlaylistTab.setText(R.string.playlist)
        b.localPlaylistTab.setPadding(0,0,0,0)
        b.onlinePlaylistTab.setPadding(0,0,0,0)
        b.storySwitch.visibility = View.GONE
        b.playlistTabs.setPadding(dp(8),0,dp(8),0)
        b.trackHeaderTitle.apply {
            background = tile(surface)
            setPadding(dp(10),0,dp(6),0)
            gravity = Gravity.CENTER_VERTICAL
            textSize = 14f
            setOnClickListener { b.backButton.performClick() }
        }
        b.backButton.visibility = View.GONE
        b.trackHeader.removeAllViews()
        b.trackHeader.put(b.trackHeaderTitle, 0, dp(44), 1f)
        b.createPlaylistButton.apply {
            text = "+"
            contentDescription = context.getString(R.string.new_playlist)
            setCompoundDrawables(null,null,null,null)
            setPadding(0,0,0,0)
            textSize = 23f
            background = tile(0xff1d3539.toInt())
        }
        b.trackHeader.put(Space(context),dp(6),1)
        b.trackHeader.put(b.createPlaylistButton,dp(44),dp(44))
        b.trackHeader.put(Space(context),dp(6),1)
        b.editButton.background = tile(surface)
        b.trackHeader.put(b.editButton,-2,dp(44))
        b.trackHeader.setPadding(dp(12),dp(6),dp(12),dp(8))
        val actions = b.addFileButton.parent as LinearLayout
        actions.removeAllViews()
        actions.setPadding(dp(12),0,dp(12),dp(12))
        for (button in listOf(b.addFileButton,b.addFolderButton)) {
            button.textSize = 12f
            button.setPadding(dp(4),0,dp(4),0)
            button.compoundDrawablePadding = dp(2)
            button.background = tile(surface)
            actions.put(button,0,dp(44),1f)
            actions.put(Space(context),dp(6),1)
        }
        val sort = Button(context).apply {
            setText(R.string.sort)
            isAllCaps = false
            textSize = 12f
            setPadding(0,0,0,0)
            background = tile(surface)
            setOnClickListener { b.sortButton.performClick() }
        }
        actions.put(sort,0,dp(44),1f)
        val footer = row()
        footer.setPadding(dp(12),0,dp(12),0)
        footer.put(b.sheetStatusText,0, -2,1f)
        footer.put(b.selectAllButton,-2,dp(44))
        footer.put(b.removeSelectedButton,dp(44),dp(44))
        b.trackPage.put(footer, match, dp(48))
        b.trackList.setPadding(dp(10), 0, dp(10), 0)
        b.trackList.dividerHeight = 0
        b.sheet.removeView(b.trackHeader)
        b.sheet.addView(b.trackHeader, 1)
    }

    /**
     * 同步唱片上方所属列表和播放序号。
     * @param name 列表名
     * @param index 曲目序号，从一开始
     * @param size 队列长度
     * @return Unit，无异常。
     */
    fun update(name: String, index: Int, size: Int) {
        album.text = "$name   ·   $index / $size"
    }
}
