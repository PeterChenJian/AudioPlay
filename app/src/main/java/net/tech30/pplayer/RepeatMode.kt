// RepeatMode.kt v1.9.4 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-15T22:14:37+08:00
// desc: 为每个列表独立保存的循环模式增加随机选曲。

package net.tech30.pplayer

/** 循环模式：关 -> 列表循环 -> 单曲循环 -> 随机。 */
enum class RepeatMode {
    OFF,
    ALL,
    ONE,
    SHUFFLE,
}
