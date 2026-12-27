# 日序排程库

`dayplan-scheduler` 的输入是结构化作息、调整项、知识卡、时间与观察值，输出是状态估计或排程。它不读取系统时钟、Android 权限、数据库和网络。上层 [JNI 适配器](../src/lib.rs) 负责解析 JSON 和载入知识卡。

| 模块 | 职责 |
| --- | --- |
| [state](src/state.rs) | 按单项有效历史计算变化，输出状态、原因及睡眠参照值 |
| [pace](src/pace.rs) | 结合当天修正、状态和已记录的短休反馈，决定本地首选节奏 |
| [model](src/model.rs) 和 [knowledge](src/knowledge.rs) | 定义输入与输出，按已知条件匹配知识卡 |
| [slots](src/slots.rs) 和 [work](src/work.rs) | 占用与空档、固定事件、通勤、工作窗口、净工时和短休 |
| [routine](src/routine.rs)、[midday](src/midday.rs)、[activities](src/activities.rs) | 起居、午餐与午休、个人计划、消息和活动 |
| [candidates](src/candidates.rs) | 过滤冲突、合并实际安排相同的候选，返回本地选择 |
| [replan](src/replan.rs) 和 [feedback](src/feedback.rs) | 保留已过去的区间，处理完成、跳过与延后 |

## 对比方法

调用方以本地日期为准，传入当天和此前 7 天的摘要。每项至少有 3 天有效历史才参与比较。缺失值不补零，0 是有效记录。只用有分期依据的主睡眠时长，起止时间不参与推算。

- 主睡眠比近期均值少超过 30 分钟时，直接建议舒缓节奏。清醒时长高于历史范围也计入睡眠变化。
- 静息心率或睡眠心率高于历史范围、HRV 低于历史范围，这些变化合计只算一类。
- 压力高于个人历史范围计一类。步数、设备明确给出的活动分钟或活动消耗高于各自历史范围合计只算一类。当天尚未结束，低累计量不能说明活动不足。

除短睡眠外，出现至少两类变化才优先放缓。仅一类变化时展示原因。没有可比数据时保留未知状态。血氧、午睡和各睡眠分期时长只用于展示。以上是日程偏好规则，不能用于诊断。

## 测试

在仓库根目录执行 `cargo test --locked --manifest-path core/Cargo.toml -p dayplan-scheduler` 测试独立库，执行 `cargo test --locked --manifest-path core/Cargo.toml --workspace` 同时检查 JSON 接口、完整日程、候选及反馈。
