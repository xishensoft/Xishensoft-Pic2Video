package com.xishensoft.duocut.project

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProjectReaderTest {
    private val root: File = File(System.getProperty("duocut.root") ?: "..")
    private val schemaFile: File = File(root, "docs/duocut/project-v4.schema.json")
    private val demoFile: File = File(root, "docs/duocut/samples/demo-v4.duocut.json")

    private fun minimalDoc(extraTopLevel: String = ""): String = """
        {
          "format": "duocut.project",
          "version": 4,
          "app": { "name": "DuoCut", "version": "0.1.0" },
          "timebase": "us",
          "fps": 30,
          "canvas": { "w": 1920, "h": 1080 },
          "media": [ { "id": "m1", "path": "a.mp4", "kind": "video" } ],
          "tracks": [ { "id": "v1", "type": "video", "clips": [
              { "id": "c1", "media": "m1", "t_in": 0, "t_out": 1500000 }
          ] } ],
          "transitions": [],
          "export": { "preset": "1080p30" }$extraTopLevel
        }
    """.trimIndent()

    @Test
    fun readsTheCheckedInDemoProject() {
        assertTrue("找不到示例工程：$demoFile", demoFile.isFile)
        val summary = ProjectReader.summarize(ProjectReader.parse(demoFile.readText()))
        assertEquals(30, summary.fps)
        assertTrue("示例工程应该有多条轨", summary.trackCount >= 5)
        assertTrue("示例工程应该有片段", summary.clipCount >= 2)
        assertTrue("示例工程时长应该大于 0", summary.durationUs > 0L)
    }

    @Test
    fun schemaAndCodeAgreeOnFormatAndVersion() {
        val schema = JSONObject(schemaFile.readText()).getJSONObject("properties")
        assertEquals(ProjectFormat.FORMAT, schema.getJSONObject("format").getString("const"))
        assertEquals(ProjectFormat.VERSION, schema.getJSONObject("version").getInt("const"))
        assertEquals(ProjectFormat.TIMEBASE, schema.getJSONObject("timebase").getString("const"))
        val allowed = schema.keySet()
        assertEquals(ProjectFormat.TOP_LEVEL_KEYS, allowed)
    }

    @Test
    fun summariesTheMinimalDocument() {
        val summary = ProjectReader.summarize(ProjectReader.parse(minimalDoc()))
        assertEquals(1, summary.mediaCount)
        assertEquals(1, summary.trackCount)
        assertEquals(1, summary.clipCount)
        assertEquals(1_500_000L, summary.durationUs)
        assertEquals("0:01", summary.durationText)
    }

    @Test
    fun rejectsOlderVersionWithPath() {
        val text = minimalDoc().replace("\"version\": 4", "\"version\": 3")
        val error = runCatching { ProjectReader.parse(text) }.exceptionOrNull()
        assertTrue("应当抛 ProjectFormatException，实际是 $error", error is ProjectFormatException)
        assertEquals("$.version", (error as ProjectFormatException).path)
    }

    @Test
    fun rejectsUnknownTopLevelFieldWithPath() {
        val text = minimalDoc(", \"bogus\": 1")
        val error = runCatching { ProjectReader.parse(text) }.exceptionOrNull()
        assertTrue("应当抛 ProjectFormatException，实际是 $error", error is ProjectFormatException)
        assertEquals("$.bogus", (error as ProjectFormatException).path)
        assertTrue(error!!.message!!.contains("未知字段"))
    }

    @Test
    fun rejectsBrokenJson() {
        val error = runCatching { ProjectReader.parse("{ not json }") }.exceptionOrNull()
        assertTrue(error is ProjectFormatException)
        assertEquals("$", (error as ProjectFormatException).path)
    }
}
