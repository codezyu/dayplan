//! Screen activities affect two systems with different recovery intervals.
//! Listening is independent, even when it overlaps a screen session.
use super::{domain, Domain, Priority::*};
use super::{Exposure, Input, Regulation, Signal, Status, EYE_CHECK, QUIET_AFTER, SCREEN_RELIEF};
pub(super) fn evaluate(
    input: &Input,
    x: &Exposure,
    recovery_low: bool,
    policy: &mut Regulation,
) -> [Domain; 3] {
    let minute = input.now_seconds / 60;
    let bio = &input.physiology;
    let stress_change = bio.signals.contains(&Signal::Stress);
    let focus = if recovery_low { 45 } else { 55 };
    let visual_due = x.visual_minutes >= SCREEN_RELIEF;
    let focus_due = x.recent_minutes >= focus;
    let dense = x.last_two_hours >= 110;
    let has_screen = x.screen_minutes > 0 || x.phone_minutes.is_some();
    let active_view = x.away_seconds.is_some_and(|gap| gap < 60);
    let eyes_watch = x.visual_minutes >= EYE_CHECK;
    let offscreen = visual_due || focus_due || (dense && active_view);
    let mental_rest = focus_due || dense || recovery_low;
    let due = if x.recent_minutes > 0 && active_view && input.profile.short {
        let mind_due = minute + focus - x.recent_minutes;
        let eyes_due = minute + SCREEN_RELIEF - x.visual_minutes;
        Some(mind_due.min(eyes_due))
    } else {
        None
    };
    let quiet = bio.music_active && x.music_bout >= QUIET_AFTER;
    let source = if x.phone_minutes.is_none() {
        "未计手机，电脑按工作推算"
    } else {
        "手机和工作用屏已合并去重"
    };
    let eyes = domain(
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
        } else if x.away_seconds.is_some_and(|gap| gap >= 60) {
            if x.phone_minutes.is_some() {
                "已有离屏间歇"
            } else {
                "计划有间歇"
            }
        } else if has_screen {
            "留意近距用眼"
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
    let report = match bio.report.as_str() {
        "ALERT" => Some("本人感觉清醒"),
        "TIRED" => Some("本人感觉累"),
        "SLEEPY" => Some("本人感到困倦"),
        "DISTRACTED" => Some("本人难以集中"),
        _ => None,
    };
    if let Some(label) = report {
        mind = format!("近期反馈 · {label}。{mind}");
    }
    let mind = domain(
        "MIND",
        "精神",
        if bio.report == "ALERT" {
            Recorded
        } else if focus_due || dense {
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
        if let Some(label) = report {
            label
        } else if focus_due || dense {
            "需要放松"
        } else if recovery_low {
            "宜放慢节奏"
        } else if stress_change {
            "压力记录偏高"
        } else if has_screen && x.recent_minutes > 0 {
            "持续用屏中"
        } else if has_screen {
            if x.phone_minutes.is_some() {
                "已有无屏间歇"
            } else {
                "计划有间歇"
            }
        } else if input.status == Status::Unknown {
            "依据不足"
        } else {
            "按日常节奏"
        },
        mind,
        "给自己一段不处理信息的休息，先别打开消息。",
        "B01",
    );
    let ears = domain(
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
    policy.light |= dense;
    policy.pause_by = due;
    policy.offscreen = offscreen;
    policy.mental_rest = mental_rest;
    policy.quiet = quiet;
    [eyes, mind, ears]
}
