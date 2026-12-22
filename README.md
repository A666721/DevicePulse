# 机况 · Device Pulse

## 自动构建与发布

仓库已配置 GitHub Actions 工作流 [Android CI and Release](.github/workflows/android.yml)：

- 推送到 `main` 或提交 Pull Request：自动执行 `:app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleDebug`，并上传 Debug APK 构建产物。
- 推送形如 `v1.0.28` 的版本标签：先完成上述验证，再从该标签对应的仓库源码执行签名 Release 构建、APK 签名验证、SHA-256 生成，并创建 GitHub Release。
- 发布工作流会检查 Git 标签版本与 `app/build.gradle.kts` 中的 `versionName` 是否一致；缺少签名密钥或签名验证失败时不会发布。
- Release 需要在仓库 Settings → Secrets and variables → Actions 中配置以下 Actions secrets：`DEVICEPULSE_KEYSTORE_BASE64`（JKS/keystore 文件的 Base64 内容）、`DEVICEPULSE_KEYSTORE_PASSWORD`、`DEVICEPULSE_KEY_ALIAS`、`DEVICEPULSE_KEY_PASSWORD`。密钥库及密码不得提交到仓库。
- 每个发布包附带 APK、SHA-256 校验文件和构建来源信息（标签、提交 SHA、Actions run ID）。这使 APK 可以追溯到确切源码提交；它不替代设备真机验收。

发布新版本前，先更新 `versionName` / `versionCode` 并合并通过 CI 的变更，再创建与 `versionName` 完全一致的标签，例如 `v1.0.29`。

一款面向 **Android 17（API 37）** 的原生系统状态监控 App。主体界面与采集层使用纯 Java + Android 框架 API 实现，不依赖 AndroidX、Compose、Kotlin；仅引入 Rikka 的 **Shizuku API 13.1.5** 作为可选的系统级增强读取通道（未安装 / 未授权 Shizuku 时自动降级，不影响基础功能）。整包约 **733 KB**，所有数据仅在本机展示。

- **应用名称**：机况
- **英文副标**：DEVICE PULSE
- **包名**：`com.devpulse.monitor`
- **版本**：`1.0.28`（versionCode 31）
- **适配**：`minSdk 26`（Android 8.0+），`targetSdk 37`，`compileSdk 37.2`（Android 17 QPR2）
- **芯片兼容**：联发科天玑、高通骁龙、小米玄戒（XRING）及其他使用 Arm Mali / 标准 devfreq 节点的 Android 设备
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
## v1.0.28 更新（界面版本号动态读取）

- 主界面页脚、后台运行设置与 FPS 诊断弹窗的版本号改为从已安装包 `versionName` 动态读取，修复升级后仍显示旧版 `v1.0.25` 的问题。
- 版本更新为 `1.0.28`（versionCode 31）。

## v1.0.27 更新（GPU 真机采样链路修复）

- 修正 GPU Tracefs 捕获顺序：先写 `tracing_on=1` 再启动 `trace_pipe` 读取；K80 / Android 17 在 `tracing_on=0` 时打开 `trace_pipe` 会立即 EOF，旧检查 `alive=0` 会跳过整轮统计，导致缓存长期不更新。
- 不再要求读取进程 0.9 秒后仍存活；只要本轮 `tracing_on` 与事件开关启用成功且读取无错误，就按已捕获事件计算并更新缓存；无事件窗口写 `0.0` 而不是保留过期值。
- GPU 守护取得锁后复位全局回退路径中由旧守护遗留的非零 `tracing_on` / `gpu_work_period` enable 状态，并写入 `tracefs-global-reset` 恢复日志，避免覆盖升级或旧守护被强杀后新守护停在跳过分支。
- GPU 守护协议版本升至 19；版本更新为 `1.0.27`（versionCode 30）。

## v1.0.26 更新（真机 FPS / GPU 时钟域修复）

- 修复 Shell FPS 长期显示 `--`：Shell 守护每轮采样前执行 `dumpsys SurfaceFlinger --timestats -enable`，守护正常退出时执行 `-disable`；FPS 守护协议版本升至 17，确保升级后替换旧守护。
- 修复设备深度休眠后 GPU 占用率恒为 0%：Tracefs 事件字段 `start_time_ns/end_time_ns` 使用不含休眠的 monotonic 时钟，而采样窗口使用 boottime；Shell 与 Java 解析优先采用 trace 行首 boottime 时间戳，并用事件自身时长还原起止区间，字段回退路径仍保留。
- Shell AWK 输出改用 `printf "%.0f"`，避免 1e15 级纳秒值以科学计数法输出导致精度丢失。
- GPU 守护协议版本升至 18；新增 boottime trace 头时间戳单测；版本更新为 `1.0.26`（versionCode 29）。

