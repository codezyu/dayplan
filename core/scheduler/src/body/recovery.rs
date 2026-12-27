//! Sleep, hydration and food. Intake data describe a log, not a diagnosed deficit.
use super::{domain, Domain, Priority::*};
use super::{Amount, Input, Regulation};
fn reference(value: &Amount, unit: &str, unknown: &str) -> String {
    let mut logged = match (value.estimate_low, value.estimate_high, value.recorded) {
        (Some(l), Some(h), _) if l == h => format!("含餐食估算，今天约 {l} {unit}"),
        (Some(l), Some(h), _) => format!("含餐食估算，今天约 {l}–{h} {unit}"),
        (_, _, Some(n)) => format!("今天已记 {n} {unit}"),
        _ if value.unquantified => format!("已记录{unknown}"),
        _ => "今天还没有可核对的记录".into(),
    };
    if value.unquantified && (value.recorded.is_some() || value.estimate_high.is_some()) {
        logged.push_str(&format!("，另有{unknown}"))
    }
    match value.typical {
        Some(m) => format!(
            "{logged}，此前 {} 天同一时刻中位数为 {m} {unit}。",
            value.samples
        ),
        None => format!("{logged}，可比较的历史不足 3 天。"),
    }
}
pub(super) fn evaluate(
    input: &Input,
    water: &Amount,
    food: &Amount,
    sleep_short: bool,
    policy: &mut Regulation,
    hydration: &crate::wellbeing::Hydration,
) -> [Domain; 3] {
    let bio = &input.physiology;
    let minute = input.now_seconds / 60;
    let water_due = hydration.next.is_some_and(|at| minute >= at);
    let mut sleep = match (bio.sleep_minutes, bio.sleep_delta) {
        (Some(n), Some(0)) => format!("主睡眠 {} 小时 {} 分钟，与近期中位数相同。", n / 60, n % 60),
        (Some(n), Some(delta)) => format!(
            "主睡眠 {} 小时 {} 分钟，比个人近期中位数{} {} 分钟。",
            n / 60,
            n % 60,
            if delta < 0 { "少" } else { "多" },
            delta.abs()
        ),
        (Some(n), None) => format!("主睡眠 {} 小时 {} 分钟，个人参照尚不足。", n / 60, n % 60),
        _ => "缺少有分期依据的主睡眠记录。".into(),
    };
    let below_reference =
        input.profile.age == "ADULT" && bio.sleep_minutes.is_some_and(|m| m < 420);
    if below_reference {
        sleep.push_str("低于所选年龄段的 7 小时参考。")
    }
    let sleep_need = domain(
        "SLEEP",
        "睡眠恢复",
        if sleep_short {
            Next
        } else if bio.sleep_minutes.is_some() {
            Recorded
        } else {
            Unknown
        },
        if sleep_short {
            "留出恢复时间"
        } else if bio.sleep_minutes.is_some() {
            "已有睡眠记录"
        } else {
            "睡眠未知"
        },
        sleep,
        "保留睡前收尾，避免让额外活动挤占休息。",
        if below_reference { "S01" } else { "S02" },
    );
    let water_need = domain(
        "WATER",
        "水分补给",
        if water_due {
            Next
        } else if water.recorded.is_some() || water.unquantified {
            Recorded
        } else {
            Unknown
        },
        if water_due {
            "可以留意饮水"
        } else if water.recorded.is_some() || water.unquantified {
            "已有饮水记录"
        } else {
            "水量未知"
        },
        format!(
            "{}{}",
            reference(water, "毫升", "量未知的饮水"),
            hydration.reason
        ),
        if water_due {
            "若还没喝水，方便时喝几口。"
        } else {
            "记录量不代表体内含水状态，不推算缺水量。"
        },
        "N02",
    );
    let energy_need = domain(
        "FUEL",
        "能量补给",
        if food.below_usual {
            Watch
        } else if food.recorded.is_some() || food.estimate_high.is_some() || food.unquantified {
            Recorded
        } else {
            Unknown
        },
        if food.below_usual {
            "记录少于平常"
        } else if food.unquantified {
            "热量待补充"
        } else if food.estimate_high.is_some() {
            "含餐食估算"
        } else if food.recorded.is_some() {
            "已有进食记录"
        } else {
            "摄入未知"
        },
        reference(food, "千卡", "未估算食物"),
        "保留正常餐点。摄入记录可能不全，不能按运动消耗推算应补吃的量。",
        "N01",
    );
    policy.water = water_due;
    policy.food = food.below_usual;
    policy.protect_sleep = sleep_short;
    [sleep_need, water_need, energy_need]
}
