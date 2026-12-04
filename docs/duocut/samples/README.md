# DuoCut 样本目录

这些文件是**测试样本**，不是用户工程。

| 文件 | 谁生成 | 用途 |
|---|---|---|
| `demo-v4.duocut.json` | 手写，用 `validate-project.py` 校验 | v4 全形状正样本；同时是 P2V 降级的拒绝样本（含叠层关键帧） |
| `v3/basic-3clips.p2v` | `duocut/scripts/make-v3-samples.py` 调 P2V 的 `Project().to_doc()` | 视频 + 转场 + 图片 + BGM |
| `v3/overlay-subtitle.p2v` | 同上 | 叠层 + 调色/LUT + 字幕两样式 |
| `v3/music-total.p2v` | 同上 | 固定总长 + BGM 包络 + 旁白 + 叠层 |

- `.p2v` 是 P2V 的工程后缀，内容是 JSON（v3）。**不要手改**：改了会被 `make-v3-samples.py` 重新生成覆盖。
- 个人历史工程不要提交到这里；放 `v3/private/`，只本地用。
- 往返口径见 [往返测试计划](../往返测试计划.md)。
