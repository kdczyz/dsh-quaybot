import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.20"
}

// 版本号单一来源：改这里即可，defaultConfig 与 dist 产物命名同时生效
// 1.1.8 为正式发行版；versionCode 保持递增以便覆盖安装。
val appVersionName = "1.1.8"

// 统一 release 签名：优先读项目根目录 keystore.properties（不入库），
// 其次读环境变量（ANDROID_KEYSTORE_PATH / ANDROID_KEYSTORE_PASSWORD / ANDROID_KEY_ALIAS / ANDROID_KEY_PASSWORD），
// 缺失时回退 debug 签名。
// keystore.properties 示例：
//   storeFile=/absolute/path/release.jks
//   storePassword=...
//   keyAlias=...
//   keyPassword=...
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
val releaseStoreFilePath = keystoreProps.getProperty("storeFile")?.takeIf { it.isNotBlank() }
    ?: System.getenv("ANDROID_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val releaseStorePassword = keystoreProps.getProperty("storePassword")?.takeIf { it.isNotBlank() }
    ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val releaseKeyAlias = keystoreProps.getProperty("keyAlias")?.takeIf { it.isNotBlank() }
    ?: System.getenv("ANDROID_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val releaseKeyPassword = keystoreProps.getProperty("keyPassword")?.takeIf { it.isNotBlank() }
    ?: System.getenv("ANDROID_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val releaseStoreFile = releaseStoreFilePath?.let { file(it) }
val hasReleaseKeystore = releaseStoreFile != null &&
    releaseStoreFile.exists() &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

android {
    namespace = "com.dsh.remote"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dsh.remote"
        minSdk = 26
        targetSdk = 34
        versionCode = 138
        versionName = appVersionName
        // 日志采集版才把它置 true（见 devlog 构建类型），正式/测试包恒为 false。
        buildConfigField("boolean", "DEV_LOG", "false")
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        // 统一发行版：关闭 R8 混淆与资源压缩，直接产出完整稳定的单一发行包 QuayBot-<version>.apk
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        // 「日志采集版」：debug 能力 + 自动把 logcat 回传宿主（DEV_LOG=true）。
        // 只用于现场排障，绝不用于分发。
        create("devlog") {
            initWith(getByName("debug"))
            // 不换 applicationId：采集版要覆盖安装到同一个包上，直接沿用已配置的主机与会话，
            // 否则现场还得重新添加主机，反而增加变量。
            versionNameSuffix = "-devlog"
            buildConfigField("boolean", "DEV_LOG", "true")
            matchingFallbacks += listOf("debug")
        }
        // 「完整包」：release 配置但不做 R8 混淆/资源压缩，单包全量功能，便于排查与直装
        create("full") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    packaging {
        jniLibs {
            // 强制将 jniLibs/*.so（含 libproot.so / libproot-loader.so）解压到 nativeLibraryDir，
            // 满足 Android 10+ W^X 安全策略下直接 execve 运行 PRoot 引擎的要求。
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/DEPENDENCIES"
        }
    }
}

// ── 统一打包产物目录 ───────────────────────────────────────────────
// 发行版 release 统一输出干净命名 QuayBot-<versionName>.apk（不附加杂乱分类后缀），
// 其余本地调试变体保留后缀以防覆盖发行包。
val distDir = rootProject.layout.projectDirectory.dir("dist")

listOf("debug", "full", "release", "devlog").forEach { buildType ->
    val cap = buildType.replaceFirstChar { it.uppercaseChar() }
    val collectTaskName = "collect${cap}Apk"
    val outputApkName = if (buildType == "release") {
        "QuayBot-$appVersionName.apk"
    } else {
        "QuayBot-$appVersionName-$buildType.apk"
    }
    tasks.register<Copy>(collectTaskName) {
        from(layout.buildDirectory.dir("outputs/apk/$buildType")) {
            include("*.apk")
            includeEmptyDirs = false
            eachFile {
                relativePath = org.gradle.api.file.RelativePath(true, outputApkName)
            }
        }
        into(distDir)
    }
    tasks.matching { it.name == "assemble$cap" }.configureEach {
        finalizedBy(collectTaskName)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.5")
    implementation("androidx.activity:activity-compose:1.9.2")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")

    // SSH: mindrot JCraft jsch fork maintained for Android
    implementation("com.github.mwiede:jsch:0.2.17")

    // OkHttp for HTTP + WebSocket with cookie jar
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // 渲染 assets/model_icons 下的官方品牌 SVG（模型选择列表图标）
    implementation("com.caverock:androidsvg-aar:1.4")

    // WebRTC P2P / TURN DataChannel (cross-NAT direct transport, falls back to 3-lane Relay)
    implementation("io.getstream:stream-webrtc-android:1.3.10")

    // JSON
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.12.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
