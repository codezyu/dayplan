//! Body-first state transitions. Observations describe the past. The regulation
//! is evaluated before any choice of future work blocks or optional activity.
mod schedule;
use crate::{
    state::{Signal, Status},
    wellbeing::{
        exposure::{union, Exposure},
        intake::Amount,
        Input,
    },
};
pub(crate) use schedule::regulate;
use serde::{Deserialize, Serialize};

// Product planning intervals, not clinical thresholds or calibrated fatigue scores.
const EYE_CHECK: i32 = 20;
const SCREEN_RELIEF: i32 = 50;
const QUIET_AFTER: i32 = 60;
const FRESH: i32 = 15 * 60;
const ACTIVE_RECOVERY: i32 = 15 * 60;

#[derive(Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Observations {
    pub sleep_minutes: Option<i32>,
    pub sleep_delta: Option<i32>,
    pub rest_hr: Option<i32>,
    pub sleep_hr: Option<i32>,
    pub rest_history: Vec<i32>,
    pub stress: Option<i32>,
    pub hrv: Option<i32>,
    pub pulse: Option<i32>,
    pub pulse_at: Option<i32>,
    pub pulse_source: String,
    pub last_step_at: Option<i32>,
    pub activity_at: Option<i32>,
    pub workouts: Option<Vec<(i32, i32)>>,
    pub band_activity: Option<i32>,
    pub signals: Vec<Signal>,
    pub energy: String,
    pub music_active: bool,
    pub music_covered: bool,
    pub sedentary_interrupted: bool,
}

// Every option and the local fallback must respect this same output.
#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub struct Regulation {
    pub light: bool,
    pub pause_by: Option<i32>,
    pub recover_until: Option<i32>,
    pub offscreen: bool,
    pub mental_rest: bool,
    pub quiet: bool,
    pub move_break: bool,
    pub water: bool,
    pub food: bool,
    pub protect_sleep: bool,
}

#[derive(Serialize, Debug, PartialEq, Eq, PartialOrd, Ord, Clone, Copy)]
#[serde(rename_all = "UPPERCASE")]
pub enum Priority {
    Now,
    Next,
    Watch,
    Recorded,
    Unknown,
}

#[derive(Serialize)]
pub struct Domain {
    pub id: &'static str,
    pub name: &'static str,
    pub priority: Priority,
    pub state: &'static str,
    pub basis: String,
    pub action: &'static str,
    pub evidence: &'static str,
}
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Assessment {
    pub domains: Vec<Domain>,
    pub regulation: Regulation,
    pub workout_minutes: Option<i32>,
    pub pulse_context: &'static str,
    pub recent_motion: bool,
}

fn median(raw: &[i32]) -> Option<i32> {
    let mut days = raw.iter().copied().take(7).collect::<Vec<_>>();
    if days.len() < 3 {
        return None;
    }
    days.sort_unstable();
    Some((days[(days.len() - 1) / 2] + days[days.len() / 2]) / 2)
}
fn clock(sec: i32) -> String {
    format!("{:02}:{:02}", sec / 3600, sec / 60 % 60)
}
fn reference(value: &Amount, unit: &str) -> String {
    let logged = value.recorded.map_or("今天还没有可核对的记录".into(), |n| {
        format!("今天已记 {n} {unit}")
    });
    match value.typical {
        Some(m) => format!(
            "{logged}，此前 {} 天同一时刻中位数为 {m} {unit}。",
            value.samples
        ),
        None => format!("{logged}，可比较的历史不足 3 天。"),
    }
}

