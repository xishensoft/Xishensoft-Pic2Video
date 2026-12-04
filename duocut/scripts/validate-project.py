# -*- coding: utf-8 -*-
"""校验 DuoCut 工程 v4：JSON Schema 管形状，这里管跨字段语义（P1-P12）与 P2V 子集判定。

用法：
  python duocut/scripts/validate-project.py docs/duocut/samples/demo-v4.duocut.json
  python duocut/scripts/validate-project.py --samples
  python duocut/scripts/validate-project.py --p2v-check <file>
  python duocut/scripts/validate-project.py --self-test

退出码 0 = 全部通过（RESULT PASS），1 = 有问题。
"""
import argparse
import copy
import json
import sys
from pathlib import Path

import jsonschema

ROOT = Path(__file__).resolve().parents[2]
SCHEMA_PATH = ROOT / "docs" / "duocut" / "project-v4.schema.json"
SAMPLES_DIR = ROOT / "docs" / "duocut" / "samples"

XFADE_NAMES = ("fade", "fadeblack", "wipeleft", "wiperight", "wipeup",
               "wipedown", "slideleft", "slideright", "circleopen",
               "circleclose", "radial", "pixelize")
KEYFRAME_RANGES = {"dx": (-100, 100), "dy": (-100, 100), "scale": (5, 100),
                   "rot": (-180, 180), "opacity": (0, 100)}
MIN_DUR_US = 200000          # P2V 的 MIN_DUR = 0.2 s
MAX_P2V_FPS = (30, 60)


def load(path):
    with open(path, "r", encoding="utf-8-sig") as fh:
        return json.load(fh)


class Report:
    def __init__(self):
        self.errors = []

    def add(self, code, where, message):
        self.errors.append("%s %s：%s" % (code, where, message))

    def ok(self):
        return not self.errors


def schema_errors(doc):
    with open(SCHEMA_PATH, "r", encoding="utf-8") as fh:
        schema = json.load(fh)
    validator = jsonschema.Draft202012Validator(schema)
    out = []
    for err in sorted(validator.iter_errors(doc), key=lambda e: list(e.path)):
        where = "/".join(str(p) for p in err.path) or "<顶层>"
        out.append("S %s：%s" % (where, err.message))
    return out


def tracks_of(doc, *types):
    return [t for t in doc.get("tracks", []) if t.get("type") in types]


def clip_tracks(doc):
    return [t for t in doc.get("tracks", []) if t.get("type") in ("video", "overlay", "audio")]


def all_clips(doc):
    for track in clip_tracks(doc):
        for clip in track.get("clips") or []:
            yield track, clip


def index_media(doc, rep):
    seen = {}
    out = {}
    for i, media in enumerate(doc.get("media") or []):
        mid = media.get("id")
        if mid in seen:
            rep.add("P2", "media[%d].id" % i, "素材 id 重复（%s）" % mid)
        seen[mid] = i
        out[mid] = media
    return out


def check_semantics(doc):
    rep = Report()
    media_by_id = index_media(doc, rep)

    counts = {"video": 0, "overlay": 0, "audio": 0, "subtitle": 0}
    track_ids = set()
    for i, track in enumerate(doc.get("tracks") or []):
        tid = track.get("id")
        if tid in track_ids:
            rep.add("P3", "tracks[%d].id" % i, "轨道 id 重复（%s）" % tid)
        track_ids.add(tid)
        counts[track.get("type")] = counts.get(track.get("type"), 0) + 1
    if not (1 <= counts["video"] <= 3):
        rep.add("P3", "tracks", "video 轨必须 1-3 条，现在 %d 条" % counts["video"])
    if counts["overlay"] > 2:
        rep.add("P3", "tracks", "overlay 轨至多 2 条，现在 %d 条" % counts["overlay"])
    if counts["audio"] > 8:
        rep.add("P3", "tracks", "audio 轨至多 8 条，现在 %d 条" % counts["audio"])
    if counts["subtitle"] > 1:
        rep.add("P3", "tracks", "subtitle 轨至多 1 条，现在 %d 条" % counts["subtitle"])

    clip_ids = {}
    seen_ids = set()
    for track, clip in all_clips(doc):
        cid = clip.get("id")
        where = "%s/%s" % (track.get("id"), cid)
        if cid in seen_ids:
            rep.add("P4", where, "片段 id 跨轨重复")
        seen_ids.add(cid)
        clip_ids[(track.get("id"), cid)] = clip
        media = media_by_id.get(clip.get("media"))
        if media is None:
            rep.add("P5", where, "引用了不存在的素材（%s）" % clip.get("media"))
            continue
        kind = media.get("kind")
        ttype = track.get("type")
        if ttype in ("video", "overlay") and kind not in ("video", "image"):
            rep.add("P5", where, "视频/叠层轨引用了 %s 素材" % kind)
        if ttype == "audio" and kind != "audio":
            rep.add("P5", where, "音频轨引用了 %s 素材" % kind)
        check_clip_time(rep, where, clip, media)

    by_track = {}
    for track, clip in all_clips(doc):
        by_track.setdefault(track.get("id"), []).append(clip)
    for tid, clips in by_track.items():
        prev = None
        for clip in sorted(clips, key=lambda c: c.get("t_in", 0)):
            if prev is not None and clip.get("t_in", 0) < prev.get("t_out", 0):
                rep.add("P7", "%s/%s" % (tid, clip.get("id")),
                        "与 %s 重叠" % prev.get("id"))
            prev = clip

    check_transitions(doc, rep, clip_ids)
    check_keyframes(doc, rep)
    check_effects(doc, rep)
    check_subtitles(doc, rep)
    return rep