## v1.0.25 更新（Gradle Kotlin DSL 与守护清理修复）
- `gradle.taskGraph.whenReady` 改为 Kotlin DSL 接收者 lambda，使用 `this` 取得已解析任务图，修复 Gradle 9.9.4 编译错误。
- GPU 守护退出清理前再次核对 `token:pid` 所有权；只有仍持有当前守护身份时才删除共享心跳及临时文件，避免旧守护延迟退出时清理新守护文件。
- GPU 守护发现心跳文件缺失时立即退出并记录诊断，不再把缺失心跳当作当前时间而无限续命。
- GPU 守护协议版本升至 17，确保升级时旧守护被替换。

- Gradle Release task graph 回调使用 Kotlin DSL 接收者 lambda（`gradle.taskGraph.whenReady { val graph = this }`），兼容 Gradle 9.9.4，并按解析后的完整 task graph 检查 Release 签名。
- Shell Tracefs 锁回收把目录年龄（`stat -c %Y`）与目录身份（`stat -c %i:%Y`）分开：前者只参与整数年龄计算，后者仅用于 inode/mtime 身份复核，避免 `Illegal number` 导致 Shell 通道退出。
- GPU 守护升级清理先从 `token:pid` 中提取 PID，再终止旧守护；GPU 守护版本标记提升，确保旧 GPU 守护在升级后被替换。
- Shell dumpsys 看门狗改用 `/proc/uptime` 小数秒计时，避免 `date +%s` 秒级边界导致正常命令过早被杀；读取 PRE / POST 文件后立即清理临时文件。
- 版本更新为 `1.0.25`（versionCode 28）。

## v1.0.23 更新（锁生命周期与 Shell 守护修复）

- Tracefs 锁回收现在覆盖超时空 owner、损坏/未知 owner；回收前核对 owner、目录修改时间和 inode。被原子重命名的目录会在身份不符时尝试恢复；遗留的 `.stale.*` 认领目录会先阻止新锁创建，并根据认领者/原 owner 存活状态恢复或清理，避免两个通道在回收窗口内并发操作 tracefs。Java 与 Shell 均记录锁恢复诊断。
- Shell GPU 守护启动改为 token + 实际后台 PID 握手：先清理旧 PID 记录，子进程必须等到本轮 token 对应的 PID 文件后才能写入 `shell:<pid>` owner；守护重启版本号同步递增。
- Shell FPS 的 PRE/POST `dumpsys` 均增加 2 秒独立看门狗，超时强制终止命令并丢弃该轮，不再因同步调用卡住整个守护；诊断耗时字段改用现有 PRE/POST 时间戳。
- Java FPS 解析器拒绝带 `__DP_COMMAND_FAILED__` 前缀的部分输出，避免超时命令输出被误当作有效帧数。
- Tracefs 读取达到 1 MiB 上限后额外探测一个字节；确认被截断时返回不可用，不再把缺失的窗口事件误判成 0% 空闲。
- Release 签名校验移到 Gradle 解析后的 task graph，覆盖 `:app:build` 等聚合任务间接调度 Release 的场景。
- 新增失败/部分 dumpsys 输出回归测试；版本更新为 `1.0.23`（versionCode 26）。

## v1.0.22 更新（Tracefs / FPS 复核问题修复）

- Tracefs 只把当前采样窗口内的有效 GPU 事件计入结果；历史事件不会把当前空闲窗口误判为不可用。独立 tracefs 实例由本应用独占，可在采样前恢复残留开关并清空自己的 trace 缓冲；全局回退路径不清空缓冲，也不接管非零状态。
- Java 锁 owner 统一使用 `java:<pid>`，过期锁通过原子重命名认领，避免先删除再创建造成的锁竞争；Shell 通道使用对应守护进程 PID 标记 owner，并对新建但尚未写入 owner 的短暂窗口等待。
- FPS Java 读取 stdout 改为独立读取线程，主采样线程同时执行进程超时看门狗；超时会强制终止 dumpsys，避免阻塞在管道读取。FPS 统计时长按两次 dumpsys 命令的时间中点估算，Shell 与 Java 采用一致口径。
- GPU / FPS 缓存均拒绝未来时间戳和负缓存年龄。Release 构建缺少完整签名配置时明确失败。
- 新增历史事件空闲窗口、窗口裁剪和 FPS 时间中点测试。版本更新为 `1.0.22`（versionCode 25）。

## v1.0.21 更新（安全、采样所有权与数据一致性加固）

- 发布签名凭据不再硬编码；从本地 `keystore.properties` 或 `DEVICEPULSE_*` 环境变量读取。签名文件与构建目录已加入 Git 忽略规则。
- SurfaceFlinger FPS 采样改为只读前后快照，比较短窗口内 `totalFrames` / `jankyFrames` 增量；不再执行全局 `-clear`、`-enable` 或 `-disable`。如果系统没有启用 TimeStats 或计数不增长，则如实显示不可用，不伪造帧率。
- Java tracefs 采样不再清空全局 trace 缓冲；只统计本轮时间窗口内的 GPU 工作区间，并与 Shell 通道采用相同的区间并集算法。
- Java 与 Shell tracefs 通道优先使用独立的 `instances/devpulse_monitor` tracefs 实例；内核不支持可写实例时才回退到全局 tracefs。两条通道共用应用专属锁目录，Shell 分别跟踪事件开关与 tracing 开关的取得状态，并在退出时按取得状态尝试恢复。
- Shell 临时文件改用 `.devpulse_monitor_*` 专属前缀，不再清理旧的通用 `.dp_gt*` 路径；Shell `umask 077` 限制临时文件权限；缓存使用临时文件原子替换。
- GPU 缓存时间戳必须处于合理的新鲜度区间；修复未来时间戳被误判为新缓存的情况。
- 版本更新为 `1.0.21`（versionCode 24）。

