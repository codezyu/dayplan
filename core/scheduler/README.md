# 日序排程库

`dayplan-scheduler` 的输入是结构化作息、调整项、知识卡、时间与观察值，输出是状态估计或排程。它不读取系统时钟、Android 权限、数据库和网络。上层 [JNI 适配器](../src/lib.rs) 负责解析 JSON 和载入知识卡。

| 模块 | 职责 |
| --- | --- |
| [body](src/body/mod.rs) | 从观察估计身体负担，决定工作节奏、休息期限和运动后缓冲，见[研究与规则](BODY.md) |
| [state](src/state.rs) | 按单项有效历史计算变化，输出状态、原因及各项参照值、个人波动和趋势 |
| [similar](src/similar.rs) | 按日期匹配相似时段，分别汇总明确的体感、提醒反馈和效果 |
| [hydration](src/wellbeing/hydration.rs) | 用相似日饮水间隔、实际饮水事件和体感选择复查时机 |
| [calendar](src/calendar.rs) | 根据本地日期、放假调休通知、个人申报和周作息判断全天工作、休息或指定加班时段 |
| [wellbeing](src/wellbeing/mod.rs) | 分别计算用屏时间、饮食同期参照值、已到用餐时段和可执行的建议 |
| [pace](src/pace.rs) | 结合当天修正、状态和已记录的短休反馈，决定本地首选节奏 |
| [model](src/model.rs) 和 [knowledge](src/knowledge.rs) | 定义输入与输出，按已知条件匹配知识卡 |
| [slots](src/slots.rs) 和 [work](src/work.rs) | 占用与空档、固定事件、通勤、工作窗口、净工时和短休 |
| [reminders](src/body/reminders.rs) | 按近期记录计算饮水、用屏、走动、听歌和运动恢复的下次检查时刻 |
| [routine](src/routine.rs)、[midday](src/midday.rs)、[activities](src/activities.rs) | 起居、午餐与午休、个人计划、消息和活动 |
| [candidates](src/candidates.rs) | 过滤冲突、合并实际安排相同的候选，返回本地选择 |
| [relocate](src/relocate.rs) | 检查可移动项的起止时间，只使用空档和原时段，保留原时长及其余固定项 |
| [replan](src/replan.rs) 和 [feedback](src/feedback.rs) | 保留已过去的区间，处理完成、跳过与延后 |

## 对比方法

调用方以本地日期为准，传入当天和此前 28 天的摘要。各项单独取样，前 28 天满 7 个有效日才使用长期参照，否则要求前 7 天至少有 3 个有效日。缺失值不补零，0 是有效记录。只用有分期依据的主睡眠时长，起止时间不参与推算。

- 主睡眠比近期中位数少超过 30 分钟时，直接建议舒缓节奏。清醒时长超出个人波动范围也计入睡眠变化。
- 静息心率或睡眠心率超出近期上界、HRV 低于近期下界，这些变化合计只算一类。
- 压力高于个人近期上界计一类。步数、设备明确给出的活动分钟或活动消耗超出各自近期上界合计只算一类。当天尚未结束，低累计量不能说明活动不足。

除短睡眠外，出现至少两类变化才优先放缓。仅一类变化时展示原因。没有可比数据时保留未知状态。血氧、午睡和各睡眠分期时长只用于展示。以上是日程偏好规则，不能用于诊断。

## 从观察到行动

1. **用屏。** [Android 使用事件](https://developer.android.com/reference/android/app/usage/UsageEvents.Event) 提供可交互与锁屏状态。手机按解锁且亮屏的区间计时。电脑取工作标记为真的时段，先扣除本人明确说未使用电脑的区间，跨午夜的部分归实际发生日期。所有区间在本地午夜和当前时刻截断，排序合并后再计算分钟。两台设备同时使用只计一次。两次用屏之间离屏满 5 分钟就重开一段，未满 5 分钟的空档也不算用屏。连续 50 分钟后可在下一个空档提示离屏。参考 [HSE 屏幕工作间歇](https://www.hse.gov.uk/msd/dse/work-routine.htm) 和 [WHO 身体活动建议](https://www.who.int/news-room/fact-sheets/detail/physical-activity)。没有姿势传感器数据，不能从用屏直接判断坐姿。
2. **饮水与饮食。** 观察当日到现在的累计量。回看前 28 天，有当时的作息时按同类日和起床后进度截断，缺少作息时截到同一时刻。同类、同量的本机与平台记录，在 5 分钟内按一对一匹配。未配对的各笔分别累加。只用有明确数量且没有待估计记录的可比日建立中位数参照，沿用上述长期与短期窗口。今天有记录且低于排序后的下四分位附近才提示变化。漏记不表示没吃饭或没喝水。明确开启饮水提醒且年龄范围适用时，优先按相似间隔的中位数复查。资料不足时默认 120 分钟，已记饮水低于个人同期参照时提前到 90 分钟。水分还可能来自饮食，个体需要不同，参见 [CDC 饮水说明](https://www.cdc.gov/healthy-weight-growth/water-healthy-drinks/index.html)。
3. **能量。** 餐点时间只说明已预留用餐机会。Android 健康平台的食物能量、活动消耗与总消耗由卡换算为千卡，手环活动消耗沿用原单位。活动消耗不能替代全天总消耗。考虑到[穿戴设备能耗估计的误差](https://pubmed.ncbi.nlm.nih.gov/30194221/)，不据此诊断热量不足或生成补吃量。
4. **音乐。** 订阅[播放状态](https://developer.android.com/reference/android/media/session/MediaSessionManager)变化。至少一个被识别为音乐的会话播放时计时，同时播放也只计一次。连续一小时后合并安静休息建议，参见 [WHO 聆听建议](https://www.who.int/news-room/questions-and-answers/item/deafness-and-hearing-loss-safe-listening/)。不测分贝，不推断设备音量或听力损伤。
5. **安排。** 动作绑定实际计划条目的 ID 和时刻，跳过已完成条目、会议、固定工作、午休和睡眠。符合活动偏好且没有近期走动证据时才建议起身，已有活动记录时优先建议休息眼睛。用屏、聆听和饮水间隔均为排程参数，不是医学分界线。

## 测试

在仓库根目录执行 `cargo test --locked --manifest-path core/Cargo.toml -p dayplan-scheduler` 测试独立库，执行 `cargo test --locked --manifest-path core/Cargo.toml --workspace` 同时检查 JSON 接口、完整日程、候选及反馈。
