# M0 探针实测证据（2026-12-04）

`com.xishensoft.duocut.probe` 0.1.0 在 Retroid Pocket Duo（`sun`，Android 16 / API 36）上跑出来的原始材料。分析写在 [`../M0-实机验收结果.md`](../M0-实机验收结果.md)，预期值与操作步骤在 [`../M0-实机验收清单.md`](../M0-实机验收清单.md)。

| 文件 | 什么场景下导出 | 对应验收项 |
| --- | --- | --- |
| `report-00-static.txt` | 启动后静置 | 1 识别两屏、2 副屏窗口、3 同 vsync、4 触摸设备枚举 |
| `report-01-playback.txt` | 播放 1080p30 + 副屏注入触摸 | 5 上屏播放与下屏操作 |
| `report-02-ime.txt` | 请求副屏键盘后 | 6 副屏 IME |
| `report-03-secondary-closed.txt` | 关掉副屏 | 2 的关/开生命周期 |
| `report-04-secondary-reopened.txt` | 重开副屏 | 2 的关/开生命周期 |
| `soak-30min.csv` | 30 分钟压测，每 10 秒一行 | 7 压测 |
| `screenshot-playback.png` | 播放中主屏截图 | 5 的画面证据 |

报告由探针写在 `getExternalFilesDir(null)/m0-report-<时间>.txt`，CSV 文件名 `m0-soak-<时间>.csv`；导出后立刻 `adb pull` 到本目录，设备上的副本随后删除，APK 也已卸载。

这些是设备快照，不要手改；要重跑就再装一次探针（装之前先问）。