## v1.0.19 更新（隐藏面板后从最近任务列表移除）

- “退出后隐藏”执行时调用 `AppTask.setExcludeFromRecents(true)` 再 `moveTaskToBack(true)`：任务仍在后台保留 Activity/界面状态，但不再出现在多任务最近任务卡片中，避免提示“面板已隐藏”后仍留卡片。
- 通过通知点击或桌面重新回到面板时，`onResume()` 会恢复 `setExcludeFromRecents(false)`，正常使用时仍可在最近任务中看到。
- 通知点击与悬浮窗点按改为使用系统桌面启动 Intent（`MAIN/LAUNCHER` + `NEW_TASK` + `SINGLE_TOP` + `RESET_TASK_IF_NEEDED`，不再带 `CLEAR_TOP`），并在 Manifest 声明 `alwaysRetainTaskState="true"`，确保复用已有 singleTask 任务和 Activity 实例，不重新走 `onCreate`。
- 不重新创建 Activity，v1.0.18 的通知复用原界面与 v1.0.17 的单引擎/通知刷新修复保持不变；若从系统最近任务强制划掉或系统强杀进程，仍按系统行为重新创建。

## v1.0.18 更新（修复点通知栏进入时界面重启）

- `MainActivity` 改为 `launchMode="singleTask"` 并实现 `onNewIntent()`：通知点击、桌面图标再次进入时复用已有任务和 Activity 实例，不再重新走 `onCreate`。
- “退出面板后隐藏”由 `finishAndRemoveTask()` 改为 `moveTaskToBack(true)`：返回键只把任务移到后台，保留界面与数据状态，后台前台服务、通知、FPS/GPU 守护继续运行；点通知回来直接恢复原面板。
- 若用户手动从最近任务划掉应用或系统强杀进程，再次打开仍会新建界面，这是系统行为而非重复启动。

## v1.0.17 更新（修复不挂悬浮窗时界面周期性冻结/不更新）

- 根因：后台监测开启时，前台 `MainActivity` 与 `MonitorService` 各自创建一个 `MonitorEngine`，两路每 1 秒重复执行同一套 12.7KB Shell 快照脚本，并在唯一的 Shizuku Shell 会话上串行排队；单次交换 3 秒超时且失败会重建会话重试，导致前台界面周期性卡住、数据短暂不刷新。
- 修复：后台监测运行时，主界面改为通过 `MonitorService.addListener()` 订阅 Service 的同一份快照，不再创建第二个采样引擎；仅当“后台持续监测”关闭时才启用 Activity 本地引擎。切换后台监测开关、暂停/恢复、退出隐藏和悬浮窗共享路径会同步切换数据源。
- 同时统一 `MonitorService` 看门狗与快照时间戳为 `uptimeMillis`，避免息屏挂起后把恢复误判为 `engine_stalled`。
- 通知栏更新节流从 1.5s 降为 0.8s，默认 1s 采样间隔下每次新快照都会刷新通知五项指标，不再隔一轮才更新；通知“停止监测”后前台界面会自动切回本地采样，不会停在旧快照。
- GPU trace_pipe / 0.9 秒窗口 / 区间并集算法、FPS 解析与守护核心保持不变；v1.0.16 的其余后台能力保留。

## v1.0.16 更新（后台运行能力：自启动 / 异常恢复 / 权限状态）

- **后台运行设置页**：主界面新增“后台运行设置”入口，集中管理开机自动启动（默认开）、后台持续监测（默认开）、退出面板后隐藏（默认关）、异常后自动恢复（默认开）、常驻通知状态（低重要性常驻，前台服务必需；未授权通知时明确提示且监测仍运行）。
- **后台权限状态**：实时展示 Shizuku 连接状态（未运行/未授权/连接失败可点按处理）、开机启动权限说明（Android/HyperOS 不提供查询接口，提供应用详情页入口）、电池优化状态与系统白名单请求入口；另展示 FPS 守护、GPU 采样链路状态及异常自动恢复次数/最近时间。
- **开机自启动**：新增 `BootReceiver`，仅响应 `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`，且在“开机自动启动”和“后台持续监测”均开启时尝试前台拉起 `MonitorService`；结果写入偏好（成功/失败原因），系统或 HyperOS 拒绝时不伪造监测已恢复。
- **异常恢复与退避**：`MonitorService` 10 秒看门狗检查快照新鲜度；卡住时按 15s→30s→60s→120s→300s 指数退避重建采集引擎并记录原因/次数，收到新快照即重置；Shizuku 重连按 15s→30s→60s 退避重试，仅重连不伪造数据。
- **两条守护独立监督**：Shell 监督层对 FPS / GPU 各自检查 PID，仅重启掉线的一条，成功出缓存立即清零失败计数；连续失败按 2s→5s→10s→20s→40s→60s 退避并记录到 `/data/local/tmp/.devpulse_monitor_recover.log`，避免无限重启耗电；不改 GPU trace_pipe / 0.9s 窗口 / 区间并集采样核心与 FPS 解析核心。
- **限制说明**：Android 前台服务通知不能完全消失，只能低重要性常驻；HyperOS 后台限制、Shizuku 重启后需重新通过无线调试/ADB 启动，不能保证系统强制结束后 100% 复活；Shizuku 未就绪时 GPU/帧率保持 `--`。

