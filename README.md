# 机况 · Device Pulse

## 自动构建与发布

仓库已配置 GitHub Actions 工作流 [Android CI and Release](.github/workflows/android.yml)：

- 推送到 `main` 或提交 Pull Request：自动执行 `:app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleDebug`，并上传 Debug APK 构建产物。
- 推送形如 `v1.0.31` 的版本标签：先完成上述验证，再从该标签对应的仓库源码执行签名 Release 构建、APK 签名验证、SHA-256 生成，并创建 GitHub Release。
- 发布工作流会检查 Git 标签版本与 `app/build.gradle.kts` 中的 `versionName` 是否一致；缺少签名密钥或签名验证失败时不会发布。
- Release 需要在仓库 Settings → Secrets and variables → Actions 中配置以下 Actions secrets：`DEVICEPULSE_KEYSTORE_BASE64`（JKS/keystore 文件的 Base64 内容）、`DEVICEPULSE_KEYSTORE_PASSWORD`、`DEVICEPULSE_KEY_ALIAS`、`DEVICEPULSE_KEY_PASSWORD`。密钥库及密码不得提交到仓库。
- 每个发布包附带 APK、SHA-256 校验文件和构建来源信息（标签、提交 SHA、Actions run ID）。这使 APK 可以追溯到确切源码提交；它不替代设备真机验收。

发布新版本前，先更新 `versionName` / `versionCode` 并合并通过 CI 的变更，再创建与 `versionName` 完全一致的标签，例如 `v1.0.31`。

一款面向 **Android 17（API 37）** 的原生系统状态监控 App。主体界面与采集层使用纯 Java + Android 框架 API 实现，不依赖 AndroidX、Compose、Kotlin；仅引入 Rikka 的 **Shizuku API 13.1.5** 作为可选的系统级增强读取通道（未安装 / 未授权 Shizuku 时自动降级，不影响基础功能）。发布 APK 约 **750 KB**，所有数据仅在本机展示。

- **应用名称**：机况
- **英文副标**：DEVICE PULSE
- **包名**：`com.devpulse.monitor`
- **版本**：`1.0.31`（versionCode 34）
- **更新日志**：见 [CHANGELOG.md](CHANGELOG.md)
- **适配**：`minSdk 26`（Android 8.0+），`targetSdk 37`，`compileSdk 37.2`（Android 17 QPR2）
- **设计**：深色科技风、全屏渐变光晕背景、环形仪表、趋势面积图与核心网格；宽屏自动切换四列布局

### 本地 Release 签名配置

在项目根目录创建未纳入版本控制的 `keystore.properties`，内容如下（路径相对项目根目录）：

```properties
storeFile=keystore/your-release-key.jks
storePassword=替换为你的仓库密码
keyAlias=替换为你的别名
keyPassword=替换为你的密钥密码
```

也可使用 `DEVICEPULSE_STORE_FILE`、`DEVICEPULSE_STORE_PASSWORD`、`DEVICEPULSE_KEY_ALIAS`、`DEVICEPULSE_KEY_PASSWORD` 环境变量。不要把密钥库或密码提交到 Git。未配置时可以构建并安装 Debug 版本；请求 `assembleRelease` / `bundleRelease` 时若签名配置缺失或密钥库路径无效，构建会直接失败，不会静默生成未签名 Release。
## 界面预览（非真机截图）

> 以下两张图片是**界面设计预览**：按 Android 17 模拟器中的真实运行数值（内存 42%、存储 7%、电量 100% 等）用 HTML/CSS 还原的视觉效果，**不是设备截图**。本机是没有 KVM 硬件加速的云主机，Android 17 模拟器只能以 TCG 软件模拟运行，客户机帧缓冲未能输出画面（系统时钟等内置应用同样黑屏），因此未能取得真实屏幕截图；应用的安装、启动、数据采集与交互已通过 UIAutomator 节点树与日志单独验证，见下文「验证记录」。

![首页预览（非真机截图）](previews/01-首页预览（非真机截图）.png)

