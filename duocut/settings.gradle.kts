// DuoCut 的 Gradle 根。与仓库根目录的 P2V（Python）构建完全分开：
// 这份构建不进 P2V 的 CI，P2V 的 Python 测试也不会触发它。
//
// 模块结构与 docs/duocut/立项与可行性方案.md §8 对齐；还没有代码的模块先不进构建设置，
// 免得每次构建都为空的模块付配置代价（见 docs/duocut/工程骨架.md）。
//
// 本地没有直连 Google Maven / Maven Central 时，先设环境变量 DUOCUT_MAVEN_MIRROR=1，
// 构建会改用 maven.aliyun.com 的 google 与 central 镜像。CI 不设这个变量，走官方仓库。

pluginManagement {
    val useMirror = System.getenv("DUOCUT_MAVEN_MIRROR") == "1"
    repositories {
        if (useMirror) {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/central")
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    val useMirror = System.getenv("DUOCUT_MAVEN_MIRROR") == "1"
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (useMirror) {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/central")
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "duocut"

include(":app")
include(":core-model")
include(":core-project")