## v1.0.15.1 更新（通知栏补全五项实时指标）

- 常驻通知改为显示 **CPU、GPU、内存、温度、帧率** 五项：折叠态单行摘要，展开后分行显示 `CPU · GPU`、`内存 · 温度`、`帧率`；任一数据不可用时如实显示 `--`。
- 温度口径与主界面“SoC 温度”一致（优先 CPU/SoC，缺失时回退 GPU）；内存显示已用/总量 GB。

## v1.0.15 更新（后台持续监测 + 常驻通知 + 退出后隐藏）

- 新增全应用唯一的前台监测服务 `MonitorService`：低重要性 `specialUse` 前台服务 + 低干扰常驻通知，显示实时 `GPU 占用` / `帧率`，点击通知回到监测面板，通知内“停止监测”可停止服务并关闭依赖它的悬浮窗。
- 悬浮窗不再自行持有采集器与前台通知，改为复用 `MonitorService` 的同一份快照，避免双通知、双后台采集器。
- 主界面工具区新增“后台监测”“退出后隐藏”两个开关：后台监测默认开启；退出后隐藏默认关闭，开启后按返回键会移除任务界面但保持前台服务、Shizuku 连接与 FPS/GPU 守护继续运行。
- 适配 Android 13+ `POST_NOTIFICATIONS` 权限：拒绝时前台监测仍运行但通知栏可能不显示，工具卡会给出明确状态提示，不伪造通知已显示。
- v1.0.14 的 FPS 偶发 `--fps` 修复（缺失/0 刷新率写 `-1` 未知，不丢弃有效渲染帧率）与 GPU/FPS 采样守护逻辑保持不变；开机自启动、异常恢复、Shizuku 状态检测与电池优化引导计划放到 v1.0.16。

## v1.0.12 更新（守护稳定性加固：保留缓存、忽略 HUP、打开重试）

v1.0.11 后仍反馈偶发短暂检测不到。排查发现除心跳截断竞态外，后台守护在 Shell 快照交换偶发超时/会话重建、收到 HUP 或 `trace_pipe` 短暂被占用时会重启，而旧清理逻辑退出时立刻删除 `.cache`，导致界面立即闪 `--`。v1.0.12 仅做稳定性加固，不改 GPU 0.9 秒窗口、trace_pipe 流式采样、排序并集算法：

- 帧率与 GPU 守护退出时不再立即删除缓存，只清理 pid/心跳/临时文件；缓存仍受 8 秒新鲜度约束，新守护通常 1～2 秒内覆盖新值，超过 8 秒无更新才回退 `--`。
- 两个守护忽略 SIGHUP；Shell 单次快照交换超时由 1800ms 提高到 3000ms，降低重负载下会话重建触发守护重启的概率。
- `trace_pipe` 打开失败（如瞬态 EBUSY）时当轮快速重试最多 4 次，每次间隔 0.15 秒，再决定跳过。

versionCode 14 / versionName 1.0.12。

## v1.0.11 更新（修复守护心跳文件截断竞态导致的偶发 `--`）

真机录屏稳定性观察发现 GPU 偶尔闪 `--` 约 2 秒后自动恢复（帧率也曾短暂 `--fps`）。原因是主采集脚本刷新心跳时使用 `date +%s > xxx.hb`，重定向会先截断文件再等外部 `date` 写入；守护恰好读到空文件的瞬间会把心跳当成 0，误判超过 8 秒超时退出，退出清理又删除缓存，下一次快照才重新拉起守护。v1.0.11 将帧率与 GPU 两路心跳都改为先写 `xxx.hb.tmp` 再 `mv` 原子替换，同时守护读到空值时按当前时间处理；不改变 0.9 秒窗口、trace_pipe、排序并集等占用率算法。versionCode 13 / versionName 1.0.11。

## v1.0.10 更新（修复 GPU 缓存读取路径）

v1.0.9 的采样守护写入 `/data/local/tmp/.dp_gt3.cache`，但 `@@GPU` 快照读取仍指向 v1.0.8 的 `/data/local/tmp/.dp_gt2.cache`，而每次刷新又会清理旧 `.dp_gt2.*` 文件，导致始终读不到缓存、界面继续显示 `--`。v1.0.10 将读取路径改为 `.dp_gt3.cache`，与守护写入一致；versionCode 12 / versionName 1.0.10。

