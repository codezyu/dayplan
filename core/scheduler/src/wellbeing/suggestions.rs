use super::{Amount, Exposure, Input};
use crate::model::{Block, Kind};
use serde::Serialize;

pub(super) fn is_meal(k: Kind) -> bool {
    matches!(k, Kind::Breakfast | Kind::Lunch | Kind::Dinner)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Advice {
    pub block_id: String,
    pub at: i32,
    pub title: String,
    pub reason: String,
    pub evidence: &'static str,
}

// Anchor actions to real time in an existing block. Never interrupt a meeting,
// manufacture extra work breaks, or schedule during the protected midday rest.
pub(super) fn assign(
    input: &Input,
    exposure: &Exposure,
    water: &Amount,
    energy: &Amount,
    eligible: &std::collections::HashSet<String>,
    body: &crate::body::Assessment,
) -> Vec<Advice> {
    let now = input.now_seconds / 60;
    let mut next = vec![];
    if now < input.profile.wake
        || input
            .plan
            .items
            .iter()
            .any(|b| b.kind == Kind::Sleep && b.start <= now && now < b.end)
    {
        return next;
    }
    let movement = eligible.contains("M01") && !input.no_exercise;
    let available: Vec<_> = input
        .plan
        .items
        .iter()
        .filter(|b| b.end > now && !input.done.contains(&b.id))
        .collect();
    let break_slot = available.iter().copied().find(|b| {
        matches!(b.kind, Kind::Pause | Kind::Free | Kind::Move) && b.end - b.start.max(now) >= 2
    });
    let meal = available.iter().copied().find(|b| is_meal(b.kind));
    let add = |next: &mut Vec<Advice>, b: &Block, title: &str, reason: String, evidence| {
        next.push(Advice {
            block_id: b.id.clone(),
            at: b.start.max(now),
            title: title.into(),
            reason,
            evidence,
        });
    };
    let need = &body.regulation;
    let current = available.iter().copied().find(|b| b.start <= now);
    if need.hold_activity {
        if let Some(slot) = available.iter().copied().find(|b| {
            matches!(
                b.kind,
                Kind::Pause | Kind::Free | Kind::Move | Kind::Work | Kind::Wind
            )
        }) {
            add(
                &mut next,
                slot,
                "先放缓节奏，留点时间休息",
                "根据你刚才记录的感受，暂不增加可选活动。".into(),
                "",
            );
        }
        return next;
    }
    let quiet_now =
        current.filter(|b| matches!(b.kind, Kind::Work | Kind::Free | Kind::Pause | Kind::Move));
    if need.recover_until.is_some_and(|end| end > now) {
        if let Some(b) = quiet_now {
            add(
                &mut next,
                b,
                "先放缓节奏，留出恢复时间",
                "近期有运动记录，暂不叠加新的活动。".into(),
                "M01",
            );
        }
    }
    // A short change of focus does not stand in for a cognitive break.
    if exposure.visual_minutes >= 20 && !need.offscreen && eligible.contains("W02") {
        if let Some(b) = quiet_now.filter(|b| b.kind == Kind::Work || b.kind == Kind::Free) {
            add(
                &mut next,
                b,
                "移开视线，看看远处",
                format!(
                    "眼睛已连续用屏约 {} 分钟，切换设备也会继续用眼。",
                    exposure.visual_minutes
                ),
                "W02",
            );
        }
    }
    if let Some(b) = break_slot {
        if need.mental_rest || need.offscreen || need.move_break {
            let reason = if body.recent_motion {
                "近期有活动记录，这一段优先让眼睛和精神休息。".into()
            } else if need.offscreen {
                format!(
                    "本段用屏约 {} 分钟，近两小时共 {} 分钟。",
                    exposure.recent_minutes, exposure.last_two_hours
                )
            } else {
                "今天适合短一些的专注时段，休息时先不处理消息。".into()
            };
            if movement && need.move_break {
                add(&mut next, b, "离屏，起身走两分钟", reason, "M01")
            } else if eligible.contains("W02") {
                add(&mut next, b, "暂时离屏，看看远处", reason, "W02")
            }
        }
    }
    if need.offscreen
        && break_slot.is_none_or(|slot| slot.start > now + 5)
        && eligible.contains("W02")
    {
        if let Some(b) = quiet_now.filter(|b| b.kind == Kind::Work) {
            add(
                &mut next,
                b,
                "先抬眼远眺，暂停看手机",
                "固定工时内还没有完整的休息空档。".into(),
                "W02",
            )
        }
    }
    if let Some(b) = meal {
        if b.start <= now + 45 || need.food {
            let why = if energy.below_usual {
                "已记摄入低于平常同一时段，可能有漏记。"
            } else {
                "按今天预留的用餐时间安排。"
            };
            add(
                &mut next,
                b,
                &format!("留好{}时间", b.title),
                why.into(),
                "N01",
            )
        }
    }
    if need.water && eligible.contains("N02") {
        if let Some(b) = available.iter().copied().find(|b| {
            is_meal(b.kind)
                || matches!(
                    b.kind,
                    Kind::Free | Kind::Pause | Kind::Move | Kind::Work | Kind::Extra | Kind::Goal
                )
        }) {
            let why = if water.below_usual {
                "已记饮水少于平常同一时段。"
            } else {
                "距离上次记录或起床已满两小时。"
            };
            add(&mut next, b, "如果还没喝水，喝几口水", why.into(), "N02");
        }
    }
    if need.quiet {
        if let Some(b) = quiet_now.or(break_slot) {
            add(
                &mut next,
                b,
                "暂停音乐，安静一会儿",
                format!("这段已播放约 {} 分钟，没有音量读数。", exposure.music_bout),
                "A01",
            )
        }
    }
    if need.protect_sleep && input.profile.night() - now <= 180 {
        if let Some(b) = available.iter().copied().find(|b| b.kind == Kind::Wind) {
            add(
                &mut next,
                b,
                "保留睡前放松时间",
                "昨晚睡眠偏短，今晚减少临睡前的刺激。".into(),
                "S02",
            )
        }
    }
    if next.is_empty() {
        if let Some(b) = available.iter().copied().find(|b| {
            b.kind == Kind::Pause || (b.kind == Kind::Move && movement && !body.recent_motion)
        }) {
            if b.kind == Kind::Pause {
                add(
                    &mut next,
                    b,
                    "离屏休息，看看远处",
                    "在下一次短休切换视线，打断连续用屏。".into(),
                    "W01",
                )
            } else {
                add(
                    &mut next,
                    b,
                    "按自己的节奏走一走",
                    "利用计划里的活动时间换换姿势。".into(),
                    "M01",
                )
            }
        }
    }
    for a in &mut next {
        if !eligible.contains(a.evidence) {
            a.evidence = ""
        }
    }
    next.sort_by_key(|a| a.at);
    next
}
