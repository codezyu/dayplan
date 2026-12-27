//! Identify the context and freshness of a sample before showing it.
use super::{clock, Observations, ACTIVE_RECOVERY, FRESH};
use super::{domain, Domain, Priority::*};
pub(super) fn interpret(
    bio: &Observations,
    now: i32,
    cardiac_change: bool,
) -> (Domain, &'static str) {
    let event_age = |at: Option<i32>| at.filter(|&t| t >= 0 && t <= now).map(|t| now - t);
    let sessions = bio.workouts.as_deref().unwrap_or_default();
    // A pulse sample is not a resting measurement. Classify the sample using
    // time overlap only; it never contributes a second vote to mental strain.
    let pulse_context = match bio.pulse_at.filter(|_| bio.pulse.is_some()) {
        Some(t) if sessions.iter().any(|&(a, b)| a <= t && t < b) => "运动时采样",
        Some(t)
            if sessions
                .iter()
                .any(|&(_, b)| t >= b && t - b < ACTIVE_RECOVERY) =>
        {
            "运动后采样"
        }
        Some(t) if bio.last_step_at.is_some_and(|s| (s - t).abs() <= 5 * 60) => "接近步数记录",
        Some(_) => "测量时活动未知",
        None => "无带时间的心率",
    };
    let pulse = match (bio.pulse, bio.pulse_at, event_age(bio.pulse_at)) {
        (Some(rate), Some(t), Some(age)) => format!(
            "{} 在 {} 测得 {} 次/分，{}。{}",
            bio.pulse_source,
            clock(t),
            rate,
            pulse_context,
            if age > FRESH {
                "距现在超过 15 分钟，仅供回看。"
            } else {
                ""
            }
        ),
        _ => "".into(),
    };
    let resting = match (bio.rest_hr, crate::state::median(&bio.rest_history)) {
        (Some(hr), Some(m)) => format!("静息 {hr} 次/分，近期中位数 {m}。"),
        (Some(hr), _) => format!("静息 {hr} 次/分，参照记录不足。"),
        _ => String::new(),
    };
    let rest_known = bio.rest_hr.is_some() || bio.sleep_hr.is_some() || bio.hrv.is_some();
    let heart_state = if cardiac_change {
        "相对平常有变化"
    } else if pulse.is_empty() && !rest_known {
        "缺少记录"
    } else if pulse.is_empty() {
        "仅有日摘要"
    } else if event_age(bio.pulse_at).is_some_and(|s| s > FRESH) {
        "仅作历史参考"
    } else {
        pulse_context
    };
    let mut heart_basis = pulse + &resting;
    if let Some(n) = bio.sleep_hr {
        heart_basis.push_str(&format!("睡眠心率 {n} 次/分。"))
    }
    if let Some(n) = bio.hrv {
        heart_basis.push_str(&format!("手环 HRV {n} 毫秒。"))
    }
    if heart_basis.is_empty() {
        heart_basis = "没有心率采样，不据此判断身体状况。".into()
    }
    let heart = domain(
        "HEART",
        "心率与恢复",
        if cardiac_change {
            Watch
        } else if rest_known || bio.pulse.is_some() {
            Recorded
        } else {
            Unknown
        },
        heart_state,
        heart_basis,
        "只比较相同状态的个人记录，不用运动心率推断静息或精神状态。",
        "H01",
    );
    (heart, pulse_context)
}