def check_clip_time(rep, where, clip, media):
    t_in = clip.get("t_in")
    t_out = clip.get("t_out")
    if not isinstance(t_in, int) or not isinstance(t_out, int):
        return
    if t_out <= t_in:
        rep.add("P6", where, "t_out 必须大于 t_in")
    if t_in < 0:
        rep.add("P6", where, "t_in 不能为负")
    src_in = clip.get("src_in", 0)
    src_out = clip.get("src_out")
    if clip.get("role") is not None:
        return
    kind = media.get("kind")
    if kind == "image":
        if src_in != 0 or src_out is not None:
            rep.add("P6", where, "图片的 src_in 必须 0、src_out 必须 null")
        return
    if kind == "video":
        dur = media.get("dur_us")
        if src_out is not None:
            if dur is None:
                rep.add("P6", where, "素材缺 dur_us，无法校验 src_out")
            elif not (src_in < src_out <= dur):
                rep.add("P6", where, "src_out 必须大于 src_in 且不超过素材时长")
        elif dur is None:
            rep.add("P6", where, "视频素材缺 dur_us，src_out=null 时无法确定用到底")


def check_transitions(doc, rep, clip_ids):
    seen_ids = set()
    seen_edges = set()
    for i, tr in enumerate(doc.get("transitions") or []):
        where = "transitions[%d]" % i
        trid = tr.get("id")
        if trid in seen_ids:
            rep.add("P4", where + ".id", "转场 id 重复（%s）" % trid)
        seen_ids.add(trid)
        if tr.get("type") not in XFADE_NAMES:
            rep.add("P8", where + ".type", "未知转场类型（%s）" % tr.get("type"))
        src = (tr.get("from") or {})
        dst = (tr.get("to") or {})
        if src.get("track") != dst.get("track"):
            rep.add("P8", where, "转场两端必须在同一条轨上")
            continue
        from_pair = (src.get("track"), src.get("clip"))
        to_pair = (dst.get("track"), dst.get("clip"))
        if from_pair not in clip_ids:
            rep.add("P4", where + ".from", "引用了不存在的片段")
            continue
        if to_pair not in clip_ids:
            rep.add("P4", where + ".to", "引用了不存在的片段")
            continue
        if (from_pair, to_pair) in seen_edges:
            rep.add("P8", where, "同一条边界上有两个转场")
        seen_edges.add((from_pair, to_pair))
        a = clip_ids[from_pair]
        b = clip_ids[to_pair]
        if a.get("t_out") != b.get("t_in"):
            rep.add("P8", where, "两个片段不相邻（%s 到 %s）"
                    % (a.get("id"), b.get("id")))
        dur = tr.get("dur_us", 0)
        span_a = a.get("t_out", 0) - a.get("t_in", 0)
        span_b = b.get("t_out", 0) - b.get("t_in", 0)
        if dur > min(span_a, span_b):
            rep.add("P8", where, "转场时长超过片段时长")
        if not (100000 <= dur <= 3000000):
            rep.add("P8", where + ".dur_us", "转场时长必须在 0.1-3 秒")