![下半部分预览（非真机截图）](previews/02-下半部分预览（非真机截图）.png)

## 功能一览

| 模块 | 展示内容 | 数据来源 |
| --- | --- | --- |
| CPU | 总占用环形仪表、60 点负载趋势、平均/最高频率、核心数 | `/proc/stat` 差值；受限时用 `/proc/loadavg` 估算并标注「估算」；频率读 `/sys/devices/system/cpu/cpu*/cpufreq/*`，回退 `/proc/cpuinfo` |
| CPU 核心 | 每个核心的编号、当前频率、占用条、离线/受限状态 | `/proc/stat` 逐核行、`cpufreq` 节点 |
| GPU | 占用率、频率、Renderer、温度或限制提示、趋势线 | 高通 KGSL、MediaTek GED、Mali 与通用 `devfreq` 的 sysfs 节点（Shizuku 授权后由 UserService 或 Shell 兼容通道以 Shell/Root 身份只读读取）；独立 `:gpuprobe` 进程用 EGL14/GLES20 查询 Renderer 并缓存 |
| 温度 | SoC / CPU 与 GPU 温度 | `/sys/class/thermal/thermal_zone*`（按 type 归类）、`hwmon` 与厂商 GPU 温度节点；Shizuku 授权后优先由特权进程读取 |
| Shizuku 增强 | 连接状态（Shell / Root、UserService / Shell 兼容读取）、自动授权申请与重连 | 优先 Shizuku API 13.1.5 `UserService`（AIDL：`IPrivilegedReader`）；不可用时自动改为 Shizuku `newProcess` 常驻 Shell 只读采集 |
| 屏幕帧率 | 实时渲染帧率（fps）、屏幕刷新率（Hz）、卡顿帧数；约 2 秒更新 | `dumpsys SurfaceFlinger --timestats`（Shizuku UserService 或 Shell 兼容通道后台采样）；刷新率主进程用 `DisplayManager` / `Display.Mode` 兜底 |
| 悬浮窗 | 胶囊实时显示 CPU / GPU / 内存 / 温度 / 电量 / 帧率简写（如 `120fps`），可拖动、可锁定位置 | `MonitorService` 统一提供快照；`OverlayService` 使用 `TYPE_APPLICATION_OVERLAY` + 自绘 `OverlayView` 显示（悬浮窗开启时确保后台监测服务运行） |
| 内存 | 已用/总量/可用、虚拟内存已用/总量（Shizuku 增强）、占用百分比与进度条 | `ActivityManager.MemoryInfo`；Shizuku 读取 `/proc/meminfo` 的 `SwapTotal` / `SwapFree`（无权限显示 `--`） |
| 存储 | 已用/总量/剩余、占用百分比与进度条 | `StatFs`（应用数据分区） |
| 电池 | 电量、状态、温度、电压、健康度、技术类型、充放电功率 | `BatteryManager` 与动态注册的粘性电池广播 |
| 网络 | 下载/上传实时速率、传输类型、接口与 IP、下载趋势图 | `TrafficStats` 差值、`ConnectivityManager` |
| 设备档案 | 型号、系统版本、芯片平台、屏幕分辨率/刷新率、电池健康、运行时间、内核/ABI | `Build`、`Display`、`ActivityManager`、`BatteryManager` 等 |

### 交互

