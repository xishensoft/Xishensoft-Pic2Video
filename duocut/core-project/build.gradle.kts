import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File

// v4 工程文件的读写与校验。JSON 用 org.json（Android 自带同名 API，两边形状一致）。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.org.json)
    testImplementation(libs.junit)
}

// Gradle 根是 duocut/，契约文件在仓库根的 docs/duocut/：往上找到含这份 schema 的那层。
val repoRoot: File = generateSequence(rootProject.projectDir) { it.parentFile }
    .firstOrNull { File(it, "docs/duocut/project-v4.schema.json").isFile }
    ?: rootProject.projectDir

tasks.test {
    // 测试要读仓库里的 docs/duocut/samples 与 schema，路径从根项目传进去。
    systemProperty("duocut.root", repoRoot.absolutePath)
}
