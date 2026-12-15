// settings.gradle.kts v1.7.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T14:30+08:00
// updated: 2026-12-15T15:02:21+08:00
// desc: Gradle 工程名称跟随版本元数据中的品牌名。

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

rootProject.name = java.util.Properties().apply {
    file("version.properties").reader(Charsets.UTF_8).use { load(it) }
}.getProperty("app.name")
include(":app")
