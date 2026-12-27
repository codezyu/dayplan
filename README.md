# 日序

给固定工作时间、想减少日常规划负担的人使用的安卓私人助理。首次确认平常的作息，此后按天生成日程。首页显示当前行动、剩余时间和下一项。工作只用时间段表示，无需提供具体工作内容。

## 安装与更新

从 [GitHub Releases](https://github.com/codezyu/dayplan/releases/latest) 下载名称为 `Dayplan-v版本号.apk` 的安装包。适用于 Android 8.0 及以上的 ARM64 和 x86_64 设备。已有本项目 0.1.1 测试版时，请直接安装 0.2.1 或更高版本，跳过 0.2.0，无需卸载。

从 0.2.0 起，进入“档案 → 检查更新”查看最新正式版。确认下载后，应用核对 GitHub 提供的 SHA-256、包名、版本和签名，再交给 Android 系统安装。首次安装更新时，按系统提示允许日序安装应用。检查和下载只在手动操作时访问 GitHub，不上传个人档案、健康数据或 API Key。

## 使用

1. 确认工作日、上下班、午餐、午休、复工和通勤。点时间后在两列滚轮中分别选小时（00–23）和分钟（00–59），点“确定”，最后保存作息。午餐开始到下午复工不计入工时。午休开始后，日序会把这段时间留给休息。默认工作窗口包含短休。若指定净工作时长，排不下时会提示缺口。
2. 在“档案 → 生活偏好”按需设置年龄段、饮水提醒、午睡、活动和个人计划。未知条件不匹配相关健康建议。手动状态只影响当天。
3. 在“档案 → 应用管理”选择私人应用和办公应用。前者可集中打开，也可进入系统详情页手动停止。后者始终排除。不读取聊天，不监控前台应用。
4. 可在“临时调整”输入一句变化，例如“明天休假”“下午三点到四点开会”“今晚加班到九点半”“晚上额外工作1小时”。本地按常用句式识别，先看确认摘要。一次只处理一条。点日程条目可看原因和依据。
5. 允许通知后，系统定时器负责提醒。Android 12 以上可以在“档案 → 准时提醒”授权。未授权时采用系统允许的弹性时间。休眠、省电和系统强行停止可能导致延迟或缺失。

## 本地数据和 Band

应用包名为 `com.codezyu.dayplan`。安装提供每日摘要接口的 [Band](https://github.com/codezyu/band)，在日序的“档案 → Band”开始授权。只有在 Band 显示的授权页同意后才能读取，可从两端撤销。日序不使用蓝牙，不要求华为账号，也不发起同步。

读取 `content://com.codezyu.band.health/days`，按手机本地日期取睡眠起止、有效睡眠分钟、步数、设备报告的活动分钟和上次同步时间。有效睡眠按起床日归档。只有区间时不计算睡眠时长。缺失与零分开。最近七天有至少三个有效夜晚才做均值比较。手环原始记录仍归 Band 管理。

应用私有 SQLite 保存作息、日程和明确的反馈。没有操作即为未知。健康卡只提供一般生活参考，不能用于诊断、开药或判断疾病。睡眠差值、任务长度与短休次数属于应用可调整的排程策略，未经临床验证。

## 本地排程与 AI

Rust 读取结构化设置，先排固定时段和会议，再检查通勤、净工时与个人要求，在剩余空档安排用餐、短休、活动、休息和睡前准备。允许多种节奏时，默认使用本地建议。Kotlin 负责 Android 界面、本地记录、权限、定时提醒、已过去区间的保留、模型请求以及把选择映射回本地候选。

在“档案 → OpenCode Go”可先预览外发请求，再输入本人 API Key。密钥使用 Android Keystore 中的本地密钥加密。接入 [OpenCode Go Decision](https://opencode.ai/docs/console/go) 的 Jev 选择接口，格式参照 [TypeSafe Choice](https://docs.typesafe.ai/primitives/choice)。有密钥且存在不同的可行方案时才请求。仅发送可选时间、状态与睡眠变化标签、反馈计数和部分知识摘要，不发送原始健康记录、个人计划名称、应用名单或输入原话。服务方可能保留请求，需自行确认所选服务的隐私条款。模型超时、返回无效候选时继续本地排程。

## 设计参考

- [TimePlanner](https://github.com/v1tzor/TimePlanner) 按日展示时间轴，启动后恢复定时安排。日序默认定位到当前时段。
- [Stretchly](https://github.com/hovancik/stretchly) 为短休提供延后或跳过入口。日序将远眺、起身及允许的饮水建议合进同一条提醒。
- [Horolog](https://github.com/ujjwalredd/horolog) 强调增量调整。日序将工作间歇锚定到班次，避免新增一场会议或推迟一次休息把整天拖后。

以上为交互和调度思路参考。界面、矢量图标、计划引擎均在本项目实现。通用知识卡和出处在 [knowledge.json](app/src/main/assets/knowledge.json) 中。

## 构建

需要 JDK 17、Android SDK 35、NDK 27、Python 3 与稳定版 Rust。设置 `JAVA_HOME`、`ANDROID_HOME`、`ANDROID_NDK_HOME`，确保 cargo 和 python 在 PATH 中。Gradle 自动调用 [native.py](tools/native.py) 编译 arm64-v8a 与 x86_64 两个目标。最低支持 Android 8.0。

~~~powershell
rustup target add aarch64-linux-android x86_64-linux-android
cargo test --manifest-path core/Cargo.toml --locked
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
~~~

使用空白测试模拟器运行 `connectedDebugAndroidTest`。测试覆盖读数语义、JNI 排程、冲突、延后、跨天与本地保存。完整跨应用联调另需 Band 测试包，真实耗电和提醒准时性需在目标手机确认。

## 发布约定

Android 版本名使用 `主版本.次版本.修订号`，后两段各为 0–99。自 0.2.0 起版本代码为 `主版本 × 10000 + 次版本 × 100 + 修订号`。GitHub Actions 在 main 上运行 Rust、Android 单元测试、Lint 和模拟器测试，并构建未签名的 Release APK。签名密钥保留在发布者本机。发布者在本地签名后将 APK 与对应的 SHA-256 文件上传至同一提交的正式版，例如 `v0.2.0` 和 `Dayplan-v0.2.0.apk`。草稿和预发布版本不会触发应用内更新。

维护发布签名时保留原签名谱系中的已安装数据和签名级权限继承。发布前检查从旧测试版覆盖安装的路径，确认 AndroidX 的应用内部广播权限没有冲突，并验证新包能读取已授权的 Band 摘要。
