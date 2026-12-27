//! All intervals are half-open seconds of the same local civil day.
use crate::model::{Plan, DAY};
use serde::Serialize;

pub(super) type Span = (i32, i32);
const REST_SECONDS: i32 = 5 * 60;

pub(crate) fn union(spans: impl IntoIterator<Item = Span>, now: i32) -> Vec<Span> {
    let mut sorted: Vec<_> = spans
        .into_iter()
        .map(|(a, b)| (a.max(0), b.min(now)))
        .filter(|(a, b)| b > a)
        .collect();
    sorted.sort_unstable();
    let mut merged: Vec<Span> = vec![];
    for (a, b) in sorted {
        if let Some(last) = merged.last_mut() {
            if a <= last.1 {
                last.1 = last.1.max(b);
                continue;
            }
        }
        merged.push((a, b))
    }
    merged
}

fn seconds(spans: &[Span]) -> i32 {
    spans.iter().map(|(a, b)| b - a).sum()
}

fn minutes(spans: &[Span]) -> i32 {
    seconds(spans) / 60
}

fn window(spans: &[Span], now: i32, length: i32) -> i32 {
    let start = now - length * 60;
    spans
        .iter()
        .map(|&(a, b)| (b - a.max(start)).max(0))
        .sum::<i32>()
        / 60
}

// Brief gaps do not reset a screen bout, but their duration is not counted.
fn recent(spans: &[Span], now: i32, reset: i32) -> i32 {
    let mut until = now;
    let mut seconds = 0;
    for &(a, b) in spans.iter().rev() {
        if until - b >= reset {
            break;
        }
        seconds += b - a;
        until = a;
    }
    seconds / 60
}

fn computer(plan: &Plan, offset: i32) -> impl Iterator<Item = Span> + '_ {
    plan.items
        .iter()
        .filter(|b| b.work)
        .map(move |b| ((b.start + offset) * 60, (b.end + offset) * 60))
}

// An offline meeting still occupies work time. Only subtract from the computer proxy.
fn exclude(spans: Vec<Span>, away: &[Span]) -> Vec<Span> {
    let mut kept = Vec::new();
    for (mut start, end) in spans {
        for &(left, right) in away {
            if left >= end {
                break;
            }
            if right <= start {
                continue;
            }
            if left > start {
                kept.push((start, left))
            }
            start = start.max(right);
        }
        if start < end {
            kept.push((start, end))
        }
    }
    kept
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Exposure {
    pub computer_periods: Vec<Span>,
    pub computer_minutes: i32,
    pub phone_minutes: Option<i32>,
    pub overlap_minutes: Option<i32>,
    pub screen_minutes: i32,
    pub recent_minutes: i32,
    pub visual_minutes: i32,
    pub last_half_hour: i32,
    pub last_hour: i32,
    pub last_two_hours: i32,
    pub away_seconds: Option<i32>,
    pub music_minutes: Option<i32>,
    pub music_bout: i32,
}
pub(super) fn estimate(input: &super::Input) -> Exposure {
    let now = input.now_seconds;
    let pc = union(
        computer(&input.plan, 0).chain(input.previous.iter().flat_map(|p| computer(p, -DAY))),
        now,
    );
    let pc = exclude(pc, &union(input.away_from_computer.iter().copied(), now));
    let phone = input.phone.as_ref().map(|v| union(v.iter().copied(), now));
    let screens = union(
        pc.iter().copied().chain(phone.iter().flatten().copied()),
        now,
    );
    Exposure {
        // Subtract before rounding so two non-overlapping partial minutes
        // cannot turn into a negative overlap.
        overlap_minutes: phone
            .as_ref()
            .map(|v| (seconds(&pc) + seconds(v) - seconds(&screens)) / 60),
        computer_minutes: minutes(&pc),
        computer_periods: pc,
        phone_minutes: phone.as_ref().map(|v| minutes(v)),
        screen_minutes: minutes(&screens),
        recent_minutes: recent(&screens, now, REST_SECONDS),
        visual_minutes: recent(&screens, now, 60),
        last_half_hour: window(&screens, now, 30),
        last_hour: window(&screens, now, 60),
        last_two_hours: window(&screens, now, 120),
        away_seconds: screens.last().map(|s| now - s.1),
        music_minutes: input.music_seconds.map(|s| s / 60),
        music_bout: input.playing_seconds.unwrap_or(0) / 60,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn split_screens_are_not_added_twice() {
        let spans = union(
            [(660, 1800), (-80, 600), (0, 300), (240, 900), (2000, 2400)],
            1200,
        );
        assert_eq!(spans, vec![(0, 1200)]);
        assert_eq!(minutes(&spans), 20);
    }
    #[test]
    fn count_only_screen_seconds_and_reset_after_a_real_break() {
        let spans = union([(0, 3000), (3120, 3540), (3840, 4200)], 4200);
        assert_eq!(recent(&spans, 4200, REST_SECONDS), 6);
        assert_eq!(recent(&spans[..2], 3600, REST_SECONDS), 57);
        assert_eq!(recent(&spans[..2], 3600, 60), 0);
        assert_eq!(recent(&spans[..2], 3840, REST_SECONDS), 0);
    }
}