## v1.0.9 更新（K80 天玑 GPU 占用率：trace_pipe 流式采样 + 排序区间并集）

K80 Ultra 上 `power/gpu_work_period` 事件实际可用，但直接读 `trace` 只能看到环形缓冲最后约 0.1 秒；v1.0.9 改为在 Shizuku Shell 守护中先打开 `trace_pipe` 后台流式读取，再开启 0.9 秒采样窗口，抓全该窗口内所有事件后按 `start_time_ns/end_time_ns` 排序合并为并集（GPU 忙碌时间），除以 0.9 秒窗口写入 `/data/local/tmp/.dp_gt3.cache`，由 Shell 桥接快照以 `U|tracefs|xx.x` 输出，界面现有 GPU 卡片即可显示真实占用率。

- 实测依据：v1.8 探测在《原神》小窗负载下 10 秒抓到 1899 条事件，`sumAct=2.597s`，排序并集 `union=2.561s`（最大并发 2、重叠仅 0.036s，主要 UID=10371 为 2.400s），约 25.6%。
- 守护每轮约 2.3 秒（0.9 秒采样 + 1.2 秒间隔），清理 v1.0.7 / v1.0.8 旧守护与缓存；发现其他 tracing 会话占用（`tracing_on` 或事件 `enable` 非 0）时跳过该轮，不干扰他人。
- 只有 `cat trace_pipe` 成功打开且存活到窗口结束才更新缓存；窗口内确实没有事件时写入 0.0，读取失败则保留旧值直至 8 秒过期回退 `--`，不伪造读数。应用退出后心跳超时 8 秒自动恢复 `tracing_on=0`、`enable=0` 并清理临时文件。

## v1.0.6 历史更新（屏幕帧率：SurfaceFlinger TimeStats 实时渲染统计）

> 以下记录的是 v1.0.6 当时的实现与实测。当前 Shell 通道自 v1.0.26 起在每轮采样前启用 TimeStats、守护退出时关闭；Java UserService 通道仍只执行只读 `-dump` 前后快照。

新增「屏幕帧率」独立卡片与悬浮窗帧率简写：主界面显示当前 **实时渲染帧率（fps）**、**屏幕刷新率（Hz）** 与 **卡顿帧数**，悬浮窗第二行末尾追加 `120fps` 这样的简写。数据来自 Android 系统自带的 **SurfaceFlinger TimeStats**，无需 Root，也不依赖 GPU 厂商节点。

- **主界面卡片**：位于 GPU / 内存 / 存储 / 电池网格下方，显示大数字 `120 fps`、粉色角标 `120 Hz`与「屏幕刷新率 120 Hz / 卡顿帧 0 · 约 2 秒统计」。帧率不可用时显示 `-- fps` 并区分「需 Shizuku 增强」与「渲染帧率暂不可用」。
- **采样通道（双通道共用协议）**：
  - **Shizuku UserService（高通等支持机型）**：新增 `FrameStatsSampler`，由特权进程后台线程每约 2.1 秒完成一轮 0.85 秒窗口统计：（历史实现）曾检查 TimeStats 全局启停状态并尝试管理采样会话；当前版本不再执行任何全局启停命令，只比较只读 `-dump` 计数增量。解析 `displayRefreshRate`、`renderRate`、`jankyFrames`，结果通过新增的 `@@FPS` 文本区段回传。空闲 4.5 秒或服务销毁时停止本采样线程，不修改 TimeStats 全局状态。
  - **Shizuku Shell 兼容通道（REDMI K80 Ultra 天玑机型）**：在常驻 `sh` 中启动带心跳文件的后台守护循环，同样节奏采样并把 `refresh render janky` 写入 `/data/local/tmp/.devpulse_monitor_fps.cache`；每次快照交换只读缓存（校验 8 秒内新鲜度），不阻塞原有 1 秒级 CPU / 温度采集。应用退出后心跳超时 8 秒由守护线程停止自身并清理临时文件。
- **屏幕刷新率兜底**：即使帧率统计暂不可用，主进程也会用 `DisplayManager` / `Display.Mode` 读取当前屏幕刷新率，角标与「屏幕刷新率 xx Hz」仍可显示。
- **诚实边界**：这里的帧率是 **SurfaceFlinger 合成呈现的屏幕流帧率**（能反映滑动、游戏、视频等画面流畅度与卡顿帧数），不是某个 App 的 CPU/GPU 渲染耗时，也不能替代天玑机型拿不到的 GPU 硬件占用率；高刷屏在 LTPO 降档时 `displayRefreshRate` 可能显示 60 Hz，读数会随系统当前刷新率变化。

**真机实测（v1.0.6，versionCode 8，750,398 字节，Lint 0 error / 7 warnings，v2 签名通过）**：

