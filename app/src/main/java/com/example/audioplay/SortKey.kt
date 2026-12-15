// SortKey.kt v1.0.1 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-14T14:52:46+08:00
// desc: 列表排序键枚举（名称/日期/自定义）；统一 AudioPlay 命名。

package com.example.audioplay

/** 播放列表的排序维度。默认 [NAME]，配合升序即为「名称正序」。 */
enum class SortKey {
    NAME,
    DATE,
}