def check_keyframes(doc, rep):
    for track, clip in all_clips(doc):
        frames = clip.get("keyframes") or {}
        span = clip.get("t_out", 0) - clip.get("t_in", 0)
        for prop, items in frames.items():
            where = "%s/%s.keyframes.%s" % (track.get("id"), clip.get("id"), prop)
            lo, hi = KEYFRAME_RANGES.get(prop, (None, None))
            prev = -1
            for i, frame in enumerate(items):
                t = frame.get("t_us")
                v = frame.get("v")
                if t is None or v is None:
                    continue
                if t <= prev:
                    rep.add("P9", where, "第 %d 帧的时间没有严格递增" % (i + 1))
                prev = t
                if not (0 <= t < span):
                    rep.add("P9", where, "第 %d 帧落在片段时长之外" % (i + 1))
                if lo is not None and not (lo <= v <= hi):
                    rep.add("P9", where, "第 %d 帧的取值 %s 超出 %s-%s"
                            % (i + 1, v, lo, hi))


def check_effects(doc, rep):
    for track, clip in all_clips(doc):
        where = "%s/%s" % (track.get("id"), clip.get("id"))
        kinds = {}
        for eff in clip.get("effects") or []:
            kinds[eff.get("type")] = kinds.get(eff.get("type"), 0) + 1
        for kind, n in kinds.items():
            if n > 1:
                rep.add("P11", where + ".effects", "%s 效果写了 %d 个，至多 1 个"
                        % (kind, n))
        span = clip.get("t_out", 0) - clip.get("t_in", 0)
        for eff in clip.get("effects") or []:
            if eff.get("type") == "fade":
                if eff.get("in_us", 0) + eff.get("out_us", 0) > span:
                    rep.add("P11", where + ".effects", "淡入加淡出超过片段时长")


def check_subtitles(doc, rep):
    for track in tracks_of(doc, "subtitle"):
        styles = track.get("styles") or {}
        default = track.get("default_style")
        if default not in styles:
            rep.add("P10", "%s.default_style" % track.get("id"),
                    "默认样式不在 styles 里（%s）" % default)
        prev = None
        for i, cue in enumerate(track.get("cues") or []):
            where = "%s/cues[%d]" % (track.get("id"), i)
            if cue.get("t_out", 0) <= cue.get("t_in", 0):
                rep.add("P10", where, "t_out 必须大于 t_in")
            if cue.get("t_in", 0) < 0:
                rep.add("P10", where, "t_in 不能为负")
            if prev is not None and cue.get("t_in", 0) < prev.get("t_out", 0):
                rep.add("P10", where, "与上一条字幕重叠")
            prev = cue
            style = cue.get("style")
            if style and style not in styles:
                rep.add("P10", where + ".style", "引用了不存在的样式（%s）" % style)


def p2v_check(doc):
    """P2V 子集判定：返回 (可降, 原因列表)。"""
    reasons = []
    tracks = doc.get("tracks") or []
    video = [t for t in tracks if t.get("type") == "video"]
    overlay = [t for t in tracks if t.get("type") == "overlay"]
    subtitle = [t for t in tracks if t.get("type") == "subtitle"]
    if len(video) != 1:
        reasons.append("多轨视频：video 轨有 %d 条（%s）"
                       % (len(video), "、".join(t.get("id") for t in video)))
    if len(overlay) > 1:
        reasons.append("叠层：overlay 轨有 %d 条，P2V 只认 1 条" % len(overlay))
    if len(subtitle) > 1:
        reasons.append("字幕：subtitle 轨有 %d 条，P2V 只认 1 条" % len(subtitle))
    media_by_id = {m.get("id"): m for m in doc.get("media") or []}
    for track, clip in all_clips(doc):
        where = "%s/%s" % (track.get("id"), clip.get("id"))
        if clip.get("keyframes"):
            props = "、".join(sorted(clip.get("keyframes")))
            reasons.append("关键帧：%s 的 %s 有关键帧" % (where, props))
        transform = clip.get("transform") or {}
        if transform.get("rot"):
            reasons.append("旋转：%s rot=%s°" % (where, transform.get("rot")))
        scale = transform.get("scale", 100)
        if not (5 <= scale <= 100):
            reasons.append("缩放：%s scale=%s（P2V 只到 100）" % (where, scale))
        kinds = {}
        for eff in clip.get("effects") or []:
            kinds[eff.get("type")] = kinds.get(eff.get("type"), 0) + 1
            if eff.get("type") == "lut" and eff.get("strength", 1) != 1:
                reasons.append("LUT 强度：%s 的 strength=%s，v3 没有这个字段"
                               % (where, eff.get("strength")))
        for kind, n in kinds.items():
            if kind not in ("eq", "lut", "fade"):
                reasons.append("效果：%s 有未知效果 type=%s" % (where, kind))
            elif n > 1:
                reasons.append("效果：%s 有 %d 个 %s" % (where, n, kind))
        span = clip.get("t_out", 0) - clip.get("t_in", 0)
        if 0 < span < MIN_DUR_US:
            reasons.append("时长：%s 只有 %.3f s（P2V 最短 0.2 s）"
                           % (where, span / 1e6))
        if clip.get("role") is not None:
            media = media_by_id.get(clip.get("media")) or {}
            if media.get("kind") != "audio":
                reasons.append("音频：%s 引用的不是音频素材" % where)
    video_clip_ids = {}
    for track in video:
        for clip in track.get("clips") or []:
            video_clip_ids[clip.get("id")] = clip
    ordered = sorted(video_clip_ids.values(), key=lambda c: c.get("t_in", 0))
    if ordered and ordered[0].get("t_in", 0) > 0:
        reasons.append("时间线：首条片段从 %.3f s 开始，P2V 必须从 0 开始"
                       % (ordered[0].get("t_in", 0) / 1e6))
    for i, tr in enumerate(doc.get("transitions") or []):
        src = tr.get("from") or {}
        dst = tr.get("to") or {}
        if src.get("track") != dst.get("track") or src.get("track") not in \
                [t.get("id") for t in video]:
            reasons.append("转场：%s 不在 video 轨上" % tr.get("id"))
            continue
        if src.get("clip") not in video_clip_ids or \
                dst.get("clip") not in video_clip_ids:
            reasons.append("转场：%s 引用的片段不在 video 轨" % tr.get("id"))
    export = doc.get("export") or {}
    if export.get("codec") != "h264":
        reasons.append("编码：%s 不在 P2V 支持内" % export.get("codec"))
    if export.get("fps") not in MAX_P2V_FPS:
        reasons.append("帧率：%s fps，P2V 只出 30 或 60" % export.get("fps"))
    if doc.get("version", 0) > 4:
        reasons.append("版本：工程是 %s 版格式，P2V 只认到 4 版" % doc.get("version"))
    return (not reasons), reasons