- **Redmi 高通（SM8735）**：主界面帧率卡片实测显示 `120 fps`、`120 Hz`、`卡顿帧 0 · 约 2 秒统计`；横屏四列布局下卡片正常；锁定悬浮窗显示 `内存 5.7G · 86°C · 36% · 120fps`，原有 CPU 70% / GPU 57% 正常。
- **REDMI K80 Ultra（天玑 9400+）**：Shell 兼容通道主界面帧率卡片显示 `120 fps`、`120 Hz`、`卡顿帧 0`；屏幕降档时角标观察到 `60 Hz`，说明刷新率随系统状态变化；重新开启悬浮窗后显示 `内存 10.5G · 65°C · 86% · 120fps`（CPU 32%、GPU 仍为 `--`）。
- 同一安装包已同步安装到两台手机；GPU 占用率边界不变：高通继续由 tracefs 显示，天玑 K80 仍显示「占用率受限」。

## v1.0.4 更新（高通 GPU 占用率：tracefs 工作周期采样）

Android 17 / HyperOS 4 上高通 KGSL 的 `/sys/class/kgsl/kgsl-3d0/*` 对 Shell 也被 SELinux 拒绝，导致 GPU 卡片长期只显示「占用率受限」。v1.0.4 新增通用兜底：由 Shizuku 特权进程（UserService，Shell / Root 身份）在后台以约 1 秒一轮的节奏，临时启用内核 tracefs 的 `power/gpu_work_period` 事件，读取约 1.1 秒窗口内各 UID 的 GPU 活跃时长，按「活跃时长之和 ÷ 周期时长」计算占用率并注入原有 `@@GPU` 快照协议（`U|tracefs:gpu_work_period|xx.x`）。

- **优先级**：仍优先尝试各厂商 sysfs（KGSL / GED / Mali / devfreq）节点，只有在这些节点都不可读时才使用 tracefs 估算值；MTK / Mali 等直接可读的机型逻辑不变。
- **安全与恢复**：仅在 `tracing_on=0` 且事件 `enable=0` 时才启动一轮采样；每轮结束、空闲 3.5 秒、服务销毁时都会把 `tracing_on` 与事件 `enable` 恢复为 `0`，不修改其他系统设置。
- **线程模型**：采样在独立守护线程进行，`readSnapshot()` 只读缓存值并立即返回，不阻塞 CPU / 温度读取。
- **流式读取**：tracefs 的 `trace` 文件在 stat 中大小恒为 0，改用手动流式读取解决读不到事件的问题。
- **诚实边界**：GPU 频率在该机高通内核上没有任何对 Shell 开放的来源（`power/gpu_frequency` 不发射事件，KGSL 频率节点被拒），因此 GPU 频率仍显示 `-- MHz`；GPU 占用率与 GPU 温度正常显示。

**真机实测（Redmi SM8735 / Adreno 825 / HyperOS 4.0.4.0 / Android 17，非 Root，Shizuku UserService）**：

- 打开应用后约 1–2 秒，GPU 卡片从「占用率受限」变为实时百分比，实测显示 **GPU 24%**、温度 45°C，左侧出现占用趋势线；GPU 频率仍为 `-- MHz`。
- 首次构建因依赖 tracefs 文件 stat 大小导致占用率不显示，改为流式读取后验证通过；最终 APK 747,394 字节，versionCode 6 / versionName 1.0.4，Lint 0 error / 34 warnings，v2 签名校验通过。
- 同一安装包已同时安装到两台手机：Redmi SM8735（高通，GPU 占用率已显示）与 REDMI K80 Ultra（天玑 9400+，走 Shell 兼容通道，其余读数正常；其 GPU 占用率 / 频率仍受厂商 SELinux 限制，保持「占用率受限」提示，不伪造数据）。

## v1.0.3 更新（Shizuku Shell 兼容通道：HyperOS 4 / Android 17 真机可用）

v1.0.2 在 K80 Ultra 上虽然已获得 Shizuku 授权，但界面一直停在「连接中」、CPU / 温度全部为 `--`。真机日志显示原因是 HyperOS 4 / Android 17 上 Shizuku 13.6 服务端启动 **UserService** 时在 `LoadedApk.makeApplicationInner` 内部抛出 NPE，UserService 始终无法拉起（并非权限未授予）。

v1.0.3 新增 **Shizuku Shell 兼容通道** 绕过 UserService：

- **自动回退**：打开应用后先按原方式尝试 UserService；1.5 秒内未连上就自动切换到兼容通道，以 Shizuku 已授权的身份启动常驻只读 `/system/bin/sh`，通过管道读取 `id -u`、`/proc/stat`、`/proc/loadavg`、`dumpsys thermalservice`、thermal_zone / hwmon、`cpufreq` 与多厂商 GPU 节点；失败后每 3 秒自动重试，点按顶部卡片可立即重试。若环境支持 UserService，仍优先走原有 AIDL 通道。
- **双通道状态可见**：工具条会明确区分「Shell 级读取 / Root 级读取」（UserService）与「Shell 兼容读取 / Root 兼容模式」（兼容通道），连不上时提示「连接失败 · 点按重试增强读取」。
- **临时温度解析增强**：兼容通道同时解析 `dumpsys thermalservice` 的 HAL 实时温度（CPU / GPU / SKIN / 电池）与 thermal_zone / hwmon 原始毫摄氏度、微摄氏度值，自动归一化。
- **GPU 节点候选扩充**：补充 `/sys/kernel/gpu/gpu_load`、`gpu_clock`、`/d/ged/hal/gpu_utilization`、`/d/ged/hal/current_freqency`、`/sys/kernel/debug/mali0/gpu_utilisation`、`/sys/devices/platform/**/*.mali/*` 等路径，以及 `g3d` devfreq 名称匹配；高通 KGSL、联发科 GED、玄戒 / Mali 通用探测逻辑保持不变。
- **提示文案缩短**：占用率节点不可读时 GPU 卡片显示「占用率受限 · xx°C」，不再被卡片宽度截断。

