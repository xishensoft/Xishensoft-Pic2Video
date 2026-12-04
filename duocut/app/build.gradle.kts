import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// DuoCut 应用模块：双屏容器与 Compose 界面都还没写，这里先保证「能装、能开、能读内置设备档案」。
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// 发布签名：只有同时给了 keystore 文件与密码才启用 release 签名，否则 release 构建不签名。
// CI 里用 DUOCUT_KEYSTORE_FILE / DUOCUT_KEYSTORE_PASSWORD / DUOCUT_KEY_ALIAS / DUOCUT_KEY_PASSWORD 四个环境变量。
val releaseKeystore: String? = providers.gradleProperty("duocutKeystoreFile").orNull
    ?: System.getenv("DUOCUT_KEYSTORE_FILE")

android {
    namespace = "com.xishensoft.duocut"
    compileSdk = 36
    // 本机与 CI 都只装 build-tools 36.0.0；写死可以避免 AGP 按默认 35.0.0 去 dl.google.com 拉清单。
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.xishensoft.duocut"
        minSdk = 30
        targetSdk = 36
        // 版本号与 tag 规则见 docs/duocut/工程骨架.md §4：versionCode 单调递增，versionName 走 0.x.y。
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("DUOCUT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("DUOCUT_KEY_ALIAS")
                keyPassword = System.getenv("DUOCUT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)

    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
}
