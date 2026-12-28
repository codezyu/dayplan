# 日序排程库

`dayplan-scheduler` 的输入是结构化作息、调整项、知识卡、时间与观察值，输出是观测统计或排程。它不读取系统时钟、Android 权限、数据库和网络。上层 [JNI 适配器](../src/lib.rs) 负责解析 JSON 和载入知识卡。

| 模块 | 职责 |
| --- | --- |
| [body](src/body/mod.rs) | 处理运动区间、心率采样背景和排程指令，见[观测与 AI 分析](BODY.md) |
| [state](src/state.rs) | 按单项有效历史计算变化，输出各项参照值、个人波动和趋势 |
| [similar](src/similar.rs) | 按日期匹配相似时段，分别汇总明确的体感、提醒反馈和效果 |
| [hydration](src/wellbeing/hydration.rs) | 按相似日统计间隔和时间分布，交给模型判断 |
| [calendar](src/calendar.rs) | 根据本地日期、放假调休通知、个人申报和周作息判断全天工作、休息或指定加班时段 |
| [wellbeing](src/wellbeing/mod.rs) | 分别计算用屏时间、饮食同期参照值、已到用餐时段和已确认餐次 |
| [pace](src/pace.rs) | 结合当天修正、状态和已记录的短休反馈，决定本地首选节奏 |
| [model](src/model.rs) 和 [knowledge](src/knowledge.rs) | 定义输入与输出，按已知条件匹配知识卡 |
| [slots](src/slots.rs) 和 [work](src/work.rs) | 占用与空档、固定事件、通勤、工作窗口、净工时和短休 |
| [routine](src/routine.rs)、[midday](src/midday.rs)、[activities](src/activities.rs) | 起居、午餐与午休、个人计划、消息和活动 |
| [candidates](src/candidates.rs) | 过滤冲突、合并实际安排相同的候选，返回本地选择 |
| [relocate](src/relocate.rs) | 检查可移动项的起止时间，只使用空档和原时段，保留原时长及其余固定项 |
| [replan](src/replan.rs) 和 [feedback](src/feedback.rs) | 保留已过去的区间，处理完成、跳过与延后 |

## 对比方法

调用方以本地日期为准，传入当天和此前 28 天的摘要。各项单独取样，前 28 天满 7 个有效日才使用长期参照，否则要求前 7 天至少有 3 个有效日。缺失值不补零，0 是有效记录。只用有分期依据的主睡眠时长，起止时间不参与推算。

本地统计不输出身体结论。统一提示词和 AI 输出校验见 [AiSettings.kt](../../app/src/main/java/com/codezyu/dayplan/AiSettings.kt) 和 [Coverage.kt](../../app/src/main/java/com/codezyu/dayplan/Coverage.kt)。模型提出的时间调整仍须通过工作窗口、固定时段和净工时校验。

## 测试

在仓库根目录执行 `cargo test --locked --manifest-path core/Cargo.toml -p dayplan-scheduler` 测试独立库，执行 `cargo test --locked --manifest-path core/Cargo.toml --workspace` 同时检查 JSON 接口、完整日程、候选及反馈。
