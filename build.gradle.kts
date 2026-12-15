// build.gradle.kts v1.0.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T14:30+08:00
// updated: 2026-12-14T13:30+08:00
// desc: 根构建脚本（仅声明插件）；本轮补文件头，未改内容。

// 根构建脚本：仅声明插件，不在此处解析依赖
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
}
