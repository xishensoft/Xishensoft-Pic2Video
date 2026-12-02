# Android 多轨剪辑技术栈事实核查（2026-12）

> 研究对象：在 Android（含双屏掌机形态）上做多轨视频剪辑 app 时，2026 年 12 月这个时间点可用的技术栈边界，供 DuoCut 做架构决策。
> 证据截止：**2026-12-02**。链接均当日抓取，优先一手来源（Android Developers / androidx 源码 / FFmpeg 源码 / 厂商官方页）。
> 一句话结论：**多轨导出，Media3 Transformer 现在就能做（多条 sequence 叠加 + 自定义 `VideoCompositor`）；但它明确不支持跨轨转场，官方的多轨预览也还没做完。要自己的预览器，就得自己搭 EGL 合成器。FFmpeg 在 Android 上已经不是「加一行依赖」的事：ffmpeg-kit 于 2026-07-02 归档退役，最后能用的 Maven 包停在 2023-09-15，闭源商用只能走 LGPL 自编译，而 x264/x265 一开就整包变 GPL。**

## 怎么读这份笔记

每条事实后面标了判断等级，别把「推断」当「实测」用：

| 标记 | 含义 |
| --- | --- |
| **[文档原文]** | 官方文档或 reference 页面的原话，链接可直接点开核对 |
| **[源码]** | 从 androidx/media、AOSP 或 FFmpeg 源码里读到的实现细节 |
| **[实测]** | 我自己跑出来、可复现的数字（例如下载 AAR 读 zip 条目） |
| **[推断]** | 由文档/规格推出来、但没有实测支撑 |
| **[未验证]** | 拿不到一手来源，只留线索和后续验证方法 |

---

## 0. 结论速览