pub fn assess(input: &Input, x: &Exposure, water: &Amount, food: &Amount) -> Assessment {
    use Priority::*;
    let now = input.now_seconds;
    let minute = now / 60;
    let bio = &input.physiology;
    let mut domains = Vec::new();
    let mut add = |id, name, priority, state, basis, action, evidence| {
        domains.push(Domain {
            id,
            name,
            priority,
            state,
            basis,
            action,
            evidence,
        })
    };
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
        || bio.sedentary_interrupted
        || post_workout
        || event_age(bio.last_step_at).is_some_and(|age| age <= FRESH);
    let activity_high = bio.signals.iter().any(|s| {
        matches!(
            s,
            Signal::Steps | Signal::ActiveMinutes | Signal::EnergyKcal
        )
    });
    let cardiac_change = bio
        .signals
        .iter()
        .any(|s| matches!(s, Signal::RestingHr | Signal::NightHr | Signal::Hrv));
    let stress_change = bio.signals.contains(&Signal::Stress);
    let sleep_short = bio.signals.contains(&Signal::ShortSleep)
        || (input.profile.age == "ADULT" && bio.sleep_minutes.is_some_and(|m| m < 420));
    let recovery_low = input.status == Status::Ease || sleep_short || bio.energy == "TIRED";
    let focus = if recovery_low { 45 } else { 55 };
    let visual_due = x.visual_minutes >= SCREEN_RELIEF;
    let focus_due = x.recent_minutes >= focus;
    let dense = x.last_two_hours >= 110;
    let has_screen = x.screen_minutes > 0 || x.phone_minutes.is_some();
    let active_view = x.away_seconds.is_some_and(|gap| gap < 60);
    let eyes_watch = x.visual_minutes >= EYE_CHECK;
    let offscreen = visual_due || focus_due || (dense && active_view);
    let mental_rest = focus_due || dense || recovery_low;
    let due = if x.recent_minutes > 0 && input.profile.short {
        let mind_due = minute + focus - x.recent_minutes;
        let eyes_due = minute + SCREEN_RELIEF - x.visual_minutes;
        Some(mind_due.min(eyes_due))
    } else {
        None
    };
    let quiet = bio.music_active && x.music_bout >= QUIET_AFTER;
    let wants_movement = x.recent_minutes >= SCREEN_RELIEF || recovery_low;
    let move_break = wants_movement
        && !recent_motion
        && !activity_high
        && !input.no_exercise
        && input.profile.movement;
    let water_due = input.profile.water
        && input.profile.age != "UNKNOWN"
        && minute >= input.profile.wake
        && minute - input.water.last_minute.unwrap_or(input.profile.wake) >= 120;
    let recovery = if exercising || post_workout {
        Now
    } else if activity_high {
        Next
    } else if input.steps.is_some() || workout_minutes.is_some() || bio.band_activity.is_some() {
        Recorded
    } else {
        Unknown
    };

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
            "{} {} 次/分，{}，{}{}。",
            clock(t),
            rate,
            pulse_context,
            bio.pulse_source,
            if age > FRESH {
                "历史记录"
            } else {
                "近期记录"
            }
        ),
        _ => "".into(),
    };
    let resting = match (bio.rest_hr, median(&bio.rest_history)) {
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
    add(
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

    let source = if x.phone_minutes.is_none() {
        "未计手机，电脑按工作推算"
    } else {
        "手机和工作用屏已合并去重"
    };
    add(
        "EYES",
        "眼睛",
        if visual_due {
            Now
        } else if eyes_watch {
            Next
        } else if has_screen {
            Recorded
        } else {
            Unknown
        },
        if visual_due {
            "需要离屏"
        } else if eyes_watch {
            "适合远眺"
        } else if has_screen {
            "留意近距离用眼"
        } else {
            "暂无用屏依据"
        },
        if has_screen {
            format!(
                "本段约 {} 分钟，今天共 {} 分钟。{source}。",
                x.visual_minutes, x.screen_minutes
            )
        } else {
            format!("目前没有已知用屏时段。{source}。")
        },
        "把视线从屏幕移到远处，放松眨眼。换到手机仍算用眼。",
        "W02",
    );

    let mut mind = if has_screen {
        format!(
            "近两小时用屏 {} 分钟，本段约 {} 分钟。",
            x.last_two_hours, x.recent_minutes
        )
    } else {
        "缺少用屏记录。".into()
    };
    if let Some(n) = bio.stress {
        mind.push_str(&format!("当天压力均值 {n}。"))
    }
    if recovery_low {
        mind.push_str("恢复线索提示今天适合短一些的工作段。")
    }
    add(
        "MIND",
        "精神",
        if focus_due || dense {
            Now
        } else if recovery_low {
            Next
        } else if stress_change {
            Watch
        } else if !has_screen && input.status == Status::Unknown {
            Unknown
        } else {
            Recorded
        },
        if focus_due || dense {
            "需要放松"
        } else if recovery_low {
            "宜放慢节奏"
        } else if stress_change {
            "压力记录偏高"
        } else if has_screen {
            "关注持续专注"
        } else if input.status == Status::Unknown {
            "依据不足"
        } else {
            "按日常节奏"
        },
        mind,
        "给自己一段不处理信息的休息，先别打开消息。",
        "B01",
    );

    add(
        "EARS",
        "耳朵",
        if quiet {
            Now
        } else if bio.music_active && x.music_bout >= 50 {
            Next
        } else if !bio.music_covered && x.music_minutes.is_none() {
            Unknown
        } else {
            Recorded
        },
        if quiet {
            "需要安静间歇"
        } else if bio.music_active {
            "正在聆听"
        } else if bio.music_covered {
            "未检测到播放"
        } else if x.music_minutes.is_some() {
            "仅有部分记录"
        } else {
            "未接入播放状态"
        },
        if let Some(n) = x.music_minutes {
            format!(
                "已识别播放 {n} 分钟，本段 {} 分钟。没有声压或实际佩戴数据。",
                x.music_bout
            )
        } else {
            "只有授权后可识别的音乐会话才计时。".into()
        },
        "暂停播放，给耳朵一段安静时间。仅闭眼不会减少听觉暴露。",
        "A01",
    );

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
    add(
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
    add(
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

    let sleep = match (bio.sleep_minutes, bio.sleep_delta) {
        (Some(n), Some(delta)) => format!(
            "主睡眠 {} 小时 {} 分钟，比个人近期均值{} {} 分钟。",
            n / 60,
            n % 60,
            if delta < 0 { "少" } else { "多" },
            delta.abs()
        ),
        (Some(n), None) => format!("主睡眠 {} 小时 {} 分钟，个人参照尚不足。", n / 60, n % 60),
        _ => "缺少有分期依据的主睡眠记录。".into(),
    };
    add(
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
        "S02",
    );
    add(
        "WATER",
        "水分补给",
        if water_due {
            Next
        } else if water.recorded.is_some() {
            Recorded
        } else {
            Unknown
        },
        if water_due {
            "可以留意饮水"
        } else if water.recorded.is_some() {
            "已有饮水记录"
        } else {
            "水量未知"
        },
        reference(water, "毫升"),
        if water_due {
            "若还没喝水，方便时喝几口。"
        } else {
            "记录量不代表体内含水状态，不推算缺水量。"
        },
        "N02",
    );
    add(
        "FUEL",
        "能量补给",
        if food.below_usual {
            Watch
        } else if food.recorded.is_some() {
            Recorded
        } else {
            Unknown
        },
        if food.below_usual {
            "记录少于平常"
        } else if food.recorded.is_some() {
            "已有进食记录"
        } else {
            "摄入未知"
        },
        reference(food, "千卡"),
        "保留正常餐点。摄入记录可能不全，不能按运动消耗推算应补吃的量。",
        "N01",
    );
    domains.sort_by_key(|d| d.priority);
    let regulation = Regulation {
        light: recovery_low || dense || activity_high && cardiac_change,
        pause_by: due,
        recover_until: recovery_end.map(|v| (v + 59) / 60),
        offscreen,
        mental_rest,
        quiet,
        move_break,
        water: water_due,
        food: food.below_usual,
        protect_sleep: sleep_short,
    };
    Assessment {
        domains,
        regulation,
        workout_minutes,
        pulse_context,
        recent_motion,
    }
}