def print_report(name, errors, p2v=None):
    print("== %s ==" % name)
    for line in errors:
        print("  " + line)
    if p2v is not None:
        ok, reasons = p2v
        if ok:
            print("  P2V 子集：可降级")
        else:
            print("  P2V 子集：不可降级（%d 处）" % len(reasons))
            for reason in reasons:
                print("    · " + reason)
    if not errors:
        print("  schema 与语义检查通过")


def check_file(path, want_p2v=False):
    try:
        doc = load(path)
    except (OSError, json.JSONDecodeError) as exc:
        return ["S <文件>：读不出来（%s）" % exc], None
    errors = schema_errors(doc)
    if not errors:
        errors = check_semantics(doc).errors
    p2v = p2v_check(doc) if want_p2v and not errors else None
    return errors, p2v


def self_test(sample_path):
    """每条规则至少一个反例；反例必须命中预期的 P 编号。"""
    base = load(sample_path)

    def mut(fn):
        doc = copy.deepcopy(base)
        fn(doc)
        return doc

    def first_video(doc):
        return [t for t in doc["tracks"] if t["type"] == "video"][0]

    cases = [
        ("P2 素材 id 重复", mut(lambda d: d["media"].append(dict(d["media"][0]))), "P2"),
        ("P3 video 轨为零", mut(lambda d: d.__setitem__("tracks", [t for t in d["tracks"] if t["type"] != "video"])), "P3"),
        ("P3 subtitle 轨两条", mut(lambda d: d["tracks"].append(copy.deepcopy([t for t in d["tracks"] if t["type"] == "subtitle"][0]))), "P3"),
        ("P4 片段 id 重复", mut(lambda d: first_video(d)["clips"][1].__setitem__("id", "c1")), "P4"),
        ("P4 转场引用不存在", mut(lambda d: d["transitions"][0]["to"].__setitem__("clip", "nope")), "P4"),
        ("P5 音频轨引视频素材", mut(lambda d: [t for t in d["tracks"] if t["type"] == "audio"][0]["clips"][0].__setitem__("media", "m1")), "P5"),
        ("P6 t_out 不大于 t_in", mut(lambda d: first_video(d)["clips"][0].__setitem__("t_out", 0)), "P6"),
        ("P6 图片带 src_out", mut(lambda d: first_video(d)["clips"][2].__setitem__("src_out", 100000)), "P6"),
        ("P7 同轨重叠", mut(lambda d: first_video(d)["clips"][1].__setitem__("t_in", 2000000)), "P7"),
        ("P8 转场两端不相邻", mut(lambda d: d["transitions"][0]["to"].__setitem__("clip", "c3")), "P8"),
        ("P8 转场时长超过片段", mut(lambda d: (first_video(d)["clips"][0].__setitem__("t_out", 100000),
                                              first_video(d)["clips"][1].__setitem__("t_in", 100000),
                                              d["transitions"][0].__setitem__("dur_us", 200000))), "P8"),
        ("P9 关键帧时间倒序", mut(lambda d: [t for t in d["tracks"] if t["type"] == "overlay"][0]["clips"][0]["keyframes"]["opacity"].reverse()), "P9"),
        ("P9 关键帧超范围", mut(lambda d: [t for t in d["tracks"] if t["type"] == "overlay"][0]["clips"][0]["keyframes"]["opacity"][1].__setitem__("v", 500)), "P9"),
        ("P10 字幕重叠", mut(lambda d: [t for t in d["tracks"] if t["type"] == "subtitle"][0]["cues"][1].__setitem__("t_in", 1000000)), "P10"),
        ("P10 样式不存在", mut(lambda d: [t for t in d["tracks"] if t["type"] == "subtitle"][0]["cues"][0].__setitem__("style", "Nope")), "P10"),
        ("P11 效果重复", mut(lambda d: first_video(d)["clips"][1]["effects"].append({"type": "lut", "file": "/x.cube"})), "P11"),
        ("S 顶层多余键", mut(lambda d: d.__setitem__("whatever", 1)), "S"),
        ("S 未知转场类型", mut(lambda d: d["transitions"][0].__setitem__("type", "whip")), "S"),
        ("S 关键帧未知属性", mut(lambda d: [t for t in d["tracks"] if t["type"] == "overlay"][0]["clips"][0]["keyframes"].__setitem__("x", [{"t_us": 0, "v": 1}])), "S"),
    ]
    failed = 0
    for name, doc, expect in cases:
        errs = schema_errors(doc)
        if not errs:
            errs = check_semantics(doc).errors
        hit = any(e.startswith(expect) for e in errs)
        if not hit:
            failed += 1
            print("  FAIL %s：期望 %s，实际 %s" % (name, expect, errs[:2] or "无错误"))
        else:
            print("  ok   %s → %s" % (name, errs[0].split(" ")[0]))
    deep = copy.deepcopy(base)
    deep["tracks"] = [t for t in deep["tracks"] if t["type"] != "overlay"]
    deep.pop("transitions", None)
    deep["transitions"] = []
    ok, reasons = p2v_check(deep)
    if not ok or reasons:
        failed += 1
        print("  FAIL P2V 干净工程却判不可降：%s" % reasons)
    else:
        print("  ok   P2V 子集判定：干净工程可降级")
    bad = copy.deepcopy(base)
    ok, reasons = p2v_check(bad)
    if ok or not reasons:
        failed += 1
        print("  FAIL P2V 子集判定：带关键帧/叠层却判可降")
    else:
        print("  ok   P2V 子集判定：示例工程报出 %d 条原因" % len(reasons))
    print("SELF-TEST %s（%d 例）" % ("PASS" if failed == 0 else "FAIL", len(cases) + 2))
    return failed == 0


