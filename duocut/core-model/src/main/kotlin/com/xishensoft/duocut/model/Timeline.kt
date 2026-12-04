package com.xishensoft.duocut.model

/** 轨道类型，与 docs/duocut/工程格式v4.md §4 的 track.type 一一对应。 */
enum class TrackType { VIDEO, OVERLAY, AUDIO, SUBTITLE }

/** 时间线上的一段素材。tIn/tOut 是时间线时间，不是素材内部时间。 */
data class Clip(
    val id: String,
    val mediaId: String,
    val tIn: Us,
    val tOut: Us,
) {
    init {
        require(id.isNotBlank()) { "片段 id 不能为空" }
        require(mediaId.isNotBlank()) { "片段 $id 没有素材" }
        require(tOut > tIn) { "片段 $id 的出点必须晚于入点（${tIn.value} -> ${tOut.value}）" }
    }

    val duration: Us get() = Us(tOut.value - tIn.value)
}

/** 一条轨。首版 M1 只有一条视频轨 + 字幕轨 + 音频轨，多轨是 M2。 */
data class Track(
    val id: String,
    val type: TrackType,
    val clips: List<Clip> = emptyList(),
) {
    init {
        require(id.isNotBlank()) { "轨 id 不能为空" }
        val ids = clips.map { it.id }
        require(ids.size == ids.toSet().size) { "轨 $id 里有重复的片段 id" }
    }

    val duration: Us get() = clips.maxOfOrNull { it.tOut.value }?.let(::Us) ?: Us.ZERO

    /** 同一轨上重叠的相邻片段。P3 不变量要求这里为空。 */
    fun overlaps(): List<Pair<Clip, Clip>> {
        val sorted = clips.sortedBy { it.tIn.value }
        return sorted.zipWithNext().filter { (left, right) -> right.tIn.value < left.tOut.value }
    }
}

/** 一条时间线：帧率 + 若干轨。长度取最长轨。 */
data class Timeline(val fps: Int, val tracks: List<Track>) {
    init {
        require(fps in 24..120) { "帧率必须在 24..120，现在是 $fps" }
    }

    val duration: Us get() = tracks.maxOfOrNull { it.duration.value }?.let(::Us) ?: Us.ZERO

    fun tracksOf(type: TrackType): List<Track> = tracks.filter { it.type == type }

    fun allClips(): List<Clip> = tracks.flatMap { it.clips }
}
