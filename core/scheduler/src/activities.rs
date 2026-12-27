use crate::model::*;
use crate::slots::Slots;

pub(super) fn extra_work(day: &mut Slots, evening: Minute) {
    let c = &day.req.changes;
    let night = day.req.profile.night();
    if c.extra > 0 {
        let start = (evening + 40).max(19 * 60);
        day.flex(
            span(
                "extra",
                Kind::Extra,
                "加班",
                start,
                start + c.extra,
                "你要求的额外工作，已单独计时。",
            )
            .fixed(true),
            evening,
            night,
            c.extra,
        );
    }
}

pub(super) fn personal(day: &mut Slots, working: bool, evening: Minute) {
    let p = &day.req.profile;
    let night = p.night();
    if p.personal > 0 {
        let start = if working { evening + 75 } else { p.office };
        day.flex(
            span(
                "goal",
                Kind::Goal,
                &p.goal,
                start,
                start + p.personal,
                "为你保留的个人时间。",
            )
            .fixed(false),
            if working { evening } else { p.wake + 60 },
            night,
            p.personal,
        );
    }
}

pub(super) fn messages(day: &mut Slots, evening: Minute) {
    let p = &day.req.profile;
    let wind = p.night() - 30;
    if p.has_messages {
        day.flex(
            span(
                "inbox",
                Kind::Inbox,
                "集中看消息",
                p.lunch + 35,
                p.lunch + 45,
                "集中查看私人消息，办公应用保持运行。",
            ),
            p.lunch,
            p.rest_start,
            5,
        );
        day.flex(
            span(
                "eveningInbox",
                Kind::Inbox,
                "集中看消息",
                evening + 35,
                evening + 45,
                "处理消息，结束后可前往设置停止运行。",
            ),
            evening,
            wind,
            5,
        );
    }
}

pub(super) fn movement(day: &mut Slots, working: bool, evening: Minute) {
    let p = &day.req.profile;
    let wind = p.night() - 30;
    let c = &day.req.changes;
    let pace = day.plan.pace;
    if p.movement
        && !c.no_exercise
        && p.minutes > 0
        && !day.req.regulation.as_ref().is_some_and(|b| b.hold_activity)
    {
        let length = if pace == Pace::Light {
            10.min(p.minutes)
        } else {
            p.minutes
        };
        let first = if !working {
            p.wake + 60
        } else if p.outdoor {
            p.lunch
        } else {
            evening
        };
        let first = first.max(
            day.req
                .regulation
                .as_ref()
                .and_then(|body| body.recover_until)
                .unwrap_or(0),
        );
        let target = if !working {
            p.office + 30
        } else if p.outdoor && pace != Pace::Long {
            p.lunch + 50
        } else {
            evening + 60
        };
        let (title, text) = if p.outdoor {
            ("散步", "条件合适就到户外走走，按自己的节奏来。")
        } else {
            ("轻松活动", "换个姿势，做些熟悉的轻松活动。")
        };
        day.flex(
            span("move", Kind::Move, title, target, target + length, text)
                .evidence(&["S06", "M01"]),
            first,
            wind,
            length.min(10),
        );
    }
}
