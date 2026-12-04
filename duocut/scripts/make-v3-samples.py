# -*- coding: utf-8 -*-
"""用 P2V 自己的序列化器生成往返样本（v3），并做一次「读入再写出」恒等检查。

样本不是手写 JSON：每个都由 pic2video.Project().to_doc() 产出，写完再用
Project.from_doc() 读回来、再 to_doc()，两次结果必须逐字段相同。
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

import pic2video as p2v          # noqa: E402
import subtitle_style as ss      # noqa: E402

OUT = ROOT / "docs" / "duocut" / "samples" / "v3"


def style(**over):
    table = dict(ss.DEFAULT_SUBTITLE_STYLE)
    table.update(over)
    return table


def build_basic():
    project = p2v.Project(fps=30)
    project.mode = "free"
    project.export_preset = "bilibili"
    project.clips = [
        p2v.Clip("media/a-1080p.mp4", 8.0, kind="video", src_in=1.0, src_out=4.5),
        p2v.Clip("media/b-1080p.mp4", 10.0, kind="video", fade=True,
                 xfade=True, xfade_name="fade", xfade_dur=0.5,
                 src_in=0.0, src_out=2.5),
        p2v.Clip("media/c-cover.png", 3.0, kind="image"),
    ]
    project.audios = [p2v.AudioClip("media/bgm.mp3", 20.0, start=0.0,
                                    volume=0.8, gap=True)]
    return project


def build_overlay():
    project = p2v.Project(fps=30)
    project.mode = "free"
    project.export_preset = "douyin"
    project.clips = [
        p2v.Clip("media/a-1080p.mp4", 6.0, kind="video", src_in=0.5, src_out=4.5,
                 brightness=0.2, contrast=1.1, saturation=1.2,
                 lut="luts/warm.cube"),
        p2v.Clip("media/c-cover.png", 2.5, kind="image"),
    ]
    project.overlays = [p2v.Overlay("media/logo.png", start=1.0, end=4.0,
                                    scale=40, anchor="br", dx=-6, dy=-4,
                                    opacity=80)]
    project.subtitles_path = "subtitles/demo.srt"
    project.cues = [
        {"start": 0.5, "end": 2.5, "text": "这是第一句字幕", "style": "Default",
         "overrides": {}},
        {"start": 3.0, "end": 5.0, "text": "重点句", "style": "Emphasis",
         "overrides": {"size": 56}},
    ]
    project.styles = {
        "Default": style(),
        "Emphasis": style(size=56, primary="#FFD24A", outline=4.0),
    }
    project.default_style = "Default"
    return project


def build_music_total():
    project = p2v.Project(fps=30)
    project.mode = "total"
    project.total_setting = 12.0
    project.audio_start = 2.0
    project.audio_len = 10.0
    project.export_preset = "youtube"
    project.clips = [p2v.Clip("media/c-cover.png", 12.0, kind="image",
                              fade=True)]
    project.audios = [
        p2v.AudioClip("media/bgm.mp3", 30.0, start=0.0, volume=0.9, gap=True,
                      gain_db=-3.0, src_in=2.0,
                      points=[(0.0, 0.0), (6.0, 1.0), (12.0, 0.4)]),
        p2v.AudioClip("media/voice.wav", 5.0, start=1.0, volume=1.2,
                      gain_db=2.0, src_in=0.0),
    ]
    project.overlays = [p2v.Overlay("media/author.mp4", start=0.0, end=5.0,
                                    scale=60, anchor="tl", dx=5, dy=-8,
                                    opacity=100)]
    project.narration_path = "audio/narration.wav"
    project.narration_dur = 6.5
    return project


def normalise(doc):
    return json.loads(json.dumps(doc, ensure_ascii=False))


def diff(a, b, path="$"):
    if type(a) is not type(b):
        return "%s：类型 %s -> %s" % (path, type(a).__name__, type(b).__name__)
    if isinstance(a, dict):
        for key in sorted(set(a) | set(b)):
            if key not in a:
                return "%s.%s：新增 %r" % (path, key, b[key])
            if key not in b:
                return "%s.%s：丢失 %r" % (path, key, a[key])
            found = diff(a[key], b[key], "%s.%s" % (path, key))
            if found:
                return found
        return None
    if isinstance(a, list):
        if len(a) != len(b):
            return "%s：长度 %d -> %d" % (path, len(a), len(b))
        for i, (x, y) in enumerate(zip(a, b)):
            found = diff(x, y, "%s[%d]" % (path, i))
            if found:
                return found
        return None
    if a != b:
        return "%s：%r -> %r" % (path, a, b)
    return None


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    samples = [("basic-3clips", build_basic()),
               ("overlay-subtitle", build_overlay()),
               ("music-total", build_music_total())]
    failed = 0
    for name, project in samples:
        doc = normalise(project.to_doc())
        path = OUT / (name + ".p2v")
        path.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n",
                        encoding="utf-8")
        again = p2v.Project.from_doc(json.loads(path.read_text(encoding="utf-8")))
        problem = diff(doc, normalise(again.to_doc()))
        size = path.stat().st_size
        if problem:
            failed += 1
            print("  FAIL %-18s %6d B  %s" % (name, size, problem))
        else:
            print("  ok   %-18s %6d B  v3 读入再写出逐字段相同" % (name, size))
    print("MAKE-V3-SAMPLES %s" % ("PASS" if failed == 0 else "FAIL"))
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