def main(argv=None):
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except (AttributeError, OSError):
        pass
    parser = argparse.ArgumentParser(description="校验 DuoCut 工程 v4")
    parser.add_argument("files", nargs="*")
    parser.add_argument("--samples", action="store_true", help="校验 samples 下全部 .duocut")
    parser.add_argument("--p2v-check", action="store_true", help="附带 P2V 子集判定")
    parser.add_argument("--self-test", action="store_true", help="跑反例自检")
    args = parser.parse_args(argv)

    if args.self_test:
        sample = SAMPLES_DIR / "demo-v4.duocut.json"
        return 0 if self_test(sample) else 1

    files = [Path(p) for p in args.files]
    if args.samples:
        files += sorted(SAMPLES_DIR.glob("*.duocut.json"))
    if not files:
        parser.error("给一个文件、--samples 或 --self-test")
    total = Report()
    for path in files:
        errors, p2v = check_file(path, args.p2v_check)
        print_report(path.name, errors, p2v)
        total.errors.extend("%s: %s" % (path.name, e) for e in errors)
    print("RESULT %s（%d 个文件，%d 处问题）"
          % ("PASS" if total.ok() else "FAIL", len(files), len(total.errors)))
    return 0 if total.ok() else 1


if __name__ == "__main__":
    sys.exit(main())