- **实时采样**：打开页面即开始，默认每 1 秒刷新；切到后台自动停止，回到前台自动恢复。
- **暂停 / 继续**：顶部按钮可冻结全部读数与趋势图，旋转屏幕后仍保持暂停状态。
- **刷新间隔**：一键在 1 秒 / 2 秒 / 5 秒间循环，趋势图窗口同步切换为近 60 秒 / 近 2 分钟 / 近 5 分钟；间隔选择会保存在本机 SharedPreferences。
- **数据诚实性**：GPU 占用/频率/温度、SoC 温度等受厂商内核限制的读数，读不到就显示 `--` 或「占用率受系统限制」，绝不伪造或填零。
- **Shizuku 授权**：点顶部「Shizuku 增强」卡片 → 在 Shizuku App 弹窗中允许「机况」；已授权时打开 App 自动连接。若要撤销，可在 Shizuku App 的「授权应用」中关闭，或直接在系统设置中停用 Shizuku。
- **悬浮窗**：点顶部「开启悬浮窗」卡片 → 授权「显示在其他应用上层」→ 自动出现胶囊；拖动主体调整位置，点右侧锁图标锁定/解锁，点胶囊主体返回 App；再次点顶部卡片可关闭悬浮窗；通知栏「停止监测」会同时停止后台监测并关闭悬浮窗。

## 安装

