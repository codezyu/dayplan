use super::{Amount, Exposure, Input};
use crate::{
    model::{Block, Kind},
    state::Status,
};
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
    if let Some(b) = break_slot {
        if (movement || eligible.contains("W02"))
            && (exposure.recent_minutes >= 50 || input.status == Status::Ease)
        {
            let why = if exposure.recent_minutes >= 50 {
                format!(
                    "这一段用屏约 {} 分钟，可能已坐了较久。",
                    exposure.recent_minutes
                )
            } else {
                "今天的恢复信号提示可以放慢节奏。".into()
            };
            if movement && !input.recent_motion {
                add(&mut next, b, "起身走两分钟，放松肩背", why, "M01")
            } else {
                add(
                    &mut next,
                    b,
                    "暂时离屏，看看远处",
                    if input.recent_motion {
                        "近期已有走动记录，可以让眼睛休息一下。".into()
                    } else {
                        why
                    },
                    "W02",
                )
            }
        }
    }
    if let Some(b) = meal {
        if b.start <= now + 45 || energy.below_usual {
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
    if eligible.contains("N02") {
        // Two hours is a prompt spacing preference, not a hydration requirement.
        let since = now - input.water.last_minute.unwrap_or(input.profile.wake);
        if since >= 120
            && (water.below_usual || water.recorded.is_none() || input.water.last_minute.is_some())
        {
            if let Some(b) = available.iter().copied().find(|b| {
                is_meal(b.kind) || matches!(b.kind, Kind::Free | Kind::Pause | Kind::Move)
            }) {
                let why = if water.below_usual {
                    "已记饮水少于平常同一时段。"
                } else {
                    "最近两小时没有新的饮水记录。"
                };
                add(&mut next, b, "如果还没喝水，喝几口水", why.into(), "N02")
            }
        }
    }
    if exposure.music_bout >= 60 {
        if let Some(b) = break_slot {
            add(
                &mut next,
                b,
                "暂停音乐，安静休息一会儿",
                format!(
                    "音乐已连续播放约 {} 分钟，未测量音量。",
                    exposure.music_bout
                ),
                "A01",
            )
        }
    }
    if next.is_empty() {
        if let Some(b) = available
            .iter()
            .copied()
            .find(|b| b.kind == Kind::Pause || (b.kind == Kind::Move && movement))
        {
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
