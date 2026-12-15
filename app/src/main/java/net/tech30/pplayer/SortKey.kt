// SortKey.kt v1.8.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-15T16:10:04+08:00
// desc: 列表排序键枚举（名称/日期/自定义），迁入 PPlayer 包。

package net.tech30.pplayer

/** 播放列表的排序维度。默认 [NAME]，配合升序即为「名称正序」。 */
enum class SortKey {
    NAME,
    DATE,
}
