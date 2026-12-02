# duocut/probe-m0 — M0 设备探针

给"双屏掌机能不能跑剪辑软件"这个问题做体检的一次性工程。**不用 Gradle、不用 AGP、不引 androidx**：只要一套 Android SDK 的命令行工具（aapt2 / d8 / zipalign / apksigner）加一个 JDK，就能打出一个可安装的 APK。

验什么、预期值是多少、怎么勾，全在 [docs/duocut/M0-实机验收清单.md](../../docs/duocut/M0-实机验收清单.md)。这里只说工程本身。

## 打

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File duocut/probe-m0/build.ps1
# 顺手装上
powershell -NoProfile -ExecutionPolicy Bypass -File duocut/probe-m0/build.ps1 -Install
```

产物 `build/duocut-probe-m0.apk`。缺 SDK 用 `-SdkRoot`，缺 JDK 用 `JAVA_HOME`，`-SkipAsset` 跳过样片生成。

## 目录

```
AndroidManifest.xml          单 Activity，configChanges 吃掉旋转/密度变化
build.ps1                    aapt2 → javac → d8 → 塞 dex → zipalign → apksigner
assets/sample-1080p30.mp4     build.ps1 用 ffmpeg 现生成的 1080p30 样片（不进仓库）
src/com/xishensoft/duocut/probe/
  FrameProbe.java            一个 Choreographer，记两窗各自的绘制，统计帧时间与同帧比例
  ProbePresentation.java     副屏窗口：网格底图 + 触摸记录 + 一个输入框（试 IME 落点）
  Soak.java                  30 分钟压测：每 10 秒一行 CSV，含堆与温度
  MainActivity.java          主屏窗口 + 按钮条 + 七节报告 + 导出
```

## 设计上的两个取舍

1. **一个 `Choreographer` 驱动两个窗口**，而不是两个各刷各的。第 3 项探针要回答的正是"两窗能不能同一个 vsync 提交"，所以主屏覆盖层与副屏网格都在 `onFrame()` 里 `invalidate()`，再由 `markMainDraw()` / `markSecondaryDraw()` 记录这一帧到底谁真的画了。
2. **全代码搭 UI，没有 res/ 与 R.java**。这样 aapt2 只处理 manifest，d8 也只需处理四个类，打包链路里没有第二条隐藏依赖。

## 已知限制

- 只验"上屏一路 1080p 播放 + 下屏轻量绘制"，**不验两路硬解并发**。
- 副屏用 `Presentation`（`TYPE_PRESENTATION` 对话框）而不是第二个 Activity；第二条路是本项目里"尚未验证"的备选。
- 报告里的"预期值"来自调研笔记，不是本工程能自证的东西。

## 这个工程之后

M0 全绿就进 M1（单轨闭环）。工程本身是一次性的，别在它上面长产品代码——产品骨架在 `duocut/` 下的其它目录里长，见票 #57。
