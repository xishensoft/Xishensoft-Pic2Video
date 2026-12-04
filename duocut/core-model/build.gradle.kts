import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 纯 Kotlin 的时间线模型：不依赖 Android，能在 JVM 上跑单测。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(libs.junit)
}
