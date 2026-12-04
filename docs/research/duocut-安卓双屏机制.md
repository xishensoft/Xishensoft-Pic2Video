# Android 双屏掌机的显示与输入机制事实核查（2026-12）

> 研究对象：Retroid Pocket Duo、AYN Thor 这类「两块物理屏」的 Android 掌机——系统到底怎么暴露两块屏，app 怎么同时往两块屏画，触摸与 IME 走哪条路。供 DuoCut 决定「双屏 UI 用 Presentation、第二个 Activity，还是别的」。
> 证据截止：**2026-12-02**，链接均当日抓取；优先一手来源（source.android.com / developer.android.com / AOSP 源码 / 厂商官方仓库）。
> **一句话结论：两块屏是两个独立 logical Display（Thor = displayId 4，Duo = displayId 2），不是一块大屏切两半。厂商在系统层给副屏打了 `FLAG_PRESENTATION`、配了 secondary home 和常驻助手 app。app 侧用官方 API 就能同进程往两块屏画（Presentation 或第二个 Activity），但三条硬约束绕不开：全系统只有一个「聚焦屏」、IME 默认回落到主屏、per-display VSYNC 不存在（两块屏都由主屏 vsync 驱动）。**

## 怎么读这份笔记

结论都标了来源等级，别把社区推断当官方行为：

| 标记 | 含义 |
| --- | --- |
| **[文档原文]** | 官方文档或 reference 页原话，链接点开可核对 |
| **[源码]** | 从 AOSP `frameworks/base` 源码读到的实现（含行号） |
| **[厂商/社区源码]** | 厂商官方仓库、或带源码与 ADB 命令的社区工程文档；**本调研没有真机**，这类结论是别人跑过并写下了可复现的数字，不是我跑的 |
| **[推断]** | 由文档/规格推出来，没有实测支撑 |
| **[未验证]** | 拿不到一手来源，只留线索与验证方法 |

设备侧数字集中在 §3，坑集中在 §5，能直接支撑决策的是 §4 与 §6。

---

## 0. 结论速览

| # | 问题 | 结论 | 等级 | 证据 |
| --- | --- | --- | --- | --- |
| 1 | 两块物理屏怎么暴露 | 两个独立 logical `Display`。Thor 副屏 `displayId 4`、`1240×1080`、`type INTERNAL`、`FLAG_PRESENTATION`；Duo 副屏 `displayId 2`、`1280×960`(4:3)、`densityDpi 320` | [厂商/社区源码] | §3.2、§3.3 |
| 2 | 是一个大逻辑屏切两半吗 | 不是。两块屏各自有 `DisplayInfo`、各自 `layerStack`（Duo：主 0、副 2）、各自 SurfaceFlinger port（146/147） | [厂商/社区源码] | §3.3 |
| 3 | 副屏能当 Presentation 宿主吗 | 能，条件是厂商给打了 `FLAG_PRESENTATION` 且不是 `FLAG_PRIVATE`；两款掌机都满足 | [文档原文]+[源码] | §1.2 |
| 4 | Presentation 是什么窗口 | `extends Dialog`，窗口类型 `TYPE_PRESENTATION`(2037) 或 `TYPE_PRIVATE_PRESENTATION`(2030)，`Gravity.FILL`，不抢输入焦点，会盖住同屏其它 activity | [源码] | §1.3 |
| 5 | 同进程能同时画两块屏吗 | 能。两条路：主 Activity + 一个 `Presentation`（同进程两个 window），或两个 Activity（第二个 `setLaunchDisplayId`）。**2026-12-04 真机补注：Duo 副屏 `DisplayInfo.canHostTasks=false`，第二 Activity 那条路存疑，见 §3.3 的注** | [源码]+[厂商/社区源码]+[真机 dump] | §4 |
| 6 | 副屏触摸谁收 | 触摸屏按**端口**绑定到 display（`/vendor/etc/input-port-associations.xml`），事件投给该 display 上有焦点的窗口；Duo 副屏触摸是独立设备 `fts_ts_sec` | [文档原文]+[厂商/社区源码] | §2.1 |
| 7 | 焦点是全局还是每屏一个 | 默认全局一个「聚焦屏」；`config_perDisplayFocusEnabled` 可开多焦点，官方明确不建议在双屏设备上开 | [文档原文] | §2.2 |
| 8 | 副屏能弹键盘吗 | 不能，而且比预期更绝：策略是 `DISPLAY_IME_POLICY_FALLBACK_DISPLAY`（文档说回主屏），但 **2026-12-04 真机实测副屏 EditText 请求键盘后两块屏都不弹**（`mInputShown=false`、`mImeWindowVis=0`，路由已指向 display#2）；`setDisplayImePolicy` 是 `@hide` | [源码]+[文档原文]+[真机实测] | §5.1 |
| 9 | 两屏 vsync 独立吗 | 不独立。官方原话：per-display VSYNC 不支持，所有屏都由主内屏 vsync 驱动 | [文档原文] | §4.5 |
| 10 | 副屏起 Activity 要 NEW_TASK 吗 | 官方 launch policy 页没有这条要求；真正门槛是 display 归属/安全策略与 launchMode。民间说法未获文档支持 | [文档原文] | §1.4 |
| 11 | 能截/录副屏画面吗 | 系统截屏默认只覆盖 display 0；`screencap -d` 要 64 位 SurfaceFlinger physical id | [厂商/社区源码] | §5.6 |
| 12 | Duo 的芯片 | `CQ7790S`（Moorechip `sun`），GPU `Adreno 722`，8 核最高 2.8GHz，AI 24 TOPS，2× MIPI-DSI up to 4K60 | [文档原文]+[厂商/社区源码] | §3.4 |
| 13 | Thor 的芯片 | `QCS8550`（Dragonwing，代号 `kalama`，8 Gen 2 的 IoT 版），GPU `Adreno 740` | [文档原文]+[厂商/社区源码] | §3.4 |
| 14 | Android 14/15/16 变了什么 | Android 16 QPR3 起 connected display 正式可用（接显示器起独立 desktop session）；Android 16 把 `DisplayControl.createDisplay` 换成 `createVirtualDisplay(String, boolean)` | [文档原文]+[厂商/社区源码] | §2.3 |

---

## 1. Android 的多显示器模型

### 1.1 `getDisplays()` 什么时候返回多个

