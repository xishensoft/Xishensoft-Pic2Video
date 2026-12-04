package com.xishensoft.duocut.project

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 把 v4 工程 JSON 读成 JSONObject，并在入口处卡住不兼容的文件。 */
object ProjectReader {

    fun parse(text: String): JSONObject {
        val doc = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw ProjectFormatException("$", "不是合法 JSON：${e.message}")
        }

        val format = doc.optString("format")
        if (format != ProjectFormat.FORMAT) {
            throw ProjectFormatException("$.format", "期望 \"${ProjectFormat.FORMAT}\"，实际是 \"$format\"")
        }

        if (!doc.has("version")) {
            throw ProjectFormatException("$.version", "缺字段")
        }
        val version = doc.optInt("version", -1)
        if (version != ProjectFormat.VERSION) {
            throw ProjectFormatException("$.version", "期望 ${ProjectFormat.VERSION}，实际是 $version")
        }

        val timebase = doc.optString("timebase")
        if (timebase != ProjectFormat.TIMEBASE) {
            throw ProjectFormatException("$.timebase", "期望 \"${ProjectFormat.TIMEBASE}\"，实际是 \"$timebase\"")
        }

        val unknown = doc.keys().asSequence()
            .filterNot { it in ProjectFormat.TOP_LEVEL_KEYS }
            .toList()
        if (unknown.isNotEmpty()) {
            throw ProjectFormatException("$.${unknown.first()}", "未知字段")
        }

        return doc
    }

    fun summarize(doc: JSONObject): ProjectSummary {
        val media = doc.optJSONArray("media")?.length() ?: 0
        val tracks: JSONArray = doc.optJSONArray("tracks") ?: JSONArray()
        var clipCount = 0
        var durationUs = 0L

        for (index in 0 until tracks.length()) {
            val track = tracks.optJSONObject(index) ?: continue
            val clips = track.optJSONArray("clips") ?: continue
            clipCount += clips.length()
            for (clipIndex in 0 until clips.length()) {
                val clip = clips.optJSONObject(clipIndex) ?: continue
                val tOut = clip.optLong("t_out", 0L)
                if (tOut > durationUs) durationUs = tOut
            }
        }

        return ProjectSummary(
            fps = doc.optInt("fps", 0),
            mediaCount = media,
            trackCount = tracks.length(),
            clipCount = clipCount,
            transitionCount = doc.optJSONArray("transitions")?.length() ?: 0,
            durationUs = durationUs,
        )
    }
}