**真机实测（REDMI K80 Ultra / 天玑 9400+ / HyperOS 4.0.4.0 / Android 17，Shizuku 13.6）**：

- UserService 仍因系统侧 `makeApplicationInner` NPE 失败；约 130 ms 后兼容通道连接成功，日志无崩溃。
- 主界面实测显示：**CPU 负载 24%–41%、SoC 温度 44–48°C、最高频率 2.10 GHz、8 核平均频率 1.55 GHz、GPU 温度 42–47°C**，读数每秒刷新。
- 悬浮窗实测正常显示「CPU 40% GPU -- / 内存 10.3G · 47°C · 79%」及右侧锁图标，可拖动、可锁定。
- **诚实边界**：该机内核不向 Shell（UID 2000）开放任何 GPU 占用率 / 频率节点（`/sys/module/ged/parameters`、`/sys/kernel/ged`、`/sys/class/devfreq/*.mali`、`/proc/gpufreqv2` 等全部 Permission denied，无 root），且 `dumpsys gpu` / `dumpsys thermalservice` / `cmd gpu` 均无实时占用与频率；因此该机 GPU 卡片仍显示 `-- MHz / -- %` 并明确标注「占用率受限」，只展示可读的 GPU 温度，不伪造数据。

## v1.0.2 更新（Shizuku 通用增强 + 可锁定悬浮窗）

### 1. Shizuku 通用增强读取

针对 HyperOS 4 / Android 17 对第三方应用屏蔽 `/proc/stat`、`/proc/loadavg`、thermal、GPU 节点的问题，新增 **Shizuku UserService** 特权读取通道：

- 应用主界面顶部新增「**Shizuku 增强**」卡片。已安装并启动 Shizuku 时，点按即可申请授权（在 Shizuku App 中允许「机况」）；授权完成后自动以 **Shell（UID 2000）** 或 **Root（UID 0）** 身份运行独立 UserService 进程。
- 特权进程直接读取 `/proc/stat`、`/proc/loadavg`、`cpufreq`、`/sys/class/thermal`、`/sys/class/hwmon` 以及多厂商 GPU 节点，再通过 Binder 把纯文本快照交回主进程解析；主进程不执行任何 shell 命令、不修改系统节点。
- **多厂商通用探测顺序**（而非只适配 K80 Ultra）：
  - **高通骁龙 Adreno**：KGSL `/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage`、`gpubusy`、`gpuclk`、`max_gpuclk`、`devfreq/*` 等；
  - **联发科天玑**：`/sys/module/ged/parameters/gpu_loading`、`/sys/kernel/debug/ged/hal/gpu_utilization`、`current_freqency`、`/sys/kernel/gpu/*`、GED 参数目录动态扫描等；
  - **小米玄戒 / Arm Mali**：`devfreq`（名称含 `mali` / `gpu` / `xring` / `3d` 等）、`/sys/kernel/debug/mali0/*`、`/sys/class/misc/mali0/device/*`、`/sys/devices/platform/**/*.mali/*` 与通用 `gpu_load` / `load`（`42@500000000` 格式）解析；
  - 任意其他平台：动态扫描 `/sys/class/devfreq/*` 中带 `gpu_load` / `gpu_utilization` 的节点，并排除 `gpubw`、DDR、CPU、NPU 等非 GPU devfreq，避免误读。
- **温度**：优先使用 Shizuku 快照中的 CPU/SoC 与 GPU 温度（`thermal_zone*`、`hwmon`、KGSL/GED/Mali 温度节点），再回退到原有直接读取。
- **优雅降级与自动重连**：未安装、未启动、未授权 Shizuku 时界面与 v1.0.1 一致；Shizuku 被系统回收时会自动尝试重连；悬浮窗进程在后台可自行连接已授权的 Shizuku。
- **诚实边界**：如果厂商内核即使对 Shell/Root 也不暴露某个 GPU 占用节点，界面会显示「占用率受限」，不会伪造数据。

### 2. 可锁定胶囊悬浮窗