已签名 APK 发布在 [GitHub Releases](https://github.com/A666721/DevicePulse/releases)，最新正式发布以 Releases 页面为准（当前已发布 `v1.0.29`，仓库源码版本为 `1.0.31`）。

1. 从 Releases 下载 APK 与 SHA-256/构建来源信息，传到手机后点击安装并允许「安装未知应用」；或连接电脑后执行：
   ```bash
   adb install -r DevicePulse-v1.0.29.apk
   ```
   同一发布证书签名的版本可直接覆盖升级；若系统提示签名冲突，请先卸载旧版再安装（卸载会清除应用本地设置）。
2. 首次打开无需登录、无需授予任何权限，即可看到基础实时状态；要解锁被系统限制的 CPU / GPU 读数，请先启动 Shizuku，再在 App 内点按「Shizuku 增强」完成授权。
3. 悬浮窗为可选功能，首次开启时按系统提示允许「显示在其他应用上层」。

> 说明：`minSdk 26` 意味着 Android 8.0 及以上均可安装；`targetSdk 37` 表示按 Android 17 的行为规范适配，在 Android 17 设备上无需开启兼容模式。

## 权限与隐私

- 清单声明的权限：
  - `android.permission.ACCESS_NETWORK_STATE`：普通权限，用于读取网络类型、连接状态与接口 IP。
  - `android.permission.SYSTEM_ALERT_WINDOW`：特殊权限，仅在你主动开启悬浮窗并授权后用于显示置顶胶囊。
  - `android.permission.FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE`：后台持续监测的前台服务，使监测与悬浮窗在切到桌面或游戏时继续运行并显示常驻通知。
  - `android.permission.POST_NOTIFICATIONS`：Android 13+ 通知权限；拒绝时后台监测仍可运行，但常驻通知可能不显示。
  - `android.permission.RECEIVE_BOOT_COMPLETED`：开机自启动；仅当用户开启「开机自动启动」与后台监测时，系统重启后尝试恢复监测服务。
  - `android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`：用于引导用户将应用加入电池优化白名单；是否授权由用户主动确认。
  - `moe.shizuku.manager.permission.API_V23`：Shizuku 生态的标准权限声明；仅当你授权后，Shizuku 才会把 Binder 交给本应用启动 UserService。
- **没有** `INTERNET` 权限，也没有定位、存储、相机、电话、使用情况访问等权限；应用无法联网，也不含广告 SDK 或统计 SDK。
- Shizuku 增强完全可选：不安装 Shizuku、不授权、卸载 Shizuku 都不会影响基础监控和悬浮窗；采样数据不上传网络。UserService 主要以只读方式读取 `/proc` 与 `/sys`；Shell 兼容通道除读取系统数据外，会在 `/data/local/tmp/` 下写入应用专属 `.devpulse_monitor_*` 心跳、PID、缓存和诊断临时文件，并在 Shell 中使用 `umask 077` 限制文件权限。停止守护时清理 PID、心跳及中间文件，缓存和诊断记录可能保留供短期恢复/排查使用。FPS 采样在 Shell 通道会启用 TimeStats 并在守护退出时关闭，Java 通道只读 TimeStats、不改变其全局开关。
- 本机持久化的偏好仅包括：刷新间隔、悬浮窗位置与锁定状态，以及 Renderer 名称缓存；没有账号、没有云端，常规采集结果在运行时内存中处理并显示；Shizuku Shell 兼容通道另会在 `/data/local/tmp/` 写入应用专属缓存、心跳、PID 和诊断临时文件，部分缓存/诊断文件可能在守护停止后短暂保留。
- `android:allowBackup="false"`，应用数据不参与系统备份。

## 关于部分读数显示 `--`

Android 没有统一的公开 API 来读取 GPU 占用率、GPU 频率、GPU 温度或 SoC 温度，各厂商的实现差异很大：

- **GPU 占用率/频率**：应用会依次尝试高通 KGSL（`/sys/class/kgsl/kgsl-3d0/*`）、MediaTek（`/proc/mali`、`/sys/kernel/debug` 等）、Mali 与通用 `devfreq` 节点；只有节点存在且可读时才会显示数值。
- **GPU 温度 / SoC 温度**：扫描 `/sys/class/thermal/thermal_zone*` 并按 type 归类。Android 10 以后不少机型把温度节点限制为系统应用可读，此时界面显示 `--`。
- **CPU 占用率**：Android 8 起对第三方应用收紧了 `/proc/stat`，部分机型仍可读取；读不到时应用会回退为 `/proc/loadavg` 的负载估算，并在界面明确标注「估算」。
- **网络速率**：基于 `TrafficStats` 的字节计数差值，首次采样需要等待一个采样周期才有速率。

这些限制是系统与厂商行为，不是应用故障；换用开放节点的设备或系统版本即可看到更完整的数据。

### 用 Shizuku 增强解锁（v1.0.3）

- 在手机上安装并启动 **Shizuku**（支持无线调试 / ADB / Root 启动方式，或已刷入 Sui 模块）。
- 打开「机况」，顶部「Shizuku 增强」卡片会显示当前状态；点按后按提示在 Shizuku 中授权。
- 授权成功后卡片变为绿色「Shizuku · 已启用」，约 1–2 秒内 CPU 负载、SoC 温度、CPU 频率会自动补全（UserService 不可用时自动走「Shell 兼容读取 · 已连接」）；悬浮窗也会同步显示这些数值。
- 高通（KGSL）、联发科（GED / `/sys/kernel/gpu`）、玄戒等 Mali 设备（devfreq / Mali 节点）走同一套通用探测；若某台设备的内核即使对 Shell/Root 也不暴露 GPU 占用节点（例如 K80 Ultra 的 GPU 占用率 / 频率节点），界面会明确提示「占用率受限」，并继续显示可读的 GPU 温度，不会伪造数值。

## 构建工程

### 环境

- JDK 17（Temurin 17 即可）
- Android SDK：Platform `android-37.2`（Android 17 QPR2）、Build-Tools `37.0.0`、Platform-Tools
- Gradle Wrapper 9.9.4（仓库内已包含 `gradlew` 与 wrapper jar）
- Android Gradle Plugin 9.5.3（通过 Google Maven 自动解析）

### 命令

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/Android/Sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"

# 运行 Lint 并构建发布版 APK
./gradlew --no-daemon :app:lintDebug :app:assembleRelease

# 产物
# app/build/outputs/apk/release/app-release.apk
```

- `lintDebug` 当前为 0 error；其余为非阻断 warning（Canvas 绘制期分配、`setText` 国际化提示、`allowBackup` 提示等）。
- 工程仅引入两个第三方依赖（均来自 Maven Central）：`dev.rikka.shizuku:api:13.1.5` 与 `dev.rikka.shizuku:provider:13.1.5`；已开启 `buildFeatures { aidl = true }` 用于生成 `IPrivilegedReader` 接口。
- 构建脚本：`app/build.gradle.kts`（`compileSdk = 37.2`、`targetSdk = 37`、`minSdk = 26`、Java 17）、根 `build.gradle.kts`、`settings.gradle.kts`。

### 签名

Release 签名凭据必须由构建者在本地配置，详见上方“本地 Release 签名配置”。仓库不再携带演示密钥或签名口令。未配置签名时请使用 `assembleDebug` 生成可安装的 Debug APK。

## 目录结构

```
DevicePulse/
├── app/
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── aidl/com/devpulse/monitor/IPrivilegedReader.aidl  # Shizuku UserService 接口
│       ├── java/com/devpulse/monitor/
│       │   ├── MainActivity.java            # 全部界面搭建、工具条、交互、快照绑定与启动兜底
│       │   ├── GpuProbeService.java         # 独立 :gpuprobe 进程中的 EGL Renderer 探测服务
│       │   ├── PrivilegedReaderService.java # Shizuku UserService 实现（Shell/Root 身份运行）
│       │   ├── OverlayService.java          # 可锁定悬浮窗前台服务（窗口管理、手势、通知）
│       │   ├── data/                        # 采集层
│       │   │   ├── MonitorEngine.java       # 单线程调度、暂停/恢复、间隔切换
│       │   │   ├── CpuSampler.java          # /proc/stat、cpufreq、/proc/cpuinfo（支持特权快照）
│       │   │   ├── GpuSampler.java          # KGSL/MTK/Mali/devfreq 占用与频率（支持特权候选）
│       │   │   ├── TempReader.java          # thermal_zone / hwmon 分类（支持特权温度区段）
│       │   │   ├── PrivilegedReaderClient.java # Shizuku 绑定、重连与快照读取
│       │   │   ├── PrivilegedSnapshot.java  # 特权快照文本解析
│       │   │   ├── PrivilegedProbe.java     # 特权进程内的多厂商节点探测
│       │   │   ├── GpuRendererProbe.java    # 跨进程探测客户端与 Renderer 缓存
│       │   │   ├── BatterySampler.java      # 电量、温度、电压、健康度、功率
│       │   │   ├── NetworkSampler.java      # TrafficStats 差值 + ConnectivityManager
│       │   │   ├── DeviceInfo.java          # 型号、系统、屏幕、内核等静态档案
│       │   │   ├── Snapshot.java            # 一次采样的数据模型
│       │   │   └── SysFs.java               # 内核节点读取工具
│       │   └── ui/                          # 自绘 UI 组件
│       │       ├── OverlayView.java            # 胶囊悬浮窗自绘、锁图标与手势
│       │       ├── AmbientBackgroundView.java  # 渐变光晕 + 点阵背景
│       │       ├── RingGaugeView.java          # 270° CPU 环形仪表（含动画）
│       │       ├── SparklineView.java          # 趋势面积图
│       │       ├── UsageBarView.java           # 动画进度条
│       │       ├── CpuCoresView.java           # 响应式 CPU 核心网格
│       │       ├── BrandMarkView.java / LivePillView.java / PauseButtonView.java
│       │       └── Palette.java / Ui.java
│       └── res/                             # 自适应图标、启动屏、悬浮窗通知图标、深色主题
├── CHANGELOG.md                             # 历史版本更新记录
├── LICENSE                                  # MIT 开源许可证
└── README.md
```

## 验证记录

### 构建与静态检查（v1.0.3）

- `./gradlew --no-daemon :app:lintDebug :app:assembleRelease`：`BUILD SUCCESSFUL`；`lintDebug` **0 error**（34 条非阻断 warning，与 v1.0.2 同类）。
- 产物：`app/build/outputs/apk/release/app-release.apk`，**744,726 字节（约 727.3 KiB）**；`versionCode=4`、`versionName=1.0.3`。
- `apksigner verify --verbose`：`Verifies`，APK Signature Scheme v2 校验通过。
- APK SHA-256：`3da80a36a5468c0c5a58eb3409dd67c6e26e03133bfa8c7be861a41fb921aa71`。
- 依赖与权限未变：仍仅 `dev.rikka.shizuku:api:13.1.5`、`provider:13.1.5`，无 `INTERNET` 权限。

### REDMI K80 Ultra 真机验证（v1.0.3）

设备：REDMI K80 Ultra（`dali`，天玑 9400+，Android 17，HyperOS `OS4.0.4.0.XONCNM.D02`），Shizuku 13.6.0，手机通过 USB 连接电脑并用 adb 调试；**无 root**。

- **安装**：`adb install -r` 覆盖安装返回 `Success`，`dumpsys package` 确认 `versionCode=4 versionName=1.0.3`。
- **Shizuku 兼容通道**：UserService 仍在约 1.5 秒回退窗口后失败（`LoadedApk.makeApplicationInner` NPE，HyperOS/Android 17 与 Shizuku 13.6 的已知兼容问题）；兼容通道约 130 ms 完成探测并连接。工具条实测显示「Shizuku · 已启用 / Shell 兼容读取 · 已连接」；日志无本应用崩溃 / `FATAL EXCEPTION`。
- **实时数据（主界面真机截图核对）**：CPU 负载 22%–30%（趋势图连续更新）、SoC 温度 47–50°C、最高频率 2.10 GHz、8 核平均频率 1.74 GHz；GPU 卡片显示 `-- MHz / -- %`、Renderer `Mali-G925-Immortalis MC…`、说明文字「占用率受限 · 47°C」（完整显示、不再截断）。
- **悬浮窗后台运行**：点按「开启悬浮窗」后回到桌面，胶囊悬浮窗保持在桌面置顶并每秒刷新——实测显示「CPU 15% GPU -- / 内存 10.6G · 48°C · 80%」，随后 CPU 降至 9%、温度 42°C、内存 10.7G 实时变化；窗口为 `ty=APPLICATION_OVERLAY`（type 2038），`OverlayService` 为前台服务。
- **悬浮窗锁定**：点按右侧锁图标后锁图标与胶囊描边变为橙色；`input swipe` 拖动后窗口坐标保持 `(480,464) 767×208` 不变，确认锁定生效。测试后已解锁并关闭悬浮窗、清理设备临时文件。
- **GPU 占用率 / 频率仍为 `--` 的原因**：该机内核不向 Shell（UID 2000）开放 MTK GED / devfreq 节点（`/sys/module/ged/parameters`、`/sys/kernel/ged`、`/sys/class/devfreq/*.mali`、`/proc/gpufreqv2` 等全部 Permission denied），设备无 root；`dumpsys gpu`、`dumpsys thermalservice`、`cmd gpu`、MTK `gpuserv` 只读查询均拿不到实时占用率 / 频率。应用按要求不伪造读数，只显示可读的 GPU 温度并标注「占用率受限」；高通骁龙（KGSL 节点）、玄戒 / 其它开放 `devfreq` 节点的设备走同一套通用候选，可正常读取。
- **说明**：`previews/` 仍为 v1.0.1 时代的设计预览图，未替换；本版真机验证以 adb 日志、`dumpsys` 状态与真机截图为依据。

### 构建与静态检查（v1.0.2）

- `./gradlew --no-daemon :app:lintDebug :app:assembleRelease`：`BUILD SUCCESSFUL`；`lintDebug` 0 error（34 条非阻断 warning：DrawAllocation 18、SetTextI18n 10、其余为 ObsoleteSdkInt / UnusedResources / UnusedAttribute / DataExtractionRules）。
- 产物大小：**738,058 字节（约 720.8 KiB）**，已签名发布 APK。
- `aapt2 dump permissions`：`ACCESS_NETWORK_STATE`、`SYSTEM_ALERT_WINDOW`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`moe.shizuku.manager.permission.API_V23`；**无 `INTERNET`**。
- Manifest 组件：`MainActivity`（入口）、`GpuProbeService`（`:gpuprobe`）、`OverlayService`（前台服务）、`rikka.shizuku.ShizukuProvider`（authorities `${applicationId}.shizuku`）。
- `apksigner verify --verbose`：`Verifies`，APK Signature Scheme v2 校验通过。
- APK SHA-256：`518857c57221e9e7054280051d3eb457027f2055d743032d96b90213812eca3d`。

### 主机逻辑单元测试（非真机）

- `PrivilegedSnapshot.parse`：覆盖 UID、`/proc/stat`、`/proc/loadavg`、thermal、`cpufreq`、GPU、空区段与错误格式。
- `GpuSampler` 特权候选解析：高通 KGSL `23% / 330 MHz / 903 MHz`；MTK GED debugfs `12% / 390 MHz / 1200 MHz`；通用 devfreq `load=47@500000000` + `cur_freq=500000000` → `47% / 500 MHz / 1000 MHz`；无 Shizuku 快照时回退直接读取并返回 `--`。

### Android 17 模拟器运行验证（v1.0.2）

环境：Android 17（API 37.2）`google_atd` x86_64 镜像，主机无 KVM，TCG 软件模拟；模拟器未安装 Shizuku，因此仅验证降级与界面路径：

- **安装与启动**：`adb install -r` 返回 `Success`；冷启动 `Status: ok`，进程存活，日志无本应用 `FATAL EXCEPTION` / ANR。
- **主界面工具条（UIAutomator 节点树实测）**：出现两张可点卡片——「开启悬浮窗 / 可拖动 · 可锁定位置」与「Shizuku 增强 / 未运行 · 需先启动 Shizuku」；受限读数提示为「受限 · 可用 Shizuku 增强」；页脚版本 `v1.0.2`。
- **未安装 Shizuku 降级**：无崩溃；点击「Shizuku 增强」仅 Toast 提示先启动 Shizuku。直接读取 GPU/SoC 等受限项仍按设计显示 `--`。
- **悬浮窗开启**：通过 `adb shell appops set com.devpulse.monitor SYSTEM_ALERT_WINDOW allow` 授权后点按「开启悬浮窗」，`dumpsys activity services` 显示 `OverlayService` `isForeground=true` 且通知带「关闭悬浮窗」Action；`dumpsys window windows` 显示 `ty=APPLICATION_OVERLAY`、`appop=SYSTEM_ALERT_WINDOW`，初始帧 `[362,210][878,350]`（516×140 px = 236×64 dp），卡片文字变为「悬浮窗 · 运行中 / 已置顶 · 点按关闭」。
- **拖动**：`input swipe` 后窗口帧变为 `[195,556]`，`shared_prefs` 中 `overlay_x=195`、`overlay_y=556` 同步保存。
- **锁定**：点右侧锁按钮后 `overlay_locked=true`；再次 `input swipe` 窗口位置保持 `[195,556]` 不变，验证锁定生效；再点锁按钮恢复 `overlay_locked=false`。
- **点按回应用与关闭**：点按胶囊主体后 `topResumedActivity` 为 `com.devpulse.monitor/.MainActivity`；点按卡片停止后 `OverlayService` 记录消失、悬浮窗窗口数归零，位置偏好保留。
- **未做端到端验证**：模拟器无 Shizuku Manager，Shizuku 授权 → UserService 启动 → 特权读取真实数值的完整链路尚未在真机/模拟器上跑通；代码已通过编译、AIDL 生成与主机解析测试，请在天玑 9400+ 真机安装 Shizuku 后点按「Shizuku 增强」授权验证，并反馈界面状态。
- **屏幕截图说明**：TCG 模式下客户机帧缓冲仍为全黑（`screencap` 输出 11 KB 纯黑 PNG），因此本版同样以 UIAutomator 节点树与 `dumpsys` 窗口/服务状态作为验收依据；`previews/` 图片为设计预览而非真机截图。v1.0.1 已在 REDMI K80 Ultra 真机上由用户截图确认界面正常。

> 注：不同品牌手机由于内核节点开放程度不同，GPU、温度、频率等模块的数值可用性会有差异；v1.0.2 的 Shizuku 通道用于在系统限制普通应用时，以已授权的 Shell/Root 身份补充读取。

## 开源协议

本项目采用 [MIT License](LICENSE)。
