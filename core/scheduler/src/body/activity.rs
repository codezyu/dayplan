//! A workout and a step sample carry different information. Only a time-bounded
//! workout supplies exercise duration and a subsequent recovery window.
use super::{clock, Exposure, Input, Regulation, Signal, ACTIVE_RECOVERY, FRESH, SCREEN_RELIEF};
use super::{domain, Domain, Priority::*};
use crate::wellbeing::exposure::union;
pub(super) struct Activity {
    pub domains: [Domain; 2],
    pub minutes: Option<i32>,
    pub recent: bool,
}
pub(super) fn evaluate(
    input: &Input,
    x: &Exposure,
    recovery_low: bool,
    cardiac_change: bool,
    policy: &mut Regulation,
) -> Activity {
    let bio = &input.physiology;
    let now = input.now_seconds;
    let has_screen = x.screen_minutes > 0 || x.phone_minutes.is_some();
    let event_age = |at: Option<i32>| at.filter(|&t| t >= 0 && t <= now).map(|t| now - t);
    let sessions = bio.workouts.as_deref().unwrap_or_default();
    let workouts = union(sessions.iter().copied(), now);
    let workout_minutes =
        (!workouts.is_empty()).then(|| workouts.iter().map(|(a, b)| b - a).sum::<i32>() / 60);
    let exercising = sessions.iter().any(|&(a, b)| a <= now && now < b);
    let recovery_end = workouts
        .last()
        .map(|s| s.1 + ACTIVE_RECOVERY)
        .filter(|&t| t > now);
    let post_workout = recovery_end.is_some();
    let recent_motion = input.recent_motion
        || post_workout
        || event_age(bio.last_step_at).is_some_and(|age| age <= FRESH);
    let activity_high = bio.signals.iter().any(|s| {
        matches!(
            s,
            Signal::Steps | Signal::ActiveMinutes | Signal::EnergyKcal
        )
    });
    let wants_movement = x.recent_minutes >= SCREEN_RELIEF || recovery_low;
    let move_break = wants_movement
        && !recent_motion
        && !activity_high
        && !input.no_exercise
        && input.profile.movement;
    let recovery = if exercising || post_workout {
        Now
    } else if activity_high {
        Next
    } else if input.steps.is_some() || workout_minutes.is_some() || bio.band_activity.is_some() {
        Recorded
    } else {
        Unknown
    };
    let mut activity = match (workout_minutes, bio.band_activity) {
        (Some(t), _) => format!("健康平台记录运动 {t} 分钟。"),
        (None, Some(t)) => format!("手环活动 {t} 分钟。"),
        _ => "未取得明确的运动起止。".into(),
    };
    if let Some(t) = input.steps {
        activity.push_str(&format!("今日 {t} 步。"))
    }
    if let Some(kcal) = input.active_kcal {
        activity.push_str(&format!("活动消耗约 {kcal} 千卡。"))
    }
    let exercise = domain(
        "EXERCISE",
        "运动与体力",
        recovery,
        if exercising {
            "运动中"
        } else if post_workout {
            "运动后放缓"
        } else if activity_high {
            "活动多于平常"
        } else if recovery == Unknown {
            "记录不足"
        } else {
            "已记录活动"
        },
        activity,
        if activity_high || post_workout {
            "先安排恢复，避免紧接着再安排运动。"
        } else {
            "结合今天的活动和恢复情况，选择舒适的活动量。"
        },
        "M01",
    );
    let mut posture = if recent_motion {
        "近期有活动迹象。".to_string()
    } else if has_screen {
        format!("这一段用屏约 {} 分钟，未确认是否坐着。", x.recent_minutes)
    } else {
        "暂无可参考的活动时段。".into()
    };
    if let Some(sec) = bio.last_step_at {
        posture.push_str(&format!("最近有步数在 {}。", clock(sec)))
    }
    if let Some(sec) = bio.activity_at {
        posture.push_str(&format!("手环活动采样至 {}。", clock(sec)))
    }
    let posture = domain(
        "POSTURE",
        "肩颈与活动",
        if move_break {
            Next
        } else if recent_motion || has_screen {
            Recorded
        } else {
            Unknown
        },
        if recent_motion {
            "已有活动迹象"
        } else if move_break {
            "适合换姿势"
        } else if has_screen {
            "留意固定姿势"
        } else {
            "体位未知"
        },
        posture,
        if move_break {
            "离开座位，按自己的节奏活动肩背。"
        } else {
            "用屏时长不代表久坐，步数也不能证明姿势。"
        },
        "M01",
    );
    policy.move_break = move_break;
    policy.recover_until = recovery_end.map(|v| (v + 59) / 60);
    policy.light |= activity_high && cardiac_change;
    Activity {
        domains: [exercise, posture],
        minutes: workout_minutes,
        recent: recent_motion,
    }
}