- 主界面顶部新增「**开启悬浮窗**」卡片：首次点按会跳到系统「显示在其他应用上层」设置页，授权返回后**自动开启**；再次点按即可关闭。
- 悬浮窗采用音乐播放器式的**深色胶囊**外观：左侧品牌脉搏徽标，中间实时显示 **CPU 占用、GPU 占用** 与 **内存 / 温度 / 电量**，右侧为**锁按钮**。
- **拖动与锁定**：按住胶囊主体可拖到屏幕任意位置（自动避开状态栏与导航栏）；点右侧锁图标即可**锁定位置**，锁定后拖动无效并提示「悬浮窗已锁定，点右侧锁图标解锁」；锁定状态与坐标保存在本机，重启悬浮窗后保持。
- **点按返回应用**：点胶囊主体直接回到「机况」主界面；悬浮窗由前台服务维持，切到桌面或其他应用时继续每秒刷新，通知栏常驻通知可查看状态或一键「关闭悬浮窗」。

## v1.0.1 更新（真机闪退修复）

v1.0.0 在 REDMI K80 Ultra（天玑 9400+ / HyperOS 4 / Android 17）上打开即闪退。排查定位到 GPU Renderer 探测：旧版在**主界面进程**的后台线程里初始化默认 EGL 显示，并在结束时调用 `EGL14.eglTerminate(display)`。EGL 默认显示是**进程级共享**的，`eglTerminate` 会连带销毁 HWUI（界面渲染线程）正在使用的 EGL 上下文/显示；部分厂商驱动还会在销毁时直接触发 native 崩溃。模拟器对第三方应用隐藏了渲染帧，所以这个问题在模拟器上没有暴露。

v1.0.1 的修复与加固：

- **EGL 探测移入独立进程 `:gpuprobe`**（`GpuProbeService` + `GpuRendererProbe`）：主进程不再调用任何 EGL 初始化代码；即使探测进程被厂商驱动带崩，主界面也不会受影响。
- **彻底移除 `eglTerminate()`**：探测进程只用完销毁 pbuffer / context 即返回，Renderer 名称通过 `ResultReceiver` 异步回传并缓存到 SharedPreferences，后续启动直接读缓存。
- **启动兜底**：窗口配置、界面搭建、采样引擎初始化全部加异常保护；若极端机型仍在界面搭建阶段抛错，会显示「启动遇到问题」页面并提供**复制错误信息**按钮（同时把堆栈写入应用私有目录 `last_startup_error.txt`），不再直接闪退。
- **补充天玑芯片命名映射**：`Build.SOC_MODEL` 返回 `MT6991` 时按最高频率识别为「天玑 9400+ / 天玑 9400」，与系统「全部参数与信息」页面显示一致。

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
| 悬浮窗 | 胶囊实时显示 CPU / GPU / 内存 / 温度 / 电量 / 帧率简写（如 `120fps`），可拖动、可锁定位置 | `OverlayService` 前台服务（`specialUse`）+ `TYPE_APPLICATION_OVERLAY` + 自绘 `OverlayView`，独立 `MonitorEngine` 每秒刷新 |
| 内存 | 已用/总量/可用、占用百分比与进度条 | `ActivityManager.MemoryInfo` |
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
- **悬浮窗**：点顶部「开启悬浮窗」卡片 → 授权「显示在其他应用上层」→ 自动出现胶囊；拖动主体调整位置，点右侧锁图标锁定/解锁，点胶囊主体返回 App；再次点顶部卡片或通知栏「关闭悬浮窗」可关闭。

## 安装

发布版 APK 位于 [`release/机况-DevicePulse-v1.0.6.apk`](release/机况-DevicePulse-v1.0.6.apk)，已使用发布密钥签名（APK Signature Scheme v2）。

1. 将 APK 传到手机，点击安装并允许「安装未知应用」；或连接电脑后执行：
   ```bash
   adb install -r release/机况-DevicePulse-v1.0.6.apk
   ```
   已安装 v1.0.0 / v1.0.1 / v1.0.2 的可直接覆盖升级（签名与包名一致，versionCode 4）；若系统提示签名冲突，请先卸载旧版再安装。
2. 首次打开无需登录、无需授予任何权限，即可看到基础实时状态；要解锁被系统限制的 CPU / GPU 读数，请先启动 Shizuku，再在 App 内点按「Shizuku 增强」完成授权。
3. 悬浮窗为可选功能，首次开启时按系统提示允许「显示在其他应用上层」。

> 说明：`minSdk 26` 意味着 Android 8.0 及以上均可安装；`targetSdk 37` 表示按 Android 17 的行为规范适配，在 Android 17 设备上无需开启兼容模式。

## 权限与隐私

- 清单声明的权限：
  - `android.permission.ACCESS_NETWORK_STATE`：普通权限，用于读取网络类型、连接状态与接口 IP。
  - `android.permission.SYSTEM_ALERT_WINDOW`：特殊权限，仅在你主动开启悬浮窗并授权后用于显示置顶胶囊。
  - `android.permission.FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE`：让悬浮窗在切到桌面或游戏时继续运行并显示常驻通知。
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
├── release/                                 # 可直接安装的 APK 与源码包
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

设备：REDMI K80 Ultra（`25060RK16C` / `dali`，天玑 9400+，Android 17，HyperOS `OS4.0.4.0.XONCNM.D02`），Shizuku 13.6.0，手机通过 USB 连接电脑并用 adb 调试；**无 root**。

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
