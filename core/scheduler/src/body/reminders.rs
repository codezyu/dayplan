//! A future checkpoint is a request to reassess, never a claim that the need will persist.
use super::{Amount, Exposure, Input, Regulation, QUIET_AFTER, SCREEN_RELIEF};
use serde::Serialize;

#[derive(Serialize)]
pub struct Check {
    kind: &'static str,
    pub(super) at: i32,
    repeat: i32,
    reason: &'static str,
}

pub(super) fn drink(input: &Input, water: &Amount) -> Option<Check> {
    let p = &input.profile;
    if !p.water || p.age == "UNKNOWN" || input.hold_activity {
        return None;
    }
    let (repeat, reason) = if water.below_usual {
        (90, "饮水记录少于平常同一时段，届时再看有无新记录。")
    } else {
        (120, "从起床或最近饮水开始计时，已喝过就不再催。")
    };
    let last = input.water.last_minute.unwrap_or(p.wake).max(p.wake);
    Some(Check {
        kind: "WATER",
        at: last + repeat,
        repeat,
        reason,
    })
}

pub(super) fn next(
    input: &Input,
    x: &Exposure,
    water: &Amount,
    need: &Regulation,
    recent_motion: bool,
) -> Vec<Check> {
    let now = input.now_seconds / 60;
    let mut checks: Vec<Check> = drink(input, water).into_iter().collect();
    // A just-started work block has no elapsed exposure yet. Plan a check without
    // treating its future minutes as measurements.
    let starting_work = input.plan.items.iter().any(|b| b.work && b.start == now);
    let active = x.away_seconds.is_some_and(|n| n < 60);
    if input.profile.short && (active || starting_work) {
        let at = if need.offscreen && active {
            now
        } else {
            need.pause_by.unwrap_or(now + SCREEN_RELIEF)
        };
        checks.push(Check {
            kind: "SCREEN",
            at: at.max(now),
            repeat: SCREEN_RELIEF,
            reason: "结合连续用屏和当前精力。已离屏就取消。",
        });
        if input.profile.movement
            && input.profile.age != "UNKNOWN"
            && !input.no_exercise
            && !need.hold_activity
            && !recent_motion
            && (need.move_break || x.recent_minutes < SCREEN_RELIEF)
        {
            checks.push(Check {
                kind: "MOVEMENT",
                at: now + (SCREEN_RELIEF - x.recent_minutes).max(0),
                repeat: SCREEN_RELIEF,
                reason: "持续用屏且没有近期活动记录。走动后重新判断。",
            });
        }
    }
    if input.physiology.music_active && input.playing_seconds.is_some() {
        checks.push(Check {
            kind: "QUIET",
            at: now + (QUIET_AFTER - x.music_bout).max(0),
            repeat: QUIET_AFTER,
            reason: "按本次连续播放时长估计，暂停播放后取消。",
        });
    }
    if need.recover_until.is_some_and(|end| end > now)
        && !input
            .physiology
            .workouts
            .as_deref()
            .unwrap_or_default()
            .iter()
            .any(|&(a, b)| a <= input.now_seconds && input.now_seconds < b)
    {
        checks.push(Check {
            kind: "REST",
            at: now,
            repeat: super::ACTIVE_RECOVERY / 60,
            reason: "刚结束运动，留出恢复时间。",
        });
    }
    checks
}
