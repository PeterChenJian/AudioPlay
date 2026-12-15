// settings.gradle.kts v1.0.1 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T14:30+08:00
// updated: 2026-12-14T14:52:46+08:00
// desc: 仓库与插件仓库声明；统一 AudioPlay 命名。

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AudioPlay"
include(":app")
