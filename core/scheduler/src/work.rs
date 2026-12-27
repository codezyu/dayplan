use crate::model::*;
use crate::slots::Slots;
impl Slots<'_> {
    fn work(&mut self, from: Minute, to: Minute, notify: bool) {
        if to <= from {
            return;
        }
        let mut block = span(
            format!("work-{from}"),
            Kind::Work,
            if self.req.changes.shift.is_some() {
                "加班"
            } else {
                "专注工作"
            },
            from,
            to,
            format!("按自己的工作安排推进，到 {} 切换。", clock(to)),
        )
        .fixed(true);
        block.notify = notify;
        self.place(block);
    }

    fn shift(&mut self, a: Minute, b: Minute, group: &str) {
        let (focus, rest) = self.plan.pace.rhythm();
        let mut scheduled = 0;
        let mut actions = vec![];
        let hold = self
            .req
            .regulation
            .as_ref()
            .is_some_and(|r| r.hold_activity);
        if !hold && !self.req.changes.no_exercise && self.eligible.contains("M01") {
            actions.push("起身走动")
        }
        actions.push("看看远处");
        if !hold && self.eligible.contains("N02") {
            actions.push("喝点水")
        }
        // Anchor each break to its shift. A meeting or a snooze must not ripple
        // through the remainder of the day or change later notification IDs.
        for (left, right) in self.spaces(a, b) {
            let mut cursor = left;
            for index in 0.. {
                let target = a + focus + index * (focus + rest);
                if !self.req.profile.short || target + rest + 10 > b {
                    break;
                }
                let id = format!("break-{group}-{index}");
                let at = target.max(*self.req.changes.deferred.get(&id).unwrap_or(&0));
                if at >= cursor + 10
                    && at + rest + 5 <= right
                    && !self.req.changes.skipped.contains(&id)
                {
                    self.work(cursor, at, cursor == a);
                    scheduled += 1;
                    let mut block = span(
                        id,
                        Kind::Pause,
                        "离屏休息",
                        at,
                        at + rest,
                        format!("{}。{} 继续工作。", actions.join("、"), clock(at + rest)),
                    )
                    .evidence(&["W01", "W02", "M01", "N02"]);
                    block.why =
                        format!("按{}节奏安排短休，间隔按习惯调整。", self.plan.pace.label());
                    block.notify =
                        scheduled <= 2 || self.req.changes.deferred.contains_key(&block.id);
                    self.place(block);
                    cursor = at + rest;
                }
            }
            self.work(cursor, right, cursor == a);
        }
    }
}

pub(super) fn schedule(day: &mut Slots, working: bool) -> Minute {
    let p = &day.req.profile;
    let c = &day.req.changes;
    let night = p.night();
    if c.overtime
        .is_some_and(|end| end <= p.leave || end + p.commute > night)
    {
        day.plan
            .issues
            .push("加班时间与下班或就寝时间冲突，请调整结束时间。".into());
    }
    let leave = c
        .overtime
        .unwrap_or(p.leave)
        .max(p.leave)
        .min(night - p.commute);
    if working && p.commute > 0 {
        day.pin(
            span(
                "go",
                Kind::Go,
                "上班路上",
                p.office - p.commute,
                p.office,
                "预留单程通勤时间。",
            )
            .fixed(false),
        );
        day.pin(
            span(
                "home",
                Kind::Home,
                "下班路上",
                leave,
                leave + p.commute,
                "结束工作，准备回家。",
            )
            .fixed(false),
        );
    }
    for event in &c.events {
        if event.start < p.wake || event.end > night || event.end <= event.start {
            day.plan
                .issues
                .push(format!("「{}」超出了今天的清醒时间。", event.name));
        } else {
            day.pin(
                span(
                    format!("event-{}", event.start),
                    Kind::Event,
                    &event.name,
                    event.start,
                    event.end,
                    "你指定的时间，期间不插入提醒。",
                )
                .fixed(event.working),
            );
        }
    }
    if working {
        day.shift(p.office, p.lunch, "am");
        day.shift(p.resume, leave, "pm");
        let actual: i32 = day
            .plan
            .items
            .iter()
            .filter(|b| b.work)
            .map(|b| b.end - b.start)
            .sum();
        if let Some(net) = c.net.or(p.net) {
            if net > actual {
                day.plan.issues.push(format!(
                    "净工作还差 {} 分钟，请调整间歇、工时或可用时段。",
                    net - actual
                ));
            }
        }
    } else if let Some(shift) = c.shift {
        if shift.start < p.wake || shift.end > night || shift.start >= shift.end {
            day.plan
                .issues
                .push("加班时段需要在起床和就寝之间，结束要晚于开始。".into());
        } else if shift.start >= p.lunch && shift.end <= p.resume {
            day.plan
                .issues
                .push("这段时间都在午餐和午休内，请调整加班起止时间。".into());
        } else {
            if shift.start < p.lunch {
                day.shift(shift.start, shift.end.min(p.lunch), "am");
            }
            if shift.end > p.resume {
                day.shift(shift.start.max(p.resume), shift.end, "pm");
            }
        }
    } else if c.overtime.is_some() || c.net.is_some() {
        day.plan
            .issues
            .push("今天是休息日。可以改为工作日，或指定一段工作时间。".into());
    }

    if working {
        leave + p.commute
    } else {
        p.leave
    }
}
