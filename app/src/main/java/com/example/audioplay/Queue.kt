// Queue.kt v1.0.1 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-14T14:52:46+08:00
// desc: 当前播放队列快照与前后跳转；与 Library 解耦，编辑列表不影响在播快照；统一 AudioPlay 命名。

package com.example.audioplay

/**
 * 播放队列：持有当前列表的曲目快照，负责 index 前进 / 后退。
 *
 * 与 [PlaylistModel] 分开，是为了让「编辑列表」不影响正在播的队列快照：
 * 用户在抽屉里删掉一首歌时，不应让 MediaPlayer 引用的当前项凭空消失。
 */
class Queue(tracks: List<Track>) {

    private val items: List<Track> = tracks.toList()

    var index: Int = 0
        private set

    val size: Int
        get() = items.size

    val isEmpty: Boolean
        get() = items.isEmpty()

    /** 队列为空时返回第一项（越界保护由调用方用 isEmpty 先行判断）。 */
    val current: Track
        get() = items[index.coerceIn(0, (size - 1).coerceAtLeast(0))]

    /** 下一首；[repeat] 为 false 且已到末尾时返回 null（表示不再继续）。 */
    fun next(repeat: Boolean): Track? {
        if (size == 0) return null
        if (index < items.lastIndex) {
            index += 1
        } else if (repeat) {
            index = 0
        } else {
            return null
        }
        return current
    }

    /** 上一首；到头后停在第一首。 */
    fun previous(): Track? {
        if (size == 0) return null
        index = (index - 1).coerceAtLeast(0)
        return current
    }

    /** 跳到指定位置（点击列表播放时用）。越界返回 null。 */
    fun jumpTo(target: Int): Track? {
        if (target < 0 || target >= size) return null
        index = target
        return current
    }

    /** 曲目在队列里的位置；不在队列中返回 -1（列表刚被编辑过时会发生）。 */
    fun indexOf(track: Track): Int = items.indexOfFirst { it.key == track.key }
}
