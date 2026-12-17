// app/build.gradle.kts v1.9.10 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T14:30+08:00
// updated: 2026-12-17T09:29:57+08:00
// desc: Gradle 构建与离线构建共用同一作品编号和源码指纹算法。

import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val appMeta = Properties().apply {
    rootProject.file("version.properties").reader(Charsets.UTF_8).use { load(it) }
}

/**
 * 读取必填的构建元数据。
 * @param key version.properties 中的属性名
 * @return 对应的属性值
 * @throws IllegalStateException 属性缺失时
 */
fun meta(key: String): String = appMeta.getProperty(key) ?: error("Missing version property: $key")

val sourceDigest = providers.exec {
    workingDir(rootProject.projectDir)
    commandLine("mise", "exec", "--", "node", "tools/fingerprint.mjs", "--digest")
}.standardOutput.asText.get().trim()
require(sourceDigest.matches(Regex("[a-f0-9]{64}")))

android {
    namespace = meta("app.applicationId")
    compileSdk = 34

    defaultConfig {
        applicationId = meta("app.applicationId")
        minSdk = 21
        targetSdk = 34
        versionCode = meta("app.versionCode").toInt()
        versionName = meta("app.version")
        buildConfigField("String", "WORK_ID", "\"${meta("app.workId")}\"")
        buildConfigField("String", "SOURCE_SHA256", "\"$sourceDigest\"")
        buildConfigField("String", "APP_AUTHOR", "\"${meta("app.author")}\"")
        buildConfigField("String", "APP_COPYRIGHT", "\"${meta("app.copyright")}\"")
        buildConfigField("String", "APP_DESCRIPTION", "\"${meta("app.description")}\"")
        buildConfigField("String", "APP_UPDATED", "\"${meta("app.updated")}\"")
    }

    signingConfigs {
        // 生产签名：keystore 与口令都不入库，全部走 ANDROID_KEYSTORE_* 环境变量。
        create("release") {
            val ks = System.getenv("ANDROID_KEYSTORE_PATH")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEYSTORE_ALIAS") ?: "pplayer"
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    flavorDimensions += "ui"

    productFlavors {
        create("framework") {
            dimension = "ui"
            // 零 AndroidX：可用 scripts/build-manual.sh 离线出包
        }
        create("material") {
            dimension = "ui"
            // Material3 观感，依赖见文件末尾的 materialImplementation
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

// 只有 material 风味引 AndroidX/Material：
// framework 风味必须保持零依赖，否则 scripts/build-manual.sh（无 AGP、build-tools 34 的 R8
// 在 dex appcompat 1.7.0 时会抛 NPE）无法出包。
dependencies {
    "materialImplementation"(libs.androidx.core.ktx)
    "materialImplementation"(libs.androidx.appcompat)
    "materialImplementation"(libs.material)
}
