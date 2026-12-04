package com.xishensoft.duocut.project

/**
 * v4 工程格式的头部契约，与 docs/duocut/project-v4.schema.json 保持一致。
 * 字段级形状由 schema 管，跨字段语义由 duocut/scripts/validate-project.py 的 P1-P12 管；
 * 这里只做「打开文件前必须成立」的三件事：格式名、版本、时间基。
 */
object ProjectFormat {
    const val FORMAT: String = "duocut.project"
    const val VERSION: Int = 4
    const val TIMEBASE: String = "us"

    /** 顶层只允许这些键，多一个就报错（取舍见 #56：未知字段一律拒绝并报出路径）。 */
    val TOP_LEVEL_KEYS: Set<String> = setOf(
        "format", "version", "app", "timebase", "fps", "canvas",
        "media", "tracks", "transitions", "export", "extensions",
    )
}

/** 工程文件读不通时抛这个，message 里带 JSON 路径，直接能定位到字段。 */
class ProjectFormatException(val path: String, detail: String) : Exception("$path: $detail")

/** 列表页需要的摘要，不含完整时间线。 */
data class ProjectSummary(
    val fps: Int,
    val mediaCount: Int,
    val trackCount: Int,
    val clipCount: Int,
    val transitionCount: Int,
    val durationUs: Long,
) {
    val durationText: String
        get() {
            val totalSeconds = durationUs / 1_000_000L
            return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
        }
}