- `DisplayManager.getDisplays()` 的文档原话是「Gets all currently valid logical displays」，等价于 `getDisplays(null)`；要拿「适合投影的屏」用 `getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)`。[文档原文](https://developer.android.com/reference/android/hardware/display/DisplayManager#getDisplays())
- 过滤逻辑在源码 `DisplayManager.isPresentationDisplay()`：排除 `DEFAULT_DISPLAY`，要求 `flags & FLAG_PRESENTATION != 0`，且 type ∈ {`TYPE_INTERNAL`, `TYPE_EXTERNAL`, `TYPE_WIFI`, `TYPE_OVERLAY`, `TYPE_VIRTUAL`}。**内建第二块屏也可以是 presentation display**，只要厂商给它打了 `FLAG_PRESENTATION`——两款掌机都这么做了。（`DisplayManager.java:748-759`，[源码](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/hardware/display/DisplayManager.java)）
- 物理屏数量上限：Android 9 及以下 SurfaceFlinger 与 DisplayManagerService 假定**最多两块**物理屏（硬编码 0/1）；Android 10 起用 HWC 的 EDID 生成稳定 64 位 ID，能管任意块数。[文档原文](https://source.android.com/docs/core/display/multi_display/displays)
- 类型判定：Android 10 及以下「主内屏 = `TYPE_INTERNAL`，其余一律 `TYPE_EXTERNAL`，不管实际怎么接」，Android 11 起按连接类型正确分类。**「内建副屏被报成 INTERNAL」这件事本身要求 Android 11+**——Thor（Android 13）与 Duo（Android 16）都满足。[文档原文](https://source.android.com/docs/core/display/multi_display/displays)
- 稳定标识：`DisplayInfo.uniqueId` 格式为 `local:<stable-id>`（物理）、`network:<mac-address>`、`virtual:<package-name-and-name>`；`DisplayAddress.Physical#getPort()` 取端口号；验证命令 `adb shell dumpsys SurfaceFlinger --display-id`。[文档原文](https://source.android.com/docs/core/display/multi_display/displays)

> 对 DuoCut 的意义：**不要缓存 `Display` 对象，也不要按 `displayId` 硬编码**。Duo 上副屏是 2，Thor 上是 4，同一份代码在两台机器上 id 不同，只能按「非 DEFAULT 且带 `FLAG_PRESENTATION`」去找。

### 1.2 哪些 display 能做 Presentation 宿主

官方 `Presentation` 文档写得客气但意思清楚：「not all displays are appropriate for showing presentations… presentations on internal displays are restricted and may require the application's task to be focused on a different display… Violating these rules will result in `WindowManager.InvalidDisplayException` being thrown when invoking `show()`. If the conditions… are no longer met while it is already visible, the system will automatically dismiss it and the application will receive the `onStop()` callback. **When shown, a presentation will occlude other activities on the target display for security reasons.**」[文档原文](https://developer.android.com/reference/android/app/Presentation)

落到代码上是三层闸门，都在 `WindowManagerService.addWindow()`：

| 闸门 | 条件 | 失败结果 | 源码位置 |
| --- | --- | --- | --- |
| 显示访问权 | `displayContent.hasAccess(session.mUid)` 为假（`FLAG_PRIVATE` 且 uid 不是 owner、也不在该屏上） | `ADD_INVALID_DISPLAY` | `WindowManagerService.java:1587-1593` |
| private presentation | `TYPE_PRIVATE_PRESENTATION` 但屏不是 private | `ADD_PERMISSION_DENIED`，日志 `Attempted to add private presentation window to a non-private display.  Aborting.` | `WindowManagerService.java:1595-1617` |
| public presentation | `TYPE_PRESENTATION` 但 `!display.isPublicPresentation()` | `ADD_INVALID_DISPLAY`，日志 `Attempted to add presentation window to a non-suitable display.  Aborting.` | `WindowManagerService.java:1595-1617` |

`Display.isPublicPresentation()` 就一行：`return (mFlags & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) == Display.FLAG_PRESENTATION;`（`Display.java:2066-2069`，[源码](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/view/Display.java)）；`Display.hasAccess`（`Display.java:2048-2060`）：`(flags & FLAG_PRIVATE) == 0 || uid == ownerUid || uid == Process.SYSTEM_UID || uid == 0 || DisplayManagerGlobal.getInstance().isUidPresentOnDisplay(uid, displayId)`。

两款掌机的副屏都带 `FLAG_PRESENTATION`、都不带 `FLAG_PRIVATE`，所以第一、三层都过；`Presentation` 在 `:232-238` 按 `(display.getFlags() & Display.FLAG_PRIVATE) != 0 ? TYPE_PRIVATE_PRESENTATION : TYPE_PRESENTATION` 选类型，落到两款机上就是 `TYPE_PRESENTATION`（`Presentation.java:232-238`，[源码](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/app/Presentation.java)）。

另外两条必须知道：

- **主屏上创建 Presentation 会立刻抛 `InvalidDisplayException`**（`Presentation.java:117-121`）。想「副屏没有就退化成主屏上的一个 View」，不能靠 Presentation 兜底，得写两套视图。
- 从 S（Android 12）起 Presentation 会从 display 建独立 window context，自己改 `Window#setType` 会造成 window context 不匹配，`show()` 抛 `WindowManager.InvalidDisplayException`（`Presentation.java:180-184`）。
- `FLAG_PRIVATE` 的语义：「Only the application that owns the display and apps that are already on the display can create windows on it」；`FLAG_PRESENTATION`：「secondary displays that are suitable for use as presentation displays such as external or wireless displays」。[文档原文](https://developer.android.com/reference/android/view/Display#FLAG_PRIVATE)

### 1.3 Presentation 是 Dialog，这件事的三个后果

`public class Presentation extends Dialog`（`Presentation.java:152`），构造里 `super(createPresentationContext(...), theme, false)`，窗口 `Gravity.FILL`、`setCanceledOnTouchOutside(false)`（`:227-229`）。

| 后果 | 具体行为 | 工程含义 |
| --- | --- | --- |
| 它是 Dialog，不是 Activity | 生命周期挂在宿主 Activity 上；宿主 `onStop` 它跟着停；没有独立任务栈、不在 Recents | 副屏 UI 想「独立存活、独立恢复」得用第二个 Activity，不能指望 Presentation |
| 它不抢输入焦点 | Tandem 在 `onCreate` 里 `window.addFlags(FLAG_NOT_FOCUSABLE)`，注释写 `Never take input focus from the top screen` | 副屏上的编辑控件拿不到 IME（§5.1）、拿不到返回键，要自己转发 |
| 它会盖住同屏的 activity | 官方原话 `a presentation will occlude other activities on the target display for security reasons` | 副屏只能留给自己的 UI；同屏还要跑系统 launcher 或别的 app 就会打架 |

生命周期上它自己注册 `DisplayListener`（`Presentation.java:263`）：display 移除 → `handleDisplayRemoved()` → `onDisplayRemoved()`（默认 dismiss）；display 参数变化 → `onDisplayChanged()`（`:291-309, :338-352`）。

Tandem 在 Thor 上的处理值得抄：**不 dismiss，只 hide**。`park()` 用 `FLAG_NOT_TOUCHABLE` + `hide()`，`unpark()` 清 flag + `show()`，注释写明「On a hidden (not dismissed) dialog, `show()` only makes its window visible again.」（`ui/BottomScreen.kt:173-193`，[厂商/社区源码](https://github.com/ZahakJ/tandem)）

### 1.4 在副屏上起 Activity

官方 [Activity launch policy](https://source.android.com/docs/core/display/multi_display/activity-launch) 页逐条抄：

- 默认：「By default, the activity launches on the same display as the caller.」从 launcher 起的新实例落回同一块屏，不需要额外 flag。
- 指定：「Use `ActivityOption#setLaunchDisplayId(int)` to target a specific display for activity launch.」
- 从「没有 display 归属的来源」发起（shell、Application context）：「the activity is placed on the top display on which the user last interacted with the device or from which the last activity was launched.」
- 命中已存在实例：「an activity surfaces on the same display where it was last used. If the target display is specified with `ActivityOptions#setTargetDisplayId()`, then the activity is moved to that display (if allowed by security and other restrictions).」
- 安全限制：「apps can launch their own activities only on a virtual display of their creation in Android 10」；`INTERNAL_SYSTEM_WINDOW` 可任意 display；`ACTIVITY_EMBEDDING` + `FLAG_ALLOW_EMBEDDED` 可起别人的；「Activity launches on private displays are allowed only for the owner or activities present on that display.」，「Similar restrictions apply to adding windows to displays.」；「Most security restrictions are applied in the `ActivityStackSupervisor#isCallerAllowedToLaunchOnDisplay()` method.」
- 预检查：`ActivityManager#isActivityStartAllowedOnDisplay(Context, int, Intent)`（API 29）——「Some launch restrictions may apply to secondary displays that are private, virtual, or owned by the system, in which case an activity start may throw a SecurityException.」[文档原文](https://developer.android.com/reference/android/app/ActivityManager#isActivityStartAllowedOnDisplay(android.content.Context,%20int,%20android.content.Intent))

**关于「副屏起 Activity 必须 `FLAG_ACTIVITY_NEW_TASK`」：官方文档没有这条。** 我在 `ActivityStarter.java` 里逐处搜 display，只找到 DWPC（`DisplayWindowPolicyController`，虚拟屏/伴侣设备用）拦截、「Do not reuse home activity on other display areas」、以及「目标 display 是否等于 `mPreferredTaskDisplayArea`」，没有 NEW_TASK 检查。这条民间规则更像是「跨屏必然落在另一个 task」的口口相传。定级 [未验证]：**在 Duo/Thor 上到底强不强制，要真机验**。

官方 Compose 指南补了句更实用的：「If the selected launch mode for an activity allows multiple instances, launching on a secondary screen can create a new instance of the activity. **Both activities are resumed at the same time**, which can be beneficial for certain multitasking scenarios.」[文档原文](https://developer.android.com/develop/ui/compose/layouts/adaptive/support-connected-displays)

### 1.5 副屏上的「home」：你看到的桌面不是主屏桌面

这是双屏掌机最容易踩空的一层。官方 [Display support](https://source.android.com/docs/core/display/multi_display/displays) 说系统设置存 `/data/display_settings.xml`（`DisplayWindowSettings`），项里就有「Content removal mode (when display is removed)」和「Support for system decorations and IME」，即「副屏放什么装饰、拔屏时窗口去哪」是**按屏配置**的。

副屏 home 的解析在 `RootWindowContainer`：`resolveSecondaryHomeActivity()` 的 javadoc 给优先级「For secondary display areas, the home activity must have category `SECONDARY_HOME`…」，并且**拒绝 `singleTask`/`singleInstance`**：`:1736-1741` `final boolean supportMultipleInstance = homeInfo.launchMode != LAUNCH_SINGLE_TASK && homeInfo.launchMode != LAUNCH_SINGLE_INSTANCE; if (!supportMultipleInstance) return false;`（注释 `Can't launch home on secondary displays if it requested to be single instance.`）。`shouldPlaceSecondaryHomeOnDisplayArea`（`:1660-1694`）还要求 `taskDisplayArea.canHostHomeTask()`、DEVICE_PROVISIONED、CE storage unlocked、`display.isHomeSupported()`。[源码](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/wm/RootWindowContainer.java)

两家 ROM 的实际配置：[厂商/社区源码](https://github.com/stormpanda/better-dual-screen-assistant) 记录 Thor 的 Presentation 背后跑 `com.android.launcher3/.secondarydisplay.SecondaryDisplayLauncher`；Duo 的副屏有完整 `DefaultTaskDisplayArea`（`SecondaryDisplayLauncher` + 普通用户 app 任务），所以 `IActivityTaskManager.getAllRootTaskInfosOnDisplay(2)` 与 `moveRootTaskToDisplay(taskId, 2)` 都能直接用。

> 对 DuoCut 的意义：副屏不是「空白的第二块画布」，它有自己的 launcher 与任务栈。你的副屏窗口要么用 Presentation 盖上去，要么用 Activity 占一个 task，两条路都要处理「用户按 Dual Screen 键 / 切屏幕模式」之后的 `onStop`。

---

## 2. 输入：副屏的触摸与焦点由谁决定

### 2.1 触摸怎么找到副屏上的窗口：端口绑定

这是整套双屏输入的地基，官方 [Input routing](https://source.android.com/docs/core/display/multi_display/input-routing) 页把历史讲得很直白：「In Android 9 and lower, there was no way to interact with multiple displays via touch, because there was no association mechanism between displays and input devices.」（同段点名这也影响「foldable devices with multiple built-in displays」。）

Android 10 起用**物理端口**做关联：「The association is done by port numbers where port refers to the physical port to which a display is connected.」「The association is configured in `/vendor/etc/input-port-associations.xml`」，格式是：

```xml
<ports>
  <port display="0" input="usb-xhci-hcd.0.auto-1.1/input0" />
  <port display="1" input="usb-xhci-hcd.0.auto-1.2/input0" />
</ports>
```

其余要点：[文档原文](https://source.android.com/docs/core/display/multi_display/input-routing)

- 「If you specify an association for a specific input device and the corresponding display isn't present in the system, the input device is disabled until the respective display appears. The association is performed only for touch devices.」
- 「Routing for dynamic multi-displays」，即 Android 10 只支持**静态**多屏关联，动态关联没开；dock/触控板这类场景要么预置路由，要么用虚拟输入设备再给虚拟设备加路由。
- 实现落在 `InputReaderConfiguration` 与 `TouchInputMapper.mViewport`：「`TouchInputMapper.mViewport` is set to the viewport that matches the port specified for `InputDevice.location`」；输入端口用 `EVIOCGPHYS` ioctl 取。
- 排查三板斧：`adb shell dumpsys input`（看 Event Hub State 的 `location`）、`adb shell dumpsys display`（看 `DisplayDeviceInfo` 的 `address`）、`adb shell dumpsys SurfaceFlinger --display-id`。

落到 Duo 上，社区文档给出的设备名与视口正好印证这套机制：`fts_ts`（`/dev/input/event5`）是上屏 `1920×1080` 触摸，视口 `INTERNAL: displayId=0`；`fts_ts_sec`（`/dev/input/event6`）是下屏 `1280×960` 触摸，视口 `EXTERNAL: displayId=2`，且受 `sys.temp.disabled.touch` 闸门控制（写 `"1,0"` 关上屏触摸、`"0,1"` 关下屏触摸）。[厂商/社区源码](https://github.com/stormpanda/better-dual-screen-assistant/blob/main/docs/devices/RETROID_POCKET_DUO.md)

> 工程含义：**普通 app 的窗口能直接收到副屏触摸**（事件按 display 归属投递，坐标已归一到该 display 的窗口空间），不需要任何特殊权限。前提是你的窗口真的在副屏上、且该屏的触摸没有被厂商关掉。

### 2.2 焦点：默认只有一个屏「有焦点」

这一段是官方 [Display support](https://source.android.com/docs/core/display/multi_display/displays) 的原文，值得整段读：

> 「To support several input sources that target individual displays at the same time, Android 10 can be configured to support multiple focused windows, at most one per-display. This is intended only for special types of devices when multiple users interact with the same device at the same time and use different input methods or devices, such as Android Automotive. **It is strongly recommended that this feature not be enabled for regular devices, including multi-screen devices or those used for desktop-like experiences.**」

官方给的理由是安全：恶意 app 可以在自己创建的离屏虚拟屏上放一个带输入框的 activity，两边都显示闪烁光标，而「input from a keyboard (hardware or software) is entered into the topmost activity only」，用户分不清键盘敲进了谁。开关是 `com.android.internal.R.bool.config_perDisplayFocusEnabled`，代码里是 `WindowManagerService#mPerDisplayFocusEnabled`。

关键行为在这里，也是「副屏能不能拿焦点」的唯一一份官方描述：

> 「InputDispatcher can now have multiple focused windows (one per display). **If an input event is display-specific, then it's dispatched to the focused window in the corresponding display. Otherwise, it's dispatched to the focused window in the focused display, which is the display that the user most recently interacted with.**」

配套符号：`InputDispatcher::mFocusedWindowHandlesByDisplay`、`InputDispatcher::setFocusedDisplay()`、`NativeInputManager::setFocusedApplication()`；WM 侧 `DisplayContent#mCurrentFocus`、`DisplayContent#mFocusedApp`。同一页还有一句兼容性说明：「In Android 9 and lower, at most one window in the system has focus at a time… In the rare case when two windows from the same process would be focused, the system provides focus only to the window that's higher in the Z-order. This restriction is removed for apps that target Android 10.」

| 事件类型 | 去哪个窗口 | 依据 |
| --- | --- | --- |
| 触摸（有 display 归属） | 该 display 上有焦点的窗口 | 上面 InputDispatcher 原话 + §2.1 的 port 绑定 |
| 手柄/键盘等无 display 归属的按键 | 「最后交互过的 display」上聚焦的窗口 | 同上原话 |
| 厂商可覆盖 | Duo/Thor 有 `screen_focus_lock` / `enable_system_key_focus_lock` 两个 `Settings.System` 键，把输入锁到 `0` 或副屏 | [厂商/社区源码]（两款机型的 capability matrix 都列了，值 0/1/2） |

社区侧的体感记录与之一致：Thor 上「手柄键（含 `KEYCODE_BACK`）在副屏面板上一律转发给 MainActivity」、「手柄跟着最后触摸的屏」、「焦点会自己跳屏」；fushi 干脆把「触摸能不能用无法检测，所以每个面板都必须能用手柄驱动」写成已知限制。[厂商/社区源码](https://github.com/hajisensai/fushi)

Tandem 还留了一条 ROM 特有行为的注释：按键「normally reach the activity… But the AYN Thor hands controller input to the presentation of the app in front by itself」——即 Thor 的 ROM 会把控制器事件直接送给前台 app 所在的那个 Presentation。这说明**厂商在 focus 上做过定制，不能只按 AOSP 默认行为设计**。（`ui/BottomScreen.kt:139-155`）

### 2.3 Android 14 / 15 / 16 改了什么

| 版本节点 | 变化 | 对双屏 app 的影响 | 来源 |
| --- | --- | --- | --- |
| Android 10 | 引入多 display 的输入端口绑定、per-display IME 策略、`isActivityStartAllowedOnDisplay` | 上面的基本面 | [文档原文] |
| Android 11+ | 副屏能正确标成 `TYPE_INTERNAL`；per-display VSYNC 仍不支持 | 内建双屏的正确建模从这版开始 | [文档原文] |
| Android 14 | 官方开始把 `ITaskFpsCallback` 一类帧率回调用于 app 帧统计（Android 14–16 可用） | 双 window 场景下量帧率要靠它，而不是全局计数器 | [厂商/社区源码] |
| Android 15 / 16 | connected display 与 desktop windowing 合流：接显示器起独立 desktop session（taskbar + 自由窗口）；支持 desktop windowing 的平板接外屏时「the two displays then function as one continuous system」 | 双屏掌机上「每块屏一个 desktop session」的模型正在变成默认；窗口缩放与新窗口尺寸类（Large 1200–1600dp、Extra-large ≥1600dp，WindowManager 1.5.0） | [文档原文](https://developer.android.com/blog/posts/android-devices-extend-seamlessly-to-connected-displays) |
| Android 16 | connected display 支持随 QPR3 正式可用（GA），支持机型含 Pixel 8/9/10、Galaxy S26/Fold7/Flip7/Tab S11 | 上述行为从「预览」变「正式」，可当稳定目标 | 同上 |
| Android 16（内部 API） | `services.jar` 把 `DisplayControl.createDisplay` 换成 `DisplayControl.createVirtualDisplay(String, boolean): IBinder` + `destroyVirtualDisplay(IBinder)`；`setDisplaySurface`/`setDisplayProjection`/`setDisplayLayerStack` 移到 `SurfaceControl$Transaction`；`VirtualDisplayConfig$Builder.setDisplayIdToMirror(int)` 可做镜像 | 如果打算靠系统虚拟屏镜像副屏，API 在 16 上换过一次，得按 SDK 版本分支 | [厂商/社区源码] |

官方 Compose 指南里两条对「跨屏后生命周期」最实用的原话，可直接拿去写设计约束：

- 「If an activity is running on an external display when the display is disconnected, the system moves the activity to the primary display. The move triggers configuration changes—such as screen size and density changes—which can cause the activity to be recreated.」
- 「When an activity moves to a secondary display, your app can experience a context update, window resizing, and configuration and resource changes. If the activity handles the configuration change, it is notified in `onConfigurationChanged()`. Otherwise, the activity is relaunched.」

（同页还明确 `launchDisplayId` 需要 API 26+。）[文档原文](https://developer.android.com/develop/ui/compose/layouts/adaptive/support-connected-displays)

---

## 3. 双屏掌机到底怎么暴露两块屏

### 3.1 一句话：两个 Display，厂商只在系统层加料

三款机器里有两款（Thor、Duo）有可核对的、带 `dumpsys` 级别细节的社区技术文档，结论一致：**副屏是一个正常的内建 logical `Display`，`FLAG_PRESENTATION`，`type INTERNAL`，有独立的 SurfaceFlinger port 与 layer stack。** 不是「一个 2× 高的逻辑屏切两半」，也不是「厂商私有 API」——找屏用的就是 `DisplayManager.getDisplays(DISPLAY_CATEGORY_PRESENTATION)`。

厂商确实加了东西，但都加在系统层，不在 Display 模型里：`FLAG_PRESENTATION` 标记、secondary home（`SecondaryDisplayLauncher`）、一个常驻的 `DualScreenAssistant` 系统 app、物理「Dual Screen」键、背光/熄屏 sysfs、`screen_focus_lock` 设置、per-app 的「Screen Launch」菜单。

### 3.2 AYN Thor：`displayId 4`

最硬的一份证据是 Tandem 测试目录里的 `dumpsys display` 片段（注释写明「Trimmed `dumpsys display` from Android 13 with two built-in screens in the one power group」）[厂商/社区源码 `ScreenOffTest.kt:136-162`](https://github.com/ZahakJ/tandem)：

```text
Display Devices: size=2
  DisplayDeviceInfo{"Built-in Screen": ... 1920 x 1080, modeId 1, ...
     FLAG_ALLOWED_TO_BE_DEFAULT_DISPLAY, FLAG_ROTATES_WITH_CONTENT, FLAG_SECURE}
  DisplayDeviceInfo{"Built-in Screen 2": ... 1240 x 1080, modeId 2, ...
     FLAG_ROTATES_WITH_CONTENT, FLAG_PRESENTATION}
Logical Displays: size=2
  Display 0: mDisplayId=0, displayGroupId 0
    DisplayInfo{"Built-in Screen", displayId 0, displayGroupId 0, FLAG_SECURE, FLAG_TRUSTED,
      real 1920 x 1080, state ON, type INTERNAL}
  Display 4: mDisplayId=4, displayGroupId 0
    DisplayInfo{"Built-in Screen 2", displayId 4, displayGroupId 0, FLAG_PRESENTATION, FLAG_TRUSTED,
      real 1240 x 1080, state ON, type INTERNAL}
```

两个细节值得记住：副屏与主屏**同一个 `displayGroupId 0`**（同一电源组，一起睡一起醒）；`FLAG_PRESENTATION` 打在 `DisplayDeviceInfo` 与 `DisplayInfo` 两层上。

另一份社区文档补了时序参数：Thor 上屏 TE 实际是 `118.412 Hz`（120 Hz 模式下 DDIC 振荡器跑 `~8.4451 ms`），副屏 `1.0f` 比值正常；副屏覆盖窗口用 `FLAG_LOCAL_FOCUS_MODE` 以「独立管理焦点、不抢主屏游戏焦点」。[厂商/社区源码](https://github.com/stormpanda/better-dual-screen-assistant/blob/main/docs/devices/AYN_THOR.md)

### 3.3 Retroid Pocket Duo：`displayId 2`

Duo 的社区硬件文档给出的矩阵（[厂商/社区源码](https://github.com/stormpanda/better-dual-screen-assistant/blob/main/docs/devices/RETROID_POCKET_DUO.md)）：

| 属性 | 上屏（主） | 下屏（副） |
| --- | --- | --- |
| logical `displayId` | `0`（`Display.DEFAULT_DISPLAY`） | **`2`**（不是 4） |
| 原生扫描方向 | `1080×1920` 竖屏，`ROTATION_90` | `1280×960` 原生横屏，`ROTATION_0` |
| 逻辑分辨率 | `1920×1080`（16:9） | `1280×960`（4:3） |
| `densityDpi` | `369`（2.30625x） | `320`（2.0x） |
| dp 边界 | `sw468dp w833dp h468dp` | `sw480dp w640dp h480dp` |
| SurfaceFlinger port / uniqueId | `146` / `local:4630947039571902866` | `147` / `local:4630946671160541331` |
| layer stack | `0` | `2` |
| 刷新率模式 | `120.00001 Hz` / `60.000004 Hz` | `120.00001 Hz` / `60.000004 Hz` |
| 系统栏 | StatusBar `[0,0][1920,55]` + NavigationBar0（55px） | NavigationBar2 `[0,912][1280,960]`（48px / 24dp）。**2026-12-04 真机实测：水平 insets 是 0，没有左右 69px 手势区**（`overrideNonDecorInsets=[0,0][0,48]`） |
| 触摸设备 | `fts_ts`（event5，视口 INTERNAL） | `fts_ts_sec`（event6，视口 EXTERNAL displayId=2） |

同一份文档里最关键的一句，直接决定「能不能在副屏跑普通 Activity」：

> 「Although `DisplayInfo` on Display `2` reports `FLAG_PRESENTATION`, `WindowManager` organizes a full `DefaultTaskDisplayArea` on `mDisplayId=2 (organized)` (`SecondaryDisplayLauncher` + standard user app tasks), so `IActivityTaskManager.getAllRootTaskInfosOnDisplay(2)` and `moveRootTaskToDisplay(taskId, 2)` work directly.」

即：**Duo 的副屏既是 presentation display（能放 Presentation），又组织了完整的任务区域（能放 Activity）**。两条渲染路径在 Duo 上都成立。

> **2026-12-04 真机只读核查（RP Duo，Android 16 / API 36）补一条反证**：`dumpsys display` 里 display 2 的 `DisplayInfo` 写着 `canHostTasks=false`，而同一块屏上仍在跑厂商副屏桌面 `local.thor.home.mac/local.thor.home.MenuActivity`（t624）。两条证据并存，说明「有完整 task display area」不等于「第三方 app 可以往这块屏起 Activity」——厂商桌面很可能是系统权限下的特殊任务。**所以路线 B 从「都成立」降级为「待验」**：真机上先用 `ActivityManager#isActivityStartAllowedOnDisplay` 预检查，再用 `ActivityOptions.setLaunchDisplayId` 实测。首版押 Presentation 因此更稳。

另外还有两条只在这台机器上成立的数字：`DisplayManager` 亮度区间两屏都是 `[0.0 .. 1.0]`（上屏 `default=0.3976`、`max=1.0`/782.4 nits；下屏 `default=0.5`）；熄屏靠内核背光电源轨 `/sys/class/backlight/panel{0,1}-backlight/bl_power`（`brightness` 上限分别 `8191` / `3445`），配合 `sys.temp.disabled.touch`。固件指纹 `RPDuo_V1.0.0.108_20261018_123919_user`，系统 app `com.retroidpocket.dualscreen.assistant`（`persistent="true"`、`android.uid.system`）。

### 3.4 参数与芯片（本次核实过的部分）

| 项目 | Retroid Pocket Duo | AYN Thor |
| --- | --- | --- |
| 上屏 | 5.5" `1920×1080`（16:9）`120Hz`，官方通稿称 OLED | 6.0" `1920×1080`（367 PPI）OLED，最高 `120Hz` |
| 下屏 | 4.5" `1280×960`（4:3）`120Hz`，触摸 | 3.92" `1240×1080`（419 PPI）OLED |
| 副屏刷新率 | `120Hz`（系统 mode 120.00001/60.000004） | LineageOS wiki 记「max 60 Hz」；社区文档记面板支持 60/120 两种模式 —— **口径冲突，未验证** |
| SoC | `CQ7790S`（Moorechip `sun`），即 Qualcomm Dragonwing `Q-7790` 系列 | `QCS8550`（Dragonwing，代号 `kalama`，8 Gen 2 的 IoT 版） |
| GPU | `Adreno 722`，`/sys/class/kgsl/kgsl-3d0/gpu_model` 报 `Adreno722`，最高 `1.15 GHz`（boost 到 1.26 GHz） | `Adreno 740` |
| CPU | 8 核：`policy0` 3×1.84GHz + `policy3` 4×2.40GHz + `policy7` 1×2.80GHz | 1×3.36 + 4×2.8 + 3×2.0 GHz |
| Android | Android 16（`Baklava`，SDK 36） | Android 13（SDK 33） |
| 内存 | 8GB / 12GB LPDDR5 | 8 / 12 / 16 GB LPDDR5 |

芯片这一层值得单独说清楚，因为中文媒体把 `Q-7790` 写成「骁龙」是错的：

- `Q-7790` 属于高通 **Dragonwing（跃龙）** 产品线，型号写法 `CQ7790M`/`CQ7790S`，是「IoT 版」的 Snapdragon 7 Gen 4；`Adreno 722` 是它的 GPU（1.15 GHz、24 TOPS NPU、4K120 解码、4K60 编码）。[文档原文（CNX Software，2026-01-06）](https://www.cnx-software.com/2026/01/06/qualcomm-dragonwing-q-7790-sbc/)
- 最要紧的一行规格是显示输出：「**Display – 2x MIPI-DSI up to 4K60 / USB-C DP up to 4K60 / HDMI Tx 2.1 up to 4K60**」——两颗 DSI 正好对应 Duo 的两块内建屏，这是「硬件上就是两条独立显示通道」的第一手依据。
- Thor 的 `QCS8550` 同理（`Adreno 740`、8 Gen 2 级别），LineageOS wiki 记 `Released October 2025`、当前 LineageOS `24.0 (Android 17)`、kernel `5.15`。[文档原文](https://wiki.lineageos.org/devices/odin2thor/)

### 3.5 厂商在系统层加了什么（会直接影响 app 的部分）

| 加料 | 表现 | 对 app 的影响 |
| --- | --- | --- |
| secondary home | 副屏有自己的 launcher（Thor：`com.android.launcher3/.secondarydisplay.SecondaryDisplayLauncher`；Duo：`SecondaryDisplayLauncher` + 完整 task display area） | 副屏不是空白画布；你的窗口与 launcher 争同一块屏 |
| `DualScreenAssistant` 系统 app | Duo：`com.retroidpocket.dualscreen.assistant`（`persistent`、`android.uid.system`）；Thor：`com.odin.dualscreen.assistant` | 它常驻、管背光与屏幕模式，可被替换（社区就在做），但不要假设只存在你的 app |
| 物理 Dual Screen 键 | 广播 `action.tcc.button.key.event`，extras `key_action_down` / `key_isLongPress`；长按切下屏电源 | app 可监听这个广播做「切换副屏用途」 |
| per-app「Screen Launch」 | 长按图标选 Auto/Top/Bottom（Retroid 的官方 add-on 文档就是靠改版 Launcher3QuickStep 实现的） | 用户可以把任意 app 直接开到副屏 |
| 背光/熄屏 | `panel{0,1}-backlight/bl_power` + `sys.temp.disabled.touch` + `Settings.System["dual_screen_display_mode"]`（0=双屏、1=只上、2=只下） | 副屏被关掉时，display 可能还在但面板不亮、触摸被禁 |
| focus lock | `screen_focus_lock`、`enable_system_key_focus_lock` | 输入被锁到某块屏，app 无法用常规手段抢回 |
| 副屏音频 | `sys.audio.uids` + `Settings.System["secondary_screen_volume_level"]`，由 `com.rp.gameassistant` 按音频焦点动态写 uid 列表 | 副屏上的播放音量是独立的一档，别假设 `STREAM_MUSIC` 一致 |

（以上均出自两款机型的社区硬件文档与厂商 add-on 仓库：[BSDA](https://github.com/stormpanda/better-dual-screen-assistant)、[Retroid 官方 add-on 仓库](https://github.com/RetroidPocket/Retroid_Dual_Screen_Add-on_Support)，等级 [厂商/社区源码]。）

Retroid 官方 add-on 仓库那句「The RDS Add-on uses portrait natural orientation. To use the RDS Add-on in landscape orientation, you need to add a function to the surfaceflinger」也很说明问题：**副屏方向是在 SurfaceFlinger 层用系统属性 `persist.panel.rds.orientation` 调的**，触摸方向还得单刷一份固件（`RDSTouchUpdater_landscape.exe` / `_portrait.exe`）——显示方向与触摸方向是两件独立的事，这就是 §5.4 那个坑的根源。

### 3.6 其他机器

- **Anbernic RG DS / RG DS Plus**：两块 `4.3" 1024×768` IPS（正好 4× 整数缩放 DS 的 `256×192`）。`RG DS Plus` 是 **Linux**（RK3568、1GB、电容笔、Hall 传感器、180° 铰链），不属于 Android 双屏案例；`RG DS`（2025 款）是 Android（3GB RAM），但它把副屏怎么暴露**没有可核对的一手材料**。[未验证]（参数来源：[notebookcheck 2026-09-10](https://www.notebookcheck.net/)；销售报道：[17173 2026-09-15](http://news.17173.com/)）
- **Retroid Dual Screen Add-on（RDS）**：给 Pocket 5/6 这类单屏机用的 USB-C 外挂副屏（5.5" 1080p）。它在系统里也是一个普通 display，宿主设备要打 SurfaceFlinger 补丁把方向改成横屏。它与 Pocket Duo 的内建双屏**不是同一物**，但暴露机制同源。

> 对 DuoCut 的意义：**不要为某一台机器写死。** 找屏用 `DISPLAY_CATEGORY_PRESENTATION` + 「非 DEFAULT」双重过滤；屏数与 id 都运行时探测；副屏是否可交互要实测（`dumpsys input` 看有没有绑定到该 display 的触摸设备）。

---

## 4. 同一个进程怎么同时往两块屏画

### 4.1 四条路的能力对比

| 方案 | 怎么做 | 同进程共享状态 | 能拿焦点 | 能弹 IME | 限制 |
| --- | --- | --- | --- | --- | --- |
| **A. Presentation** | `Presentation(context, display)` + `setContentView` | 是（同一 Activity 的 ViewModel 直接用） | 否（自己不抢焦点） | 否（默认回主屏） | 会被同屏 activity 遮挡；随宿主 `onStop`；display 移除即 dismiss；同屏只能覆盖 |
| **B. 第二个 Activity** | `ActivityOptions.makeBasic().setLaunchDisplayId(id)`（API 26+） | 是（同进程，Application 级单例可共享） | 是 | 只在 display 策略为 `LOCAL` 时 | 需要允许同 Activity 多实例；会参与任务栈、Recents、`onTopResumedActivityChanged` |
| **C. 一个 Activity + 两个 SurfaceView** | —— | —— | —— | —— | **不可行**：一个 window 只属于一个 display，第二个画面必须另开 window |
| **D. VirtualDisplay 镜像/复制** | `DisplayManager.createVirtualDisplay` + `VIRTUAL_DISPLAY_FLAG_*` | 是 | 视配置 | 否（非系统拥有的虚拟屏不显示 IME） | auto-mirror 需要 `CAPTURE_VIDEO_OUTPUT`；`SECURE` 需要 `CAPTURE_SECURE_VIDEO_OUTPUT`（系统权限，第三方用不了） |
| **E. 直接向物理 display 投 layer** | `SurfaceControl` + 物理 display token | —— | —— | —— | 官方文档说 token 是 framework 侧用 `SurfaceControl#getPhysicalDisplayToken` 查的，相关 API 对第三方是 hidden；[未验证] 普通 app 走不通 |

虚拟屏那一格的依据是 `DisplayManager` 的 flag 文档：[文档原文](https://developer.android.com/reference/android/hardware/display/DisplayManager)。`VIRTUAL_DISPLAY_FLAG_PUBLIC` 的语义是「行为同外接/无线屏，app 可以在上面开窗，系统可以把别的屏镜像过来」；不设它就是 private，只有创建者 uid 与已在该屏上的 activity 能操作。auto-mirror 的前提原话是「Creating an auto-mirroing virtual display requires the `CAPTURE_VIDEO_OUTPUT` or `CAPTURE_SECURE_VIDEO_OUTPUT` permission.」；`VIRTUAL_DISPLAY_FLAG_SECURE` 的原话是「This permission is reserved for use by system components and is not available to third-party applications.」

### 4.2 路线 A：Presentation 里放 Compose

官方没有任何「在 Presentation 里用 Compose」的文档，但可行，Tandem 就是这么做的（`ui/BottomScreen.kt:94-110`）：

- `class BottomScreen(private val activity: ComponentActivity, display: Display) : Presentation(activity, display)`；
- `onCreate` 里 `window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)`（注释 `Never take input focus from the top screen`）；
- `setContentView(ComposeView)`，然后**手动补三个 owner**：`setViewTreeLifecycleOwner(activity)`、`setViewTreeSavedStateRegistryOwner(activity)`、`setViewTreeOnBackPressedDispatcherOwner(activity)`。

这三个 `setViewTree*` 是实际动手时最容易漏的一步：Compose 的 `LocalLifecycleOwner` 依赖 ViewTree owner，Dialog 的窗口树默认没有，不补就会在首个组合阶段崩（或生命周期回调静默不触发）。

反面的经验来自 fushi（Flutter 阅读器，同为 Thor 副屏）：它**明确放弃了 Presentation**，理由是「查词词典要真 Activity 里的 WebView；完整的 popup AppModel 只在自己进程里安全；第二个 engine 里的 WebView 有 Impeller 拆除卡死风险（BUG-2790）」，改成独立进程 `:second_screen` 的 Activity + Messenger relay。[厂商/社区源码 docs/agent/second-screen.md](https://github.com/hajisensai/fushi)

这条经验对 DuoCut 的翻译：**副屏 UI 只要涉及「重状态」（WebView、解码器、大 ViewModel 树），Presentation 会把你绑死在宿主 Activity 的生命周期上；一旦宿主因为配置变化重建，副屏跟着闪。**

### 4.3 路线 B：第二个 Activity

Duo 的副屏有完整 `DefaultTaskDisplayArea`（§3.3），所以这条在 Duo 上是正规路径。要点：

- **manifest 必须允许多实例**：不要 `singleTask`/`singleInstance`（副屏 home 的约束同源，见 §1.5）；官方 Compose 指南也点明「launch mode allows multiple instances → 副屏会得到新实例，两个 activity 同时 resumed」。
- **焦点会跑**：副屏 Activity 拿到焦点时，主屏那个就失去焦点（§2.2）。社区实测：副屏 activity 被覆盖后关掉覆盖它的 app，会收到 `onResume` 与 `onTopResumedActivityChanged(true)`；想主动把焦点还给主 UI 用 `ActivityManager.moveTaskToFront`（需要 `REORDER_TASKS`）。
- **跨屏「移动」任务不是移动，是新建**：neostation 的实测结论是「Mover las tareas de display no sirve. Android crea una segunda MainActivity, con un segundo engine, en vez de mover la existente」。[厂商/社区源码 plans/dual-screen-plan.md](https://github.com/misobadev/neostation-frontend)
- **屏没了要收摊**：Thor 的 Tandem 用 `setLaunchDisplayId(Display.DEFAULT_DISPLAY)` + `finishAndRemoveTask()` 把误留在副屏的 activity 拉回主屏（`ui/ScreenRoles.kt:99-117`）；官方说法是系统会自动把 activity 移到主屏并触发 configuration change（可能导致重建）。

### 4.4 画面怎么送到两个 Surface

`MediaCodec` 的契约很明确：`configure(MediaFormat, Surface, MediaCrypto, int)` 的 `surface` 参数原文是「Specify a surface on which to render the output of this decoder. Pass `null` as `surface` if the codec does not generate raw video output…」，解码结果直接渲染到那**一个** Surface；`releaseOutputBuffer(index, render)` 决定这帧渲不渲；`setOutputSurface(surface)` 可以在运行时换输出面。[文档原文](https://developer.android.com/reference/android/media/MediaCodec#configure(android.media.MediaFormat,%20android.media.Surface,%20android.media.MediaCrypto,%20int))

于是「两块屏同时显示同一段视频」只有三条实际可行的路：

| 做法 | 代价 | 备注 |
| --- | --- | --- |
| 两个解码器，各绑一个 SurfaceView | 两倍解码实例；`CQ7790S`/`QCS8550` 的硬解并发数**未验证**，1080p×2 可能掉到软解或直接失败 | 最省事，最危险 |
| 一个解码器 + 一次 GL 拷贝（SurfaceTexture → 两个窗口各画一遍） | 多一次取样与合成；需要 `EGLContext` 在同一线程依次 `makeCurrent` 到两个 `EGLSurface` | 画质可控，CPU/GPU 开销小 |
| 主屏真解码，副屏用低频代理（缩略序列/低码率版） | 副屏拿不到逐帧精确画面 | 适合「副屏只做监视器」的剪辑场景 |

> 剪辑软件的常见形态其实落在第三行：上屏是精确预览，下屏是工具/波形/时间线缩略。先把「副屏需要多精确」定下来，再决定要不要第二个解码器。

### 4.5 vsync 与帧同步：官方一句话就否掉了「每屏独立时钟」

官方 [Display support](https://source.android.com/docs/core/display/multi_display/displays) 的原话：

> 「Note. **Per-display VSYNC is not supported.** All displays are driven by the VSYNC signal of the primary internal display.」

这条把跨屏同步问题简化成「一个时钟源」，但也带来两个真实的坑：

1. **副屏刷新率与主屏不一致时，帧会被重复或丢弃**。Thor 上屏 TE 实测 `118.412 Hz`（不是标称 120）、社区记副屏可跑 60/120 两种模式；Duo 两屏都是 `120.00001/60.000004 Hz` 的 mode。副屏跑 60Hz、主屏跑 120Hz 时，同一份内容在副屏上会显示两帧——**计时要按主屏 vsync 的帧数算，不要按副屏刷新率换算**。
2. **两个 window 的 buffer 同一 vsync 提交，不保证同一 vsync 上屏**。两窗口各有独立的 `Surface`/transaction，SurfaceFlinger 按 display 合成；帧对齐要靠自己在一个 vsync 回调里同时 `setFrameRate`/提交两边的 buffer，不能指望系统帮你配对。

Choreographer 的粒度是「线程」而不是「display」：同进程两个 window 如果在同一个 UI 线程绘制，一次 frame callback 就能同时更新两边；分线程就各自排队。[推断]（官方文档没写 per-display Choreographer，AOSP 的 `Choreographer` 是 `ThreadLocal` 单例，这点我在 `Choreographer.java` 里**没有逐行核对**，标未验证。）

---

## 5. 已知的坑清单

| # | 坑 | 表现 | 依据 | 规避 |
| --- | --- | --- | --- | --- |
| 5.1 | 副屏拿不到 IME | **实测：干脆不出现**——副屏 EditText 聚焦并 `showSoftInput` 后，副屏与主屏 IME 都 `visible=false`，系统 `mInputShown=false`；`imeInputTarget` 指向副屏窗口但没输入法响应 | IME 策略默认 `DISPLAY_IME_POLICY_FALLBACK_DISPLAY`，实际连 fallback 都没落到主屏（§5.1 详解 + 2026-12-04 实测） | 副屏不要放需要系统键盘的输入；自己画键盘，或把输入搬到主屏 |
| 5.2 | Presentation 生命周期 | 宿主 `onStop` 副屏黑掉；屏被移除直接 dismiss；厂商切屏模式下不可见 | `Presentation.java:263-352`；官方 occlude 规则 | 用 `hide()`/`show()` 而不是 `dismiss()`；在 `onStart/onStop` 里 park/unpark |
| 5.3 | 旋转与分辨率/密度差异 | 上屏竖屏扫描 + `ROTATION_90`，下屏原生横屏；`369 dpi` vs `320 dpi`；dp 尺寸 833×468 vs 640×480 | [厂商/社区源码] §3.3 | 全部用 dp，别用 px；不要假设两屏 dp 尺寸相同；布局按「屏角色」而不是「屏尺寸」写 |
| 5.4 | 触摸坐标/方向错位 | 触摸点偏转 90° 或偏移；副屏熄屏后触摸全丢 | 端口绑定 + 触摸固件方向独立于显示方向（Retroid add-on 要单刷触摸固件）；`sys.temp.disabled.touch` 会关掉触摸 | 触摸坐标一律用窗口本地坐标（系统已归一）；只在「整窗铺满该 display」的前提下按全屏比例映射；监听触摸是否被禁 |
| 5.5 | insets 吃掉高度 | **对 `Presentation` 不成立**：2026-12-04 实测窗口 `fill 1280×960`、insets 全零；`1280×912` 是厂商副屏桌面 task 的 `overrideNonDecorFrame` | 那条 48px 属于 launcher 的 task 窗口，不是任意副屏窗口 | 画布按 1280×960 全幅设计；仍建议运行时读 insets 而不是写死 |
| 5.6 | MediaCodec 输出面 | 两个窗口想显示同一解码帧，第二个窗口是黑的 | 一个 codec 只接受一个 output Surface | 两解码器 / GL 拷贝 / 副屏用代理帧（§4.4） |
| 5.7 | 截屏与录屏 | `screencap` 只拿到主屏；`screencap -d` 报错或截到黑图 | 社区实测「只能截 display 0」；`screencap -d` 要 64 位 SurfaceFlinger physical id（从 `uniqueId` 去掉 `local:` 前缀拿到） | 要输出画面就自己 GL readback；不要依赖系统截屏做「导出预览截图」 |
| 5.8 | 两窗口同时刷新的性能 | 副屏掉帧、主屏跟着卡 | 像素量：`1920×1080 + 1280×960 ≈ 3.3M px`，120Hz 下约 `396M px/s`；按 RGBA8888 估算约 `12.6 MB/帧`、`~1.5 GB/s` 带宽（[推断]，未实测） | 副屏限帧（30/60）、静态区域 `SurfaceView` 不重绘、两窗口共用一次合成结果 |
| 5.9 | 熄屏后点不亮 | app 自己关过背光（`bl_power=1`）后崩溃/被杀，之后 `DisplayManager.setBrightness` 无法点亮点不亮 | 社区文档把它列为「critical hardware invariant」，靠 root 助手的 watchdog 恢复 | **不要让 app 直接写 `bl_power`**；要用厂商 `dual_screen_display_mode` 设置而不是裸 sysfs |
| 5.10 | 副屏被「关掉」但 display 还在 | 窗口仍收到 `onResume`，用户看不到、也点不到 | 厂商的 `dual_screen_display_mode`（0/1/2）+ `bl_power` + `sys.temp.disabled.touch` | 读这个设置（`Settings.System` 可读）决定副屏 UI 是否进入省电/暂停态；`WRITE_SETTINGS` 才能改 |
| 5.11 | 焦点被抢 | 副屏一交互，主屏的游戏/预览就丢了手柄输入 | 默认只有一个聚焦 display（§2.2） | 副屏交互控件尽量非焦点式；必要时用厂商 `screen_focus_lock`（需要系统权限）或 `moveTaskToFront` 抢回 |
| 5.12 | 副屏上的 activity 被系统覆盖 | 副屏 activity 突然 `onPause`，因为 `DualScreenAssistant` 或 secondary launcher 盖上来 | 副屏有自己的 launcher 与常驻系统 app | 把「被覆盖」当正常事件处理，恢复时重建 View 而不是假设一直在前台 |

### 5.1 IME 为什么不在副屏：三层证据

**第一层，官方文档**（[Input method editor support](https://source.android.com/docs/core/display/multi_display/ime-support)）：

> 「In terms of which display shows the software keyboard of the Input Method Editor (IME), there are different modes. The software keyboard is shown on the: Same display on which the focused app appears. Default display while the focused app is running on a non-default display. No display at all. The system determines which mode to use based on the settings of the display on which the focused app appears.」

同页还有：「The system uses a single IME, but can shift between displays to follow user focus.」「If display B supports showing the IME and is allowed to show it, then B is used. Otherwise, the primary device display is selected.」「The system won't show an IME on virtual displays that aren't owned by the system.」以及实现符号 `DisplayContent#mInputMethodWindow`、`DisplayContent#mInputMethodTarget`。

**第二层，AOSP 源码**（`InputMethodManagerService.java`）——「允许不允许」是这个函数决定的：

```java
static int computeImeDisplayIdForTarget(int displayId, @NonNull ImeDisplayValidator checker) {
    if (displayId == DEFAULT_DISPLAY || displayId == INVALID_DISPLAY) return FALLBACK_DISPLAY_ID;
    final int result = checker.getDisplayImePolicy(displayId);
    if (result == DISPLAY_IME_POLICY_LOCAL) return displayId;
    else if (result == DISPLAY_IME_POLICY_HIDE) return INVALID_DISPLAY;
    return FALLBACK_DISPLAY_ID;
}
```

`FALLBACK_DISPLAY_ID = DEFAULT_DISPLAY`（`:579`）；常量在 `WindowManager.java`：`DISPLAY_IME_POLICY_LOCAL = 0`（`:702`）、`DISPLAY_IME_POLICY_FALLBACK_DISPLAY = 1`（`:713`）、`DISPLAY_IME_POLICY_HIDE = 2`（`:726`）；默认实现 `default int getDisplayImePolicy(int displayId) { return DISPLAY_IME_POLICY_FALLBACK_DISPLAY; }`（`:1815-1818`），而 `setDisplayImePolicy` / `getDisplayImePolicy` 都是 `@hide @TestApi`（`:1804-1806`）。[源码](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/inputmethod/InputMethodManagerService.java)

**结论：第三方 app 没有任何公开 API 能把副屏的 IME 策略设成 `LOCAL`。** 副屏要弹系统键盘，只能依赖厂商在 ROM 里预设（Thor 社区记录里有 `ime_show_on_second` 这一项，说明 AYN 做过；Duo 上**未验证**）。

**第三层，行为细节**：焦点从 display A 换到 B 时，如果最终选中的（回落的）不是 A，`InputMethodService` 会被销毁重建——原话是「If the selected display is not from display A, then the connection is re-established. `InputMethodService` is destroyed and then created again.」所以即便厂商把 IME 放到副屏，你在两屏之间来回点输入框，会看到键盘闪一下。

> DuoCut 的决策因此很简单：**双屏 UI 里不要设计「副屏输入文字」的主流程。** 字幕/命名/搜索这类输入放主屏，副屏只做「点选、拖动、播放控制」——这些不需要 IME，也就能完全绕开这一层。

---

## 6. 对 DuoCut 的工程结论

### 6.1 屏幕角色怎么分

| 屏 | 物理与逻辑参数 | 建议职责 |
| --- | --- | --- |
| 上屏（Duo `displayId 0`） | `1920×1080` 16:9、`369 dpi`、`833×468 dp` | 主编辑区 + 精确预览。这是用户抬头看的那块，一切「要看清楚帧」的东西放这里 |
| 下屏（Duo `displayId 2`） | `1280×960` 4:3、`320 dpi`、`640×480 dp` | 工具条 / 时间线 / 素材箱 / 播放控制。4:3 比 16:9 更方，横向空间反而更紧（`640dp` vs `833dp`），别指望它放得下主屏那套横向工具栏 |

### 6.2 选型：一条判据就够

**副屏 UI 需不需要系统键盘或独立生命周期？**

- 都不需要 → **路线 A（Presentation）**。理由：同进程、同一个 ViewModel、不用管任务栈；触摸能收到（Tandem 在 Thor 上 override `dispatchTouchEvent` 证明过）；`hide()/show()` 就能随宿主前后台。
- 需要任何一个 → **路线 B（第二个 Activity）**。Duo 的副屏有完整 task display area，这是正规路径；manifest 允许多实例，共享 Application 级单例，接受「两个 activity 同时 resumed」。**注意**：2026-12-04 真机 `DisplayInfo` 的 `canHostTasks=false` 让这条路存疑（见 §3.3 的注），真机上先 `isActivityStartAllowedOnDisplay` 探一次再决定。

对照到剪辑软件的具体面板：

| 副屏内容 | 推荐 | 理由 |
| --- | --- | --- |
| 预览监视器、波形、直方图 | A | 纯输出，不需要焦点 |
| 时间线拖动、裁切入点、拖拽转场 | A（够用）或 B（更稳） | 触摸可收，但拖动时不要抢焦点；若要做精细拖拽 + 撤消栈，B 的独立生命周期更省心 |
| 字幕/重命名/搜索输入 | 不要放副屏 | 实测副屏请求键盘后两屏都不弹（§5.1），且 `setDisplayImePolicy` 是 hidden；只能主屏承载输入框或自绘键盘 |
| 需要常驻、关掉主屏也要活着的东西 | B | Presentation 会随宿主 `onStop` |

### 6.3 必须写进架构的六条约束

1. **屏是运行时发现的。** `getDisplays(DISPLAY_CATEGORY_PRESENTATION)` 过滤掉 `DEFAULT_DISPLAY`；不要认 `displayId == 2`。启动、`onStart`、`onConfigurationChanged` 都要重新探测（官方 Compose 指南专门说「不要缓存 Display 对象」）。
2. **没有副屏就是一条正常路径。** 同一个 Activity 要能在「只有上屏」时退化成单屏布局；屏消失时把副屏 activity 拉回主屏并 `finishAndRemoveTask()`（Tandem 的做法）。
3. **文本输入只在主屏。** 副屏控件用「点选/拖动/长按」表达，不做 `EditText`。
4. **计时按主屏 vsync。** per-display VSYNC 不存在；副屏 60Hz 时同一帧显示两次属正常现象，播放时钟不能绑副屏刷新率。
5. **画面按需给副屏。** 一个 `MediaCodec` 只能渲染到一个 `Surface`（§4.4）；副屏要的是「够用的信息」，不是第二份全质量解码。
6. **不碰厂商私有硬件。** 不写 `/sys/class/backlight/*/bl_power`（写坏了 `setBrightness` 救不回来）、不写 `screen_focus_lock`、不依赖 `sys.audio.uids`。要感知「副屏是否点亮」，读 `Settings.System["dual_screen_display_mode"]` 即可。

### 6.4 先在哪验证

真机之前，AVD 就能把 90% 的显示逻辑跑通：模拟器 Extended controls → Displays 可以加第二块 display。社区项目也是这么测的（neostation 的 dual-screen 计划里明确写了这条路）。真机上再补三件事：触摸是否绑到副屏、副屏亮不亮、IME 在哪块屏。

---

## 7. 未验证清单（以及怎么验）

按「影响决策的程度」排序，全部是只读命令，在 Duo / Thor 上直接 `adb shell` 跑。

| # | 未验证的事 | 为什么不确定 |
| --- | --- | --- |
| 1 | Duo 两块屏到底是不是 AMOLED | 媒体通稿写「两块 120Hz OLED/AMOLED」，社区硬件文档却记录了两套背光节点（`panel0-backlight` 上限 8191、`panel1-backlight` 上限 3445）与 `bl_power`，这更像带背光的 LCD |
| 2 | Duo 上系统键盘能否落副屏 | 官方默认策略是 `FALLBACK`，改成 `LOCAL` 要厂商在 ROM 里设；Thor 有 `ime_show_on_second` 的记录，Duo 没有对应证据 |
| 3 | 「副屏起 Activity 必须 `FLAG_ACTIVITY_NEW_TASK`」是否真成立 | 官方 launch policy 页没这条，`ActivityStarter` 里也没找到对应检查；社区说法来自实践 |
| 4 | Thor 副屏是 60Hz 还是 120Hz | LineageOS wiki 写「max 60 Hz」，社区硬件文档写面板支持 60/120 两种 mode，两者冲突 |
| 5 | Duo 两屏的 `displayGroupId` 是否相同 | Thor 的 dumpsys 片段显示两屏同组（`displayGroupId 0`），Duo 没有对应片段 |
| 6 | 两路 1080p 硬解能不能同时开 | 解码器并发数由 SoC/HAL 决定，`CQ7790S` 没有公开数据 |
| 7 | 两个 window 是否真能对齐到同一个 vsync | 官方只说「per-display VSYNC 不支持」，没说两个 window 的提交怎么配对 |
| 8 | Anbernic RG DS（Android 版）怎么暴露副屏 | 只有参数报道，没有 dumpsys 级别的材料 |

对应的验证命令：

1. **两屏面板类型与模式**：`adb shell dumpsys display`，看每个 `DisplayDeviceInfo` 的 `supportedColorModes` / `colorMode` / HDR 字段；`adb shell dumpsys SurfaceFlinger --display-id` 看 `pnpId` 与 `displayName`；`adb shell ls /sys/class/backlight/` 看有没有背光节点。
2. **IME 落在哪块屏**：在 `displayId 2` 上放一个 `EditText` 并点它，然后 `adb shell dumpsys input_method` 看当前 IME 绑定的 display；`adb shell dumpsys window displays` 里能读到各屏的 IME 策略。
3. **launchMode 与 task 归属**：同一 Activity 用 `setLaunchDisplayId(2)` 起两次，分别试 `standard` / `singleTop` / `singleTask`，`adb shell dumpsys activity activities` 对比实例数与 task。
4. **副屏刷新率**：`adb shell dumpsys display`，看该 Display 的 `modeId`、`supportedModes`、`renderFrameRate`。
5. **displayGroupId**：`adb shell dumpsys display`，在 DisplayInfo 里找 `displayGroupId`。
6. **硬解并发**：`adb shell dumpsys media.player` 或 `MediaCodecList` 里数 `video/avc` 解码器实例；最直接是开两个 `MediaCodec` 试。
7. **两个 window 的帧对齐**：抓 [Winscope](https://source.android.com/docs/core/graphics/winscope) trace，比较两个 layer 的 latch 时间戳。
8. **Anbernic**：同 1、5 的命令，或等社区出硬件文档。

---

## 8. 来源与版权说明

### 8.1 一手来源（官方文档与 AOSP 源码）

| 主题 | 链接 |
| --- | --- |
| 多显示器模型、稳定 display id、per-display VSYNC、per-display focus | https://source.android.com/docs/core/display/multi_display/displays |
| 输入端口绑定与 input routing | https://source.android.com/docs/core/display/multi_display/input-routing |
| IME 在多 display 上的策略与实现 | https://source.android.com/docs/core/display/multi_display/ime-support |
| Activity 跨 display 启动策略与安全限制 | https://source.android.com/docs/core/display/multi_display/activity-launch |
| Presentation 参考页 | https://developer.android.com/reference/android/app/Presentation |
| Display 的 flag 语义 | https://developer.android.com/reference/android/view/Display |
| DisplayManager 与虚拟屏 flag | https://developer.android.com/reference/android/hardware/display/DisplayManager |
| ActivityOptions.setLaunchDisplayId | https://developer.android.com/reference/android/app/ActivityOptions |
| ActivityManager.isActivityStartAllowedOnDisplay | https://developer.android.com/reference/android/app/ActivityManager |
| MediaCodec（configure 的 surface 参数、setOutputSurface） | https://developer.android.com/reference/android/media/MediaCodec |
| 接显示器 / desktop windowing 的官方指南 | https://developer.android.com/develop/ui/compose/layouts/adaptive/support-connected-displays |
| connected display 正式可用（官方博客，2026-03-03） | https://developer.android.com/blog/posts/android-devices-extend-seamlessly-to-connected-displays |
| AOSP 源码（Presentation / Display / DisplayManager / WindowManager / WindowManagerService / DisplayContent / RootWindowContainer / InputMethodManagerService） | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/ |

AOSP 代码按 Apache-2.0 引用，官方文档按 CC-BY 4.0 引用；本文只摘结论与原话，不复制实现片段。

### 8.2 设备侧证据（厂商仓库与社区工程文档）

| 材料 | 用途 | 链接 |
| --- | --- | --- |
| Retroid 官方 Dual Screen Add-on 仓库 | 外挂副屏的方向（SurfaceFlinger 属性）、多 display launcher、触摸固件 | https://github.com/RetroidPocket/Retroid_Dual_Screen_Add-on_Support |
| Better Dual Screen Assistant | Duo / Thor 的 displayId、dpi、port、layer stack、背光、触摸设备、focus lock | https://github.com/stormpanda/better-dual-screen-assistant |
| ZahakJ/tandem | Thor 上的 Presentation 实现、dumpsys fixture、副屏 home 与 park 策略 | https://github.com/ZahakJ/tandem |
| hajisensai/fushi | 放弃 Presentation 的理由、独立进程副屏、手柄转发 | https://github.com/hajisensai/fushi |
| misobadev/neostation-frontend | 副屏用独立 Activity 的实测结论、焦点处理 | https://github.com/misobadev/neostation-frontend |
| LineageOS wiki（odin2thor） | Thor 的 SoC、屏幕、PPI、刷新率 | https://wiki.lineageos.org/devices/odin2thor/ |
| CNX Software（Q-7790 规格） | 2x MIPI-DSI up to 4K60、Adreno 722、24 TOPS | https://www.cnx-software.com/2026/01/06/qualcomm-dragonwing-q-7790-sbc/ |

社区仓库的许可证以各自仓库为准（Tandem 标 GPL-3.0，其余未逐一核对）；本文只做事实引用与转述，未复制其代码。

### 8.3 关于「没有真机」这件事

这份笔记的设备侧结论全部来自别人的源码、文档与 dumpsys 片段，本调研没有接触真机。标 [厂商/社区源码] 的条目都能用 §7 的命令复核；标 [未验证] 的条目请不要当结论用。AOSP 与官方文档部分（§1、§2、§4.5、§5.1）是当日抓取的原文，可以逐句核对。

相关笔记：[Android 多轨剪辑技术栈事实核查](./duocut-安卓剪辑技术栈.md) 管渲染与编解码，本篇只管「两块屏怎么显示、输入怎么进来」。