| # | 问题 | 结论 | 等级 | 证据 |
| --- | --- | --- | --- | --- |
| 1 | Media3 能多轨导出吗 | 能。多条 `EditedMediaItemSequence` 时间可重叠（画中画/分屏），但输出始终只有 1 条视频轨 + 1 条音频轨 | [文档原文] + [源码] | [composition](https://developer.android.com/media/media3/transformer/composition)、[Transformer.java](https://github.com/androidx/media/blob/release/libraries/transformer/src/main/java/androidx/media3/transformer/Transformer.java) |
| 2 | 能做转场（crossfade）吗 | 不能。官方 limitations 明确列了 Crossfading video or audio tracks；要自己做时间驱动的 alpha/位移 effect | [文档原文] | [composition](https://developer.android.com/media/media3/transformer/composition) |
| 3 | 多轨预览能用 CompositionPlayer 吗 | 还不能全指望。它仍是 `@ExperimentalApi`，「多素材预览」在 in-development 清单里；已支持的是单视频 sequence + 单音频 sequence | [文档原文] | [compositionplayer](https://developer.android.com/media/media3/transformer/compositionplayer) |
| 4 | 叠加层（图片/文字/画布） | 现成：`OverlayEffect` + `BitmapOverlay`/`TextOverlay`/`CanvasOverlay`/`DrawableOverlay`，定位用 `StaticOverlaySettings` | [源码] | [effect 包](https://developer.android.com/reference/androidx/media3/effect/package-summary) |
| 5 | 自建 GL 合成器可行吗 | 可行，官方 API 齐全（`createInputSurface` + EGL + `SurfaceTexture`）；坑集中在生命周期、时间戳单位、16 KB 页对齐 | [文档原文] | 见 §2 |
| 6 | FFmpeg 可分发现状 | ffmpeg-kit 已归档退役（2026-07-02 只读）；继任 FFmpegKitNext 只发源码，不进 Maven；Maven 上最后版本 6.0-2，`lastUpdated` 2023-09-15 | [实测] + [文档原文] | 见 §3.1 |
| 7 | LGPL/GPL 边界 | `--enable-gpl` 加 x264/x265/xvid/vid.stab/rubberband 才变 GPL；`libass`(ISC)、`fribidi`(LGPL-2.1+) 不在 GPL 名单里，开它们不改许可 | [源码] | [configure](https://raw.githubusercontent.com/FFmpeg/FFmpeg/master/configure) |
| 8 | FFmpeg 体积代价 | 单 ABI arm64-v8a：min 12.6 MiB、min-gpl 16.6 MiB（解压后 .so）；四 ABI 全塞进 APK 是 56.2 / 74.4 MiB | [实测] | 见 §3.4 |
| 9 | Compose 时间轴靠不靠得住 | compose-ui 1.13.0 stable（2026-11-18）；关键不是 Compose 本身，是「状态读取放进 draw 阶段」这个写法 | [文档原文] | 见 §4 |
| 10 | ARM 上混合的性能基线 | 没有 Adreno 722 的 EGL 混合公开实测；按带宽推算 1080p×4 层 60fps ≈ 2.5 GB/s，占 LPDDR5 总量 5–10%，不是瓶颈 | [推断] | 见 §5.3 |
| 11 | 时间基准怎么统一 | 全链路用 µs（`MediaExtractor`/`MediaCodec`/`MediaSync`），只有 `SurfaceTexture#getTimestamp` 与 `eglPresentationTimeANDROID` 是 ns | [文档原文] | 见 §6.1 |
| 12 | 帧精确 seek 能做到吗 | 只能 seek 到 sync sample，再「解码到目标帧后丢弃」；精度上限是帧间隔，不是 µs | [文档原文] + [源码] | 见 §6.2 |

---

## 1. Media3 Transformer 的能力边界

### 1.1 版本与发布轨道（2026-12-02）

| 轨道 | 版本 | 日期 | 备注 |
| --- | --- | --- | --- |
| Stable | **1.11.1** | 2026-09-10 | 现在能用的就是这条 |
| Release Candidate | 1.12.0-rc01 | 2026-11-25 更新 | 1.12 起 minSdk 抬到 24 |
| Alpha | — | — | 1.12.0-rc01 之后无 beta/alpha 条目 |

依据：[Media3 releases](https://developer.android.com/jetpack/androidx/releases/media3)（Latest Update November 25, 2026）。

1.12 对我们有两点值得记：新增 `androidx.media3.transformer.codecdb`（CodecDB，按设备实测的编码器质量推荐配置/码率，正好治「同一码率在不同机器上画质抖动」）；`Composition.Builder.setVideoFrameAggregationParameters` 可以在预览与导出两侧配置帧聚合帧率。1.12.0-alpha01 还修了多 sequence 合成里因时间戳量化/取整导致的丢帧，改成「选时间戳最近的帧」，但**仅 API 29+**，且每条视频 sequence 要多持一帧内存。

> 注意：Transformer 首页写的是 API 23+，但 1.12 起 Gradle minSdk 是 24。我们目标 API 26+，两边都不影响。

### 1.2 输入/输出能力表

| 能力 | 现状 | 等级 | 来源 |
| --- | --- | --- | --- |
| 单素材裁剪/转码 | 支持，同格式自动 transmux（不重编） | [文档原文] | [transformations](https://developer.android.com/media/media3/transformer/transformations) |
| 多素材顺序拼接 | 支持，一条 sequence 里连续放 item | [文档原文] | [composition](https://developer.android.com/media/media3/transformer/composition) |
| 多视频 sequence 同时存在（叠加/画中画/分屏） | 支持，sequence 语义就是「轨/层」，时间可重叠 | [文档原文] | 同上 |
| 输出轨数 | 最多 1 条视频轨 + 1 条音频轨；缺轨会补黑帧/静音 | [源码] | [Transformer.java](https://github.com/androidx/media/blob/release/libraries/transformer/src/main/java/androidx/media3/transformer/Transformer.java) |
| 背景音乐/多音轨 | 支持多 audio sequence，但所有含音频 item 必须输出 16-bit PCM 且声道数一致（用 `ToInt16PcmAudioProcessor`/`ChannelMixingAudioProcessor` 兜） | [源码] | 同上 |
| 跨轨转场（crossfade） | **不支持**，官方列为 limitation | [文档原文] | [composition](https://developer.android.com/media/media3/transformer/composition) |
| 叠加层（图片/文字/画布） | 支持：`OverlayEffect` 按 FIFO 叠 `TextureOverlay`，另有 `BitmapOverlay`/`TextOverlay`/`CanvasOverlay`/`DrawableOverlay` | [源码] | [effect 包](https://developer.android.com/reference/androidx/media3/effect/package-summary) |
| 叠加层定位/缩放/旋转 | `StaticOverlaySettings`（anchor + scale + rotation + alpha + HDR 亮度）；静态参数 | [源码] | [StaticOverlaySettings](https://developer.android.com/reference/androidx/media3/effect/StaticOverlaySettings) |
| 时间驱动的几何变换 | 可以。`MatrixTransformation#getMatrix(long presentationTimeUs)` 每帧取 3x3 矩阵，NDC 坐标，变换区外为透明黑 | [源码] | [MatrixTransformation](https://developer.android.com/reference/androidx/media3/effect/MatrixTransformation) |
| 时间驱动的整体透明度 | **不行**，`AlphaScale` 只有构造参数一个静态 float，没有时间维度 → 交叉淡化必须自己实现 `GlEffect` | [源码] | [AlphaScale.java](https://github.com/androidx/media/blob/release/libraries/effect/src/main/java/androidx/media3/effect/AlphaScale.java) |
| 自定义光栅/合成 | `GlEffect`/`GlShaderProgram` 自定义 shader；`VideoCompositor` 接管多路合成策略 | [源码] | [effect 包](https://developer.android.com/reference/androidx/media3/effect/package-summary) |
| 图片输入 | 支持，`setImageDurationMs` + `setFrameRate`；GIF 只取一帧 | [文档原文] | [transformations](https://developer.android.com/media/media3/transformer/transformations) |
| 输出容器 | 默认 `InAppMp4Muxer`（标准 MP4）；fragmented MP4 / WebM / AAC / OGG / WAV 需自定义 `Muxer.Factory` | [文档原文] | [supported-formats](https://developer.android.com/media/media3/transformer/supported-formats) |
| 软解兜底 | **不支持** ExoPlayer 的 bundled software decoder modules → 设备硬解不了的格式，Transformer 也导不出 | [文档原文] | 同上 |
| 只裁剪的快速路径 | `experimentalSetMp4EditListTrimEnabled(true)` 只写 edit list，秒出；但被裁内容仍在文件里（隐私风险） | [文档原文] | [transformations](https://developer.android.com/media/media3/transformer/transformations) |
| 只重编必要段的裁剪 | `experimentalSetTrimOptimizationEnabled(true)`，仅限单素材 MP4、无特效或仅 90° 旋转、编码器 profile/level 兼容 | [文档原文] | 同上 |
| 并发导出 | 同一个 `Transformer` 实例不允许并发；要并行只能多实例 | [源码] | [Transformer.java](https://github.com/androidx/media/blob/release/libraries/transformer/src/main/java/androidx/media3/transformer/Transformer.java) |

### 1.3 多轨到底怎么组

`Composition` = 若干 `EditedMediaItemSequence`，一条 sequence 在语义上就是一条轨。轨之间时间可以重叠，重叠部分由 `VideoCompositor` 决定谁盖谁——默认实现是 `DefaultVideoCompositor`，按 sequence 顺序叠，后加的在上层。所以「多轨合成」这件事，Transformer 是支持的，只是它的表达能力被两件事限制住：

1. **转场没有原语**。两段素材接缝处想要淡入淡出，得让两条 sequence 叠一段时间，再给上层那条 item 挂一个随时间变化的 alpha effect。`AlphaScale` 是常量 alpha，做不了动画；`MatrixTransformation` 有时间参数但只能给你矩阵，输出 alpha 是它自己算的。真要做得干净，是写一个 `GlEffect` + 自己的 `GlShaderProgram`，在 shader 里按 `presentationTimeUs` 算 alpha。这条路的成本在于 `GlShaderProgram` 是 `@UnstableApi`（`AlphaScale` 自己就带这个注解），接口随时可能改。
2. **层数越多，GPU 与内存越吃紧**。多条 sequence 同时解码，就是多个硬解实例并存，这件事的物理上限见 §5.2。

### 1.4 导出速度与硬件编码路径

- 官方明确写了吞吐瓶颈在哪：无重特效时，「瓶颈是硬件 MediaCodec 编码器」[文档原文]（[troubleshooting](https://developer.android.com/media/media3/transformer/troubleshooting)）。
- 特效越重、越靠 GPU，越容易在 encoder 前面堵住；demo app 的 debug preview 会显著拉低吞吐，同一句文档里也写了。
- 编码器可换：`Transformer.Builder.setEncoderFactory`，配合 1.12 的 CodecDB 可以按机型选「实测质量最好」的编码器配置。
- **没有官方给出的「x 倍实时」数字**，别在方案里写具体倍率 → [未验证]。要数字只能自己拿目标机型跑 benchmark（1080p/4K、有无 overlay、有无转场各一组）。

### 1.5 Preview / CompositionPlayer 现状

官方页面把 supported 与 in-development 分得很清楚（[compositionplayer](https://developer.android.com/media/media3/transformer/compositionplayer)）：

| 分类 | 内容 |
| --- | --- |
| 已支持 | 单素材播放；单 sequence 顺序播放；单视频 sequence + 单音频 sequence |
| 开发中 | 多素材预览（画中画、左右分屏、宫格等多视频 sequence）；自定义 graphics engine |

硬约束（会直接卡住「拿它当时间轴预览器」的想法）：

- 整个类 `@ExperimentalApi`，API 可变；
- 默认 `SingleInputVideoGraph.Factory`，**多视频 sequence 必须** `setVideoGraphFactory(MultipleInputVideoGraph.Factory)`；
- 每个 item 必须显式给时长（图片 `setImageDurationMs`，音视频 `EditedMediaItem.Builder#setDurationUs`），否则预览直接不成立；
- repeat mode 只有 OFF / ALL。

结论：**单轨预览 + 背景音乐，可以用它省事；多轨预览（画中画、分屏、转场）今天别指望它**，要么自己写 `VideoGraph`，要么干脆自己搭合成器（§2）。

---

## 2. 自建多轨合成渲染管线（OpenGL ES）

### 2.1 标准管线：官方 API 拼起来只有六步

| # | 环节 | 关键 API | 必须处理的约束 |
| --- | --- | --- | --- |
| 1 | 建解码器，输出到 SurfaceTexture | `MediaCodec.createDecoderByType` + `configure(format, surface, …)` | 解码器输出 surface 由 `SurfaceTexture` 提供 |
| 2 | 把解码帧变成 GL 纹理 | `new SurfaceTexture(texId)` → `GL_TEXTURE_EXTERNAL_OES`，shader 用 `samplerExternalOES` | 尺寸变化要重建纹理/`EGLSurface`；`setDefaultBufferSize` 只影响后续 buffer |
| 3 | 每帧取图 | 解码侧 `releaseOutputBuffer(idx, true)` → `updateTexImage()` → `getTransformMatrix()` | 少乘 transform matrix 会导致画面被裁或拉伸 |
| 4 | 多纹理混合 | 每层一个全屏 quad，按层序 `glBlendFunc` 叠 | 层数多时注意每帧的带宽与采样开销 |
| 5 | 送到预览 or 编码 | 预览走 `EGLSurface`(SurfaceView/TextureView)；导出走 `encoder.createInputSurface()` 当 `EGLSurface`，每帧 `eglPresentationTimeANDROID` | 编码输入 surface 模式下**不能**用 `dequeueInputBuffer` |
| 6 | 收尾 | `signalEndOfInputStream()` | 仅 surface 输入模式可用；调用后输入 surface 立即停止提交数据 |

依据：[SurfaceTexture](https://developer.android.com/reference/android/graphics/SurfaceTexture)、[MediaCodec](https://developer.android.com/reference/android/media/MediaCodec)、[EGLExt](https://developer.android.com/reference/android/opengl/EGLExt)。

这三份 reference 里几句原文值得直接抄进设计文档：

- `SurfaceTexture`：纹理目标是 `GL_TEXTURE_EXTERNAL_OES`，由 `GL_OES_EGL_image_external` 扩展定义 [文档原文]；`getTimestamp()` 返回的是 **ns**。
- `MediaCodec`：「When using an input Surface, there are no accessible input buffers, as buffers are automatically passed from the input surface to the codec. Calling `dequeueInputBuffer(long)` will throw an `IllegalStateException`」[文档原文]。
- `MediaCodec`：「Call `signalEndOfInputStream()` to signal end-of-stream. The input surface will stop submitting data to the codec immediately after this call.」[文档原文]。

### 2.2 已知陷阱（按踩坑概率排序）

| # | 陷阱 | 机制 | 怎么防 |
| --- | --- | --- | --- |
| 1 | 时间戳单位混用 | 解码/编码/容器全是 µs，`SurfaceTexture#getTimestamp` 与 `eglPresentationTimeANDROID` 是 ns。差 1000 倍直接表现为音画漂移或倍速 | 代码里只用 `_us`/`_ns` 后缀区分，边界处集中转换（`releaseOutputBuffer(idx, 1000L * ptsUs)` 就是官方示例的写法） |
| 2 | 编码器 flush/start 后第一帧不是关键帧 | 文档原文：input data after `start()` or `flush()` 必须是 key frame，否则花屏/报错 | seek 后先重喂关键帧；多轨逐帧喂时要保证第一条是 IDR |
| 3 | 分辨率变化没重建 surface | `setDefaultBufferSize` 只对之后的 buffer 生效，`EGLSurface` 尺寸不跟着变 | 监听到 `onFrameAvailable` 里比对尺寸，变了就重建纹理与 `EGLSurface` |
| 4 | 16 KB 页对齐 | NDK r27 及更低编译的 .so，若 `GNU_RELRO` 的 `VirtAddr + MemSiz` 不是 `0x4000` 对齐，链接器把该页标只读后相邻可写数据一起变只读 → 运行期 SIGSEGV | AGP ≥ 8.5.1 + NDK ≥ r28 默认就对齐；用老 NDK 要加 `-Wl,-z,max-page-size=16384`。Google Play **2027-02-01** 起强制 target API 35+ 的更新支持 16 KB |
| 5 | 解码 seek 后没 flush | 「To start decoding data that is not adjacent to previously submitted data (i.e. after a seek) you MUST flush the decoder」[文档原文] | 每次 seek 后 `flush()`，然后从关键帧重喂 |
| 6 | surface 模式下还去拿 input buffer | 见上一节原文，直接抛 `IllegalStateException` | 编码走 surface 就只喂 GL，不碰 buffer API |
| 7 | 忘了 `signalEndOfInputStream` | 编码器永远不吐 EOS，导出卡在最后 | 最后一帧后调用，再 drain encoder 到 `BUFFER_FLAG_END_OF_STREAM` |
| 8 | GL 上下文串线程 | `attachToGLContext` 要求调用线程当前有 context | 一个 render thread 管一个 context；跨线程共享 texture 用 share context |
| 9 | 编码器实例超限 | `getMaxSupportedInstances()` 只是上界，原文写着「the actual number of concurrently operable instances may be less」[文档原文] | 自己维护实例池，失败就降级/串行 |
| 10 | 温度降频 | 长时间导出后机器降频，帧率掉一半是常态 | 导出前读 thermal status，导出中按需降分辨率/降帧率（[推断]，无公开量化数据） |

16 KB 那一条的事实都在 [page-sizes](https://developer.android.com/guide/practices/page-sizes)：`AGP 8.5.1`/`NDK r28` 以上默认对齐、老 NDK 需要 `max-page-size=16384`、崩溃形态是 SIGSEGV、Play 的强制日期是 2027-02-01。对 DuoCut 的直接含义：**任何自己编译的 FFmpeg/第三方 .so，都要在 CI 里过一遍 `check_elf_alignment.sh`**。

### 2.3 现成开源库对照

| 项目 | 状态 | 许可证 | 能拿来干什么 | 链接 |
| --- | --- | --- | --- | --- |
| `androidx.media3.effect` | 活跃，随 Media3 1.11.1 发布 | Apache-2.0 | 现成的 GL effect 框架 + 多路合成器，可以只借它的 `GlShaderProgram`/`VideoCompositor`，不用整条 Transformer | [effect 包](https://developer.android.com/reference/androidx/media3/effect/package-summary) |
| Grafika | Google 的示例工程，README 自陈 `a dumping ground for Android graphics & media hacks`、`It's not stable`、`A perpetual work-in-progress` | Apache-2.0 | EGL + SurfaceTexture + MediaCodec 全链路的参考实现，抄结构不抄代码 | [google/grafika](https://github.com/google/grafika) |
| GPUVideo-android | 停更（最后 push 2023-01-25，678★） | MIT | 用 GL 滤镜处理视频的旧方案，只能当参考；API 老、没有多轨 | [MasayukiSuda/GPUVideo-android](https://github.com/MasayukiSuda/GPUVideo-android) |
| MobileFFmpeg | 已归档（GPL-3.0），README 原文 Not maintained anymore. Superseded by FFmpegKit. | GPL-3.0 | 历史包袱，别碰 | [tanersener/mobile-ffmpeg](https://github.com/tanersener/mobile-ffmpeg) |
| ffmpeg-kit | 已归档（2026-07-02 只读），5857★ | LGPL-3.0 | 见 §3.1，只能继续吃老包 | [arthenica/ffmpeg-kit](https://github.com/arthenica/ffmpeg-kit) |
| ffmpeg-kit-next | 活跃（2026-11-29 有 push，217★） | LGPL-3.0（带 GPL 库时 GPL-3.0） | 唯一官方继任，但只发源码 | [arthenica/ffmpeg-kit-next](https://github.com/arthenica/ffmpeg-kit-next) |
| ffmpeg-android-maker | 活跃度一般（最新 release v2.12 2024-11-25，815★） | MIT | 一键编 FFmpeg .so 的构建脚本，省掉写 toolchain 文件 | [Javernaut/ffmpeg-android-maker](https://github.com/Javernaut/ffmpeg-android-maker) |
| Dhaval2404/Transcoder | 仓库 API 返回 404（2026-12-02） | — | 无法核实，[未验证] | — |

### 2.4 自建合成器的工作量拆解（估计，非实测）

| 模块 | 估时 | 说明 |
| --- | --- | --- |
| EGL 上下文/线程模型 | 3–5 人日 | 一个 render thread + share context，SurfaceView 与编码 surface 两套 draw target |
| 多路解码到纹理 | 3–5 人日 | 每路一个 SurfaceTexture，尺寸变化重建 |
| 层序混合 + 每帧时间映射 | 5–8 人日 | 时间轴 → 各层「该显示哪一帧」的调度，是最容易出错的部分 |
| 帧缓存/预取 | 3–5 人日 | 避免解码抖动导致掉帧 |
| 编码回写与进度 | 2–3 人日 | `eglPresentationTimeANDROID` + EOS |
| 生命周期/旋转/后台/热 | 5–10 人日 | 真正把 demo 变成产品的地方 |

加起来 **20–35 人日** 能出一个能跑的多轨预览器（不含时间轴 UI、不含音频混音）。这个量级和「等 CompositionPlayer 支持多轨预览」的等待成本要摆一起比。

---

## 3. FFmpeg 在 Android 上（重点）

### 3.1 ffmpeg-kit 的死亡时间线

| 时间 | 事件 | 证据 |
| --- | --- | --- |
| 2021 | ffmpeg-kit 接棒已归档的 MobileFFmpeg | [mobile-ffmpeg README](https://github.com/tanersener/mobile-ffmpeg) |
| 2023-09-15 | 最后一个 Maven 版本 `6.0-2` 发布（`lastUpdated=20230915212711`） | [实测] maven-metadata.xml |
| 2026-07-02 | 仓库被 owner 归档为只读 | 仓库页横幅原文 |
| 2026-07 | README 写 `FFmpegKit has been officially retired`，指向 FFmpegKitNext | [README](https://github.com/arthenica/ffmpeg-kit) |
| 2026-08-22 / 2026-10-24 | FFmpegKitNext v9.0.0 / v9.0.2 | [releases.atom](https://github.com/arthenica/ffmpeg-kit-next/releases.atom) |

关键原文（都在归档后的 README 里）：

- 仓库横幅：`This repository was archived by the owner on Jul 2, 2026. It is now read-only.`
- `FFmpegKit has been officially retired. Historical releases and documentation remain available in this repository.`
- 关于继任者：`It is distributed as source only`，并且 `does not publish ready-to-use packages to Maven Central, CocoaPods, pub.dev, or npm`。

所以到 2026 年 12 月，**「gradle 里加一行 `com.arthenica:ffmpeg-kit-*`」这条路在技术上还通（老包还在仓库里），但它是一个三年前停更、绑定 FFmpeg 6.0 的死包**。用它意味着：FFmpeg 里 2023 年以后修的编解码器 bug、新格式（比如更新的 AV1/JPEG XL 支持）、Android 16 的兼容修复，全都拿不到。

### 3.2 三条可走的路

| 方案 | 做法 | 优点 | 代价 | 许可 |
| --- | --- | --- | --- | --- |
| A. 吃老包 | 继续用 `ffmpeg-kit-*` 6.0-2 | 一天能跑通 | 绑 FFmpeg 6.0、无维护、Android 16/16 KB 需自查（老包 .so 是 2023 年编的，16 KB 对齐要实测） | LGPL-3.0（min/video 包）；gpl 包是 GPL-3.0 |
| B. FFmpegKitNext 源码构建 | 用 Nix（默认）或 Windows 的 MSYS2/MinGW-w64 本地编 | 官方继任、API 是 Kotlin、跟 FFmpeg 6.1+ 同步 | 要维护一套构建环境；无预编译包；Windows 支持路径较绕 | 默认 LGPL-3.0，开 GPL 库变 GPL-3.0 |
| C. 自己编 + 自己封 JNI | ffmpeg-android-maker（默认 FFmpeg 8.1.2）或手写 toolchain，只编需要的模块 | 体积可控（裁 decoder/format）、可控 16 KB 对齐、许可最好算 | JNI 层要自己写（音频/字幕/demux 三块接口） | 取决于 configure 开关 |

补充事实：FFmpeg 上游最新稳定版是 **9.1**（[下载页](https://ffmpeg.org/download.html) 源码链接指向 `ffmpeg-9.1.tar.xz`）；ffmpeg-android-maker 默认还是 8.1.2，可以用变量覆盖版本号（README 原文：`By default this script downloads and builds the FFmpeg 8.1.2, but the version can be overridden.`），要求 NDK ≥ r23，支持 armeabi-v7a(neon)/arm64-v8a/x86/x86_64，默认编译 API 19。

另外，**androidx.media3 自己也带一个 FFmpeg 扩展，但救不了视频**：

| 事实 | 原文/证据 |
| --- | --- |
| 只做音频解码 | `libraries/decoder_ffmpeg` 提供 `FfmpegAudioRenderer`；`FfmpegLibrary` 的 `getCodecName` 只映射 aac/mp3/ac3/eac3/truehd/dca/vorbis/opus/amrnb 等音频 MIME |
| 不进 Google Maven | README 原文 `The module is not provided via Google's Maven repository`，要本地编 FFmpeg 再链进去 |
| 视频 renderer 是空壳 | `ExperimentalFfmpegVideoRenderer` 注释原文 `NOTE: This class if under development and is not yet functional.`，`supportsFormat()` 直接返回 `FORMAT_UNSUPPORTED_TYPE`，`createDecoder` 返回 null |
| 构建环境 | README 写测试过 NDK r26b（ABI<21 用 r23c）、推荐 FFmpeg 6.0；`We do not provide support for building this module on Windows` |

含义很直接：**别把「FFmpeg 软解兜底」写进方案里**。设备硬解不了的视频格式，今天在 Android 上没有官方维护的软解路径；正确做法是在导入阶段就限制/转码。

### 3.3 LGPL vs GPL：精确边界（configure 源码）

FFmpeg 的许可不是靠读 README 判断的，是 `configure` 里三张名单决定的。以下是 master 分支 `configure`（2026-12-02 抓取，311,748 B）里的原文名单：

```
EXTERNAL_LIBRARY_GPL_LIST="avisynth frei0r libcdio libdavs2 libdvdnav libdvdread librubberband libvidstab libx264 libx265 libxavs libxavs2 libxvid"
EXTERNAL_LIBRARY_NONFREE_LIST="decklink libfdk_aac libfdk_xhe_aac libmpeghdec"
EXTERNAL_LIBRARY_VERSION3_LIST="gmp libaribb24 libastcenc liblensfun libopencore_amrnb libopencore_amrwb libvo_amrwbenc mbedtls rkmpp"
EXTERNAL_LIBRARY_GPLV3_LIST="libsmbclient"
```

判定逻辑（同文件第 4842–4845 行的 map 调用 + 后面的 license 变量赋值）：

| 命中名单 | 需要开的开关 | 最终 license 字符串 |
| --- | --- | --- |
| `EXTERNAL_LIBRARY_GPL_LIST` | `--enable-gpl` | `GPL version 2 or later` |
| `EXTERNAL_LIBRARY_GPLV3_LIST` | `--enable-gpl --enable-version3` | `GPL version 3 or later` |
| `EXTERNAL_LIBRARY_VERSION3_LIST` | `--enable-version3` | `LGPL version 3 or later`（若同时 `--enable-gpl` 则 GPLv3） |
| `EXTERNAL_LIBRARY_NONFREE_LIST` | `--enable-nonfree` | `nonfree and unredistributable`（**不可再分发**） |

由此得出三条能直接落地的结论：

1. **x264 / x265 / libxvid / vid.stab / librubberband 一开就整包 GPL**，闭源商用不能碰。官方 [legal 页](https://ffmpeg.org/legal.html) 原文还专门点名：`Make sure your program is not using any GPL libraries (notably libx264).`
2. **libass 和 fribidi 不会触发 GPL**。它们不在上面任何一张名单里（libass 是 ISC，fribidi 是 LGPL-2.1+）。常见说法「libass、fribidi 一开就 GPL」是错的——开它们只是把这两个库各自的许可义务带进来，FFmpeg 本体仍是 LGPL。这对我们很重要：**字幕烧录不需要为了 libass 去接受 GPL**。
3. **`--enable-version3` 本身会把 LGPL-2.1 升到 LGPLv3**。ffmpeg-kit 的构建脚本原文写着 `FFmpegKit build scripts always configure FFmpeg with --enable-version3 option. And never enable non-free libraries.`，所以它的「LGPL 包」是 **LGPL v3.0**，不是 2.1。LGPLv3 多了「安装信息/可重新链接」的义务，闭源商用要按 v3 口径写合规文档。

另外几条散落的 die 语句（同文件）：`libaribb24` 需要版本 > 1.0.3 或 `--enable-gpl`；`libzvbi` 同理；`mediacodec requires --enable-jni`；`OpenSSL >= 3.0.0 requires --enable-version3`。**`--enable-jni` 是 Android 上开 MediaCodec 硬解必须的**，忘了它就是软解跑 4K。

闭源商用的最小合规动作清单（依据 [ffmpeg.org/legal.html](https://ffmpeg.org/legal.html) 的 LGPL 合规段）：

1. configure 里不出现 `--enable-gpl` / `--enable-nonfree`；
2. 对 FFmpeg 库用**动态链接**（.so），不要把 .a 静态链进自己的 jni wrapper；
3. 随包提供 FFmpeg 源码（含你改过的 diff 与那行 configure 命令）；
4. About 页面写明「uses FFmpeg under LGPLv2.1+」并给源码下载地址；
5. EULA 里删掉「禁止逆向工程」条款（LGPL 要求允许为调试重新链接而逆向）；
6. 逐个检查你链进去的外部库（官方原文举例 LAME）。

### 3.4 体积代价（实测，不是估算）

做法：从 Maven Central 的 Google 镜像下载 AAR，直接读 zip 内条目大小（`repo1.maven.org` 与 `repo.maven.apache.org` 对本机返回 403，用 `maven-central.storage-download.googleapis.com`）。

| 包 | AAR 大小 | .so 个数 | 解压后合计 | arm64-v8a 单套（解压） | arm64-v8a 单套（zip 内） |
| --- | --- | --- | --- | --- | --- |
| `ffmpeg-kit-min` 6.0-2 | 28.5 MB（28,528,648 B） | 36 | 56.2 MiB | **12.61 MiB** | 6.5 MiB |
| `ffmpeg-kit-min-gpl` 6.0-2 | 36.2 MB（36,190,865 B） | 40 | 74.4 MiB | **16.57 MiB** | 8.2 MiB |

单库里最大的是 `libavcodec.so`：min 版 7.2 MiB，min-gpl 版 10.0 MiB（x264/x265 编进去的代价）。

工程口径：

- **App Bundle 分发时，单设备只装一套 ABI**，真实增量就是 arm64 那 12.6 / 16.6 MiB；
- **打 fat APK 时**是 56.2 / 74.4 MiB，直接决定下载转化率，别干这事；
- 这套数字是 FFmpeg 6.0 的。自己编 FFmpeg 9.1 并用 decoder/format 白名单裁剪，理论上能压到更小，但没有实测 → [未验证]。

---

## 4. Compose 现状与时间轴 UI

### 4.1 版本与稳定性

| 项 | 值 | 证据 |
| --- | --- | --- |
| compose-ui Stable | **1.13.0**（Latest Update 2026-11-18） | [compose-ui releases](https://developer.android.com/jetpack/androidx/releases/compose-ui) |
| Alpha | 1.14.0-alpha01 | 同上 |
| 1.13 具体特性 | 官方 release notes 只写 `Please see the release blog for 1.13`，没有逐条列 → [未验证] 细节 | 同上 |

稳定性这块没什么可争的：Compose 已经过了「能不能上生产」的阶段，问题变成「时间轴这种高频重绘场景怎么写才不掉帧」。

### 4.2 副屏 / 多窗口

| 事实 | 原文要点 | 来源 |
| --- | --- | --- |
| 外接屏是独立 session | 连上外屏会起一个 blank desktop session，手机与外屏各跑各的 app | [support-connected-displays](https://developer.android.com/develop/ui/views/layouts/adaptive/support-connected-displays) |
| 指定在哪块屏启动 | `ActivityOptions.makeBasic().setLaunchDisplayId(displayId)` | 同上 |
| 配置随屏变化 | `LocalConfiguration`/`LocalDensity` 会跟着外屏重组，density 可能不同 | 同上 |
| 拔屏 | activity 被拉回主屏并触发 configuration change → 状态必须能存 | 同上 |
| 多窗口 | Android 12 起默认支持多窗口；Android 9 及以下只有顶部 activity 处于 RESUMED | [support-multi-window-mode](https://developer.android.com/develop/ui/views/layouts/adaptive/support-multi-window-mode) |

对 DuoCut 的直接含义：双屏形态下「时间轴在下屏、预览在上屏」不是靠一块 Surface 硬拆，而是两个 Activity/两个窗口各自跑；播放位置、选区、滚动位置必须是**可持久化的单一状态源**（ViewModel + SavedStateHandle，而不是 `remember`）。configuration change 会真真切切地来。

### 4.3 时间轴（大量 Canvas 绘制 + 手势拖动）的写法

官方性能文档里最要紧的一句（[bestpractices](https://developer.android.com/develop/ui/compose/performance/bestpractices)）：

> `Compose can skip the composition and layout phases entirely---when the color changes, Compose goes straight to the draw phase.`

意思是：把**状态读取放进 lambda modifier**（`Modifier.drawBehind { ... }`、`graphicsLayer { }`）里，播放头移动这种每帧都在变的状态就只触发 draw，不触发重组与布局。反过来，在 composable 函数体里直接读播放位置，就是每帧完整重组一次——文档把这种反向写叫 `backwards write`，后果原话是 `recomposition to occur on every frame, endlessly`。

配套的几条实践：

| 做法 | 依据 |
| --- | --- |
| 每帧变化的状态（播放头、拖拽偏移、缩放）只读在 draw/layout lambda 里 | 上面的 bestpractices |
| 昂贵对象（`Path`、`Paint`、缩略图 bitmap）用 `drawWithCache` 缓存，别在 draw 里 new | [Canvas 文档](https://developer.android.com/develop/ui/compose/graphics/draw/overview) 原文：`drawing text is an expensive operation` |
| 素材列表用 `LazyRow` 并给稳定 key + contentType | bestpractices |
| 手势用 `pointerInput` + `awaitPointerEventScope`，自己算 fling，别套一堆 `detectDragGestures` 叠加 | 同上（组合手势会互相吃事件） |
| 避免在 draw 里做字符串格式化/单位换算 | [推断]，但和「draw 每帧跑」直接相关 |

Canvas 的硬件加速边界（[hardware-accel](https://developer.android.com/topic/performance/hardware-accel)）值得提前知道，画时间轴装饰时容易撞：

| 操作 | 支持情况 |
| --- | --- |
| `drawVertices` | API 29+ |
| `clipPath` | API 18+ |
| `setPathEffect`（仅线条） | API 28+ |
| `setMaskFilter`（BlurMaskFilter/Emboss） | **不支持** |
| `setLinearText` | **不支持** |
| PorterDuff `DARKEN`/`LIGHTEN`/`OVERLAY` | API 28+（framebuffer 模式） |

### 4.4 Compose 还是自定义 View

| 方案 | 适合 | 风险 |
| --- | --- | --- |
| Compose + `drawBehind` | 时间轴刻度、轨道条、播放头、选区遮罩（都是矢量绘制） | 需要严格按「draw 阶段读状态」写，否则每帧重组 |
| Compose 里的 `AndroidView` 包自定义 View | 缩略图胶片带（大量 bitmap 平铺） | 两套生命周期/测量体系，跨屏与 configuration change 更容易出 bug |
| 纯自定义 View（`Choreographer` + `invalidate`） | 需要精确控制帧节奏的复杂交互 | 开发效率低，和 Compose 的其余 UI 割裂 |
| 视频预览区 | **一定**用 `SurfaceView`/`TextureView`（Compose 里 `AndroidView` 包） | Compose 自己画视频帧没有意义，也不该走这条路 |

没有找到「Compose 画 N 个 clip 的时间轴帧率」的公开实测 → [未验证]。这类数字只能自己在目标机型上量。

---

## 5. ARM 安卓性能基线

### 5.1 代理视频（proxy）工作流

厂商一手材料里，Apple 写得最清楚（[Create optimized and proxy files](https://support.apple.com/guide/final-cut-pro/create-optimized-and-proxy-files-verb8e5f6fd/mac)）：

- proxy = 把素材转码成 **ProRes 422 Proxy 或 HEVC**；
- 帧尺寸可选原片的 **12.5%–100%**；
- 原文：`Proxy files increase editing performance and take up considerably less storage space`；
- 转码后**原素材始终保留**，导出时切回原素材。

映射到 Android 的通行做法（[推断]，按上面前两条推）：

| 项 | 建议值 | 理由 |
| --- | --- | --- |
| 代理分辨率 | 720p（4K 素材）或 540p（1080p 素材） | 对应 Apple 的 1/2~1/4 档，硬解压力降一个数量级 |
| 代理编码 | H.264 High profile，短 GOP（≤30 帧） | 短 GOP 直接改善 seek（见 §6.2） |
| 码率 | 8–12 Mbps @720p | 剪辑够用，体积约为原片 1/5 |
| 生成时机 | 导入后台队列，带进度与「跳过」 | 代理没生成完也得能进时间轴（用原素材先顶） |

### 5.2 硬件解码器并发数

`MediaCodecInfo.CodecCapabilities#getMaxSupportedInstances()` 是目前唯一的官方线索，原文很克制：

> `This is a hint for an upper bound. Applications should not expect to successfully operate more instances than the returned value, but the actual number of concurrently operable instances may be less.`

（[CodecCapabilities](https://developer.android.com/reference/android/media/MediaCodecInfo.CodecCapabilities#getMaxSupportedInstances())）

实践口径（[推断]，无公开权威表，需在目标机型上实测）：

| 场景 | 可用实例 | 说明 |
| --- | --- | --- |
| 1080p H.264/HEVC | 2 路解码 + 1 路编码 | 中端机的常见上限 |
| 4K | 1 路解码 + 1 路编码 | 再多就掉 `MediaCodec.CodecException` |
| 多轨预览 | 同时解码数 = 可见轨数，需要按层显隐动态分配/回收 | 画中画最多 2 路是安全线 |

这条是**架构约束**，不是优化项：多轨预览必须做「实例池 + 按需分配 + 拿不到就降级（先只显最上层）」。

### 5.3 Adreno 722 这个级别的混合能力

先说清楚已知与未知：

| 事实 | 状态 |
| --- | --- |
| Adreno 722 随 Snapdragon 7 Gen 4（SM7750-AB）首发，2025-08 上市 | 二手来源（[Notebookcheck](https://www.notebookcheck.nl/Qualcomm-Adreno-722.1111927.0.html)） |
| shader 数量、EU 数、时钟 | 官方未公布 → [未验证] |
| GFXBench / 3DMark 具体分数 | 第三方页有跑分截图但项名对不上，无法逐条引用 → [未验证] |
| 「GPU 比上代快 30%」 | 只见于二手转述，没拿到 qualcomm.com 原页 → [未验证] |
| EGL 多纹理混合在 1080p/4K 下的实测帧率 | **没有任何公开数据** → [未验证] |

那就只能算带宽（[推断]，把每层当成一次读 + 一次写到 framebuffer）：

```
1080p RGBA8 一帧   = 1920*1080*4  = 8.29 MB
4 层：4×8.29 读 + 8.29 写 ≈ 41.5 MB/帧
60 fps  → ≈ 2.5 GB/s

4K RGBA8 一帧      = 3840*2160*4  = 33.2 MB
4 层：4×33.2 读 + 33.2 写 ≈ 166 MB/帧
30 fps  → ≈ 5 GB/s
```

对照：这一代手机 LPDDR5/LPDDR5X 的系统带宽在 50 GB/s 量级（整机共享，不是 GPU 独占）。混合占 5%–10%，**结论是带宽不是瓶颈**；真正的限制按可能性排序是：编码器吞吐（§1.4）、解码器实例数（§5.2）、Surface 队列深度与内存、最后才是 GPU 填充率。

### 5.4 性能预算表（给工程决策用）

| 指标 | 目标 | 依据 |
| --- | --- | --- |
| 多轨预览帧率 | 1080p 画布、2 层可见、30 fps 稳定 | §5.2 的解码器上限 |
| 导出 1080p 单轨 | 接近编码器实时（具体倍率待实测） | §1.4 [未验证] |
| 代理生成 4K→720p | 后台任务，不阻塞 UI | §5.1 |
| 时间轴滚动 | 60 fps 掉帧率 < 5% | §4.3 的写法要求 |
| 内存 | 每路 1080p 解码留 3–4 帧缓冲（≈ 100 MB/路 RGBA） | 按 §5.1 的缓存放量估 |

---

## 6. 三个关键工程问题的现成答案

### 6.1 微秒时间基准

各 API 的单位不统一，这是 A/V 漂移的第一大来源。整理成表照着用：

| API | 单位 | 备注 |
| --- | --- | --- |
| `MediaExtractor#getSampleTime()` | µs | 容器时间戳 |
| `MediaExtractor#seekTo(long, int)` | µs | 只能落 sync sample |
| `MediaCodec.BufferInfo#presentationTimeUs` | µs | 编解码统一用这个 |
| `MediaCodec#releaseOutputBuffer(int, long)` | ns | 渲染时间戳，µs×1000 |
| `SurfaceTexture#getTimestamp()` | **ns** | 帧的生产时间，不是播放时间 |
| `EGLExt.eglPresentationTimeANDROID` | **ns** | 送编码时必须设对，否则容器时间戳错乱 |
| `MediaSync#queueAudio(…, presentationTimeUs)` | µs | |
| `AudioTrack#getTimestamp()` | 帧位置 + ns | `AudioTimestamp` 两个字段 |
| ExoPlayer 内部 | µs | `C.MICROS_PER_SECOND` |

建议：内部全部用 `long` 存 µs，命名带 `_us`；只在 `releaseOutputBuffer` / `eglPresentationTimeANDROID` / `AudioTrack` 三处转 ns，且转换集中在一个工具函数里。

### 6.2 帧精确 seek

结论先说：**Android 上没有「seek 到任意 µs」的 API，帧精确是「解码到目标帧再丢弃」换来的**。机制链条：

1. `MediaExtractor#seekTo(timeUs, mode)` 只有三个 mode：`SEEK_TO_PREVIOUS_SYNC` / `CLOSEST_SYNC` / `NEXT_SYNC`，都只能落到**同步帧（关键帧）**上（[MediaExtractor](https://developer.android.com/reference/android/media/MediaExtractor#seekTo(long,%20int))）。
2. `MediaCodec` 规定：seek 之后（数据不连续）**必须** `flush()`，且 `start()`/`flush()` 之后第一个输入帧必须是关键帧（文档原文见 §2.2 第 2、5 条）。
3. ExoPlayer 把这套包装成 `SeekParameters`，源码里的常量（[SeekParameters.java](https://github.com/androidx/media/blob/release/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/SeekParameters.java)）：`EXACT = new SeekParameters(0, 0)`、`PREVIOUS_SYNC = (Long.MAX_VALUE, 0)`、`NEXT_SYNC = (0, Long.MAX_VALUE)`、`CLOSEST_SYNC = (TIME_UNSET, TIME_UNSET)`，`DEFAULT = EXACT`。文档原话：`Internally the player may need to seek to an earlier sync point and discard media until this position is reached.`

工程落法：

| 需求 | 做法 |
| --- | --- |
| 时间轴拖动时的快速预览 | `SEEK_TO_PREVIOUS_SYNC` + 立即渲染（先给个大概，画面允许差几帧） |
| 松手后的精确停位 | seek 到前一 sync sample → 解码 → **按 `presentationTimeUs` 丢弃小于目标时间的帧** |
| 精度上限 | 帧间隔本身。29.97 fps 是 33.37 ms，24 fps 是 41.7 ms；不要对用户承诺 ms 级 |
| B 帧 | 输出顺序 ≠ 显示顺序，排序必须用 `presentationTimeUs`，不能用解码顺序 |
| 长 GOP 素材 | seek 要解几十帧才到目标，掉帧明显 → 代理素材用短 GOP（§5.1） |

### 6.3 音视频同步

官方给的现成方案是 `MediaSync`（API 23+，[文档](https://developer.android.com/reference/android/media/MediaSync)）：视频侧 `createInputSurface()` 给解码器渲染，音频侧 `queueAudio(ByteBuffer, bufferId, presentationTimeUs)` 交缓冲区，由它按 vsync 调度。文档示例里那句 `codec.releaseOutputBuffer(bufferId, 1000 * info.presentationTime)` 就是 µs→ns 的官方写法。

两条实践要点：

1. **音频当主时钟**。ExoPlayer 就是这么做的：`MediaCodecAudioRenderer implements MediaClock`（[源码 L121](https://github.com/androidx/media/blob/release/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/audio/MediaCodecAudioRenderer.java#L121)），`DefaultMediaClock` 在有 renderer 提供时钟时优先用它，且只允许一个（重复会抛 `Multiple renderer media clocks enabled`）。自己写播放器时同理：`AudioTrack` 的播放位置推着视频走。
2. **音频时间戳别查太勤**。`AudioTrack#getTimestamp` 文档原文：稳定后 `query for a new timestamp approximately once every 10 seconds to once per minute. Calling this method more often is inefficient.`，而且「按某个播放位置要精确时间」是不可能的，原文建议 `consider implementing that at application level`——也就是自己按采样率在两个时间戳之间外推。

阈值之类的经验值（一帧内不纠、超过 100 ms 重新对齐）没有官方数字 → [推断]，需要在真机上标定。

---

## 7. 选型建议（对照 DuoCut 的实际需求）

| 需求 | 推荐方案 | 理由 | 风险 |
| --- | --- | --- | --- |
| 多轨导出 | Media3 Transformer + `Composition`（多 video sequence + `MultipleInputVideoGraph`），转场自己写 `GlEffect` | 唯一被官方维护、能出成片的路径；省掉编码器/封装/时长对齐的活 | effect 包多数类标 `@UnstableApi`；转场自研 |
| 多轨预览 | 自建 EGL 合成器（§2），可复用 media3-effect 的 shader 工具 | CompositionPlayer 多轨预览未完成 | 20–35 人日的自研成本（§2.4） |
| 导入/软解兜底 | MediaCodec 硬解；导入阶段就对不支持的格式转码，不承诺软解 | media3 的 FFmpeg 视频 renderer 是空壳；ffmpeg-kit 已退役 | 用户可导入格式少于桌面版 |
| 音频/字幕/特殊容器 | FFmpeg 自编译（LGPL，动态链接），只做 demux / 音频解码 / ASS 渲染 | 这层 MediaCodec 做不了；LGPL 可闭源商用 | 体积 +12–17 MiB/ABI；构建与合规要专人维护 |
| 时间轴 UI | Compose 1.13 + `drawBehind`，缩略图胶片带用 `AndroidView` | §4.3 的写法足够 | 需要严格的架构纪律（状态只读在 draw 阶段） |
| 视频预览控件 | `SurfaceView`/`TextureView` + Compose `AndroidView` | 视频帧必须走 surface | 生命周期与副屏切换要专门测 |
| 时间基准 | 内部统一 µs `long`，边界处转 ns | §6.1 | 无 |

两条分叉，取决于产品节奏：

- **MVP（3 个月内出可演示版本）**：全靠 Media3 Transformer 导出 + CompositionPlayer 做单轨预览，时间轴支持多轨但预览只显示当前激活轨；转场先不做，用硬切 + 淡入淡出（`AlphaScale` 静值能做叠化的一侧）。这样不需要自研合成器，也不需要 FFmpeg。
- **产品级（多轨实时预览 + 转场 + 字幕）**：自研 EGL 合成器（§2）+ Transformer 只负责编码封装 + FFmpeg LGPL 负责音频/字幕/demux。这条路要三个人月的量级，且 16 KB 对齐、许可合规、机型矩阵三件事都得有人长期盯。

---

## 8. 未验证清单（别当结论用）

| # | 事项 | 为什么没验证 | 怎么验 |
| --- | --- | --- | --- |
| 1 | Adreno 722 的 EGL 多轨混合实测帧率 | 没有公开数据；厂商页不给 shader 数 | 在 SD 7 Gen 4 真机上跑 4 层 1080p/4K 混合 benchmark |
| 2 | CompositionPlayer 多视频 sequence 预览的真实可用度 | 文档说 in development，但 1.12 的 release notes 已经在修多 sequence 的帧聚合问题 | 用 media3 demo 起一个双 sequence 的 Composition，看能否预览 |
| 3 | FFmpeg 9.1 在 NDK r30 + 16 KB 环境下的自编译可行性与体积 | 只做了文档/源码核查，没有真的编一次 | 用 ffmpeg-android-maker 编一次 arm64，量 `.so` 总体积并跑 `check_elf_alignment.sh` |
| 4 | Transformer 导出的「x 倍实时」 | 官方不给数字 | 目标机型跑 1080p/4K、有无 effect 的矩阵 |
| 5 | Compose 时间轴在万级 clip 下的帧率 | 无公开 benchmark | 造 10k clip 的假数据，用 Macrobenchmark 量 |
| 6 | Adobe 的 proxy 工作流官方说明 | helpx 页面对本机返回 403 | 换网络或直接引 Apple 那份 |
| 7 | `Dhaval2404/Transcoder` 仓库状态 | GitHub API 返回 404 | 可能已删除/改名，需人工确认 |
| 8 | Compose 1.13 的逐条新特性 | release notes 只给 blog 链接 | 读 2026-11 的 Compose blog |

---

## 来源与版权说明

本笔记的事实全部来自公开来源，抓取时间均为 2026-12-02：

- Android Developers / androidx 官方文档与 release notes（`developer.android.com`）；
- androidx/media、FFmpeg 的公开源码与仓库元数据（`github.com`、`raw.githubusercontent.com`）；
- Maven Central 镜像上的 AAR 文件（体积数据为直接读取 zip 条目所得，可复现）；
- Apple 支持文档（代理工作流）、Notebookcheck（Adreno 722 规格，二手）。

文中提到的媒体库、FFmpeg 及其外部库的许可证以其各自仓库/官网声明为准；本文只做事实整理，不构成法律意见。商用前的合规结论请让法务按 §3.3 的清单再过一遍。

引用媒体库版本：Media3 1.11.1 / 1.12.0-rc01、Compose UI 1.13.0、FFmpeg 9.1（上游最新）、ffmpeg-kit 6.0-2、FFmpegKitNext v9.0.2、ffmpeg-android-maker v2.12。