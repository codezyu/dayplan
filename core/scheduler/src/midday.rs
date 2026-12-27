use crate::model::*;
use crate::slots::Slots;

pub(super) fn lunch(day: &mut Slots) {
    let p = &day.req.profile;
    let lunch = if day.eligible.contains("S05") {
        "先吃午餐，下午可选无咖啡因饮品。"
    } else {
        "暂时放下手头的事，吃午餐。"
    };
    day.flex(
        span("lunch", Kind::Lunch, "午餐", p.lunch, p.lunch + 35, lunch).evidence(&["N01", "S05"]),
        p.lunch,
        p.rest_start,
        (p.rest_start - p.lunch).clamp(1, 10),
    );
}

pub(super) fn reserve_rest(day: &mut Slots) {
    let p = &day.req.profile;
    // Reserve the rest window before placing any optional messages or activity.
    // An optional nap fits inside it. Never interrupt a meeting or notify twice.
    if day.eligible.contains("S04") {
        day.flex(
            span(
                "nap",
                Kind::Nap,
                "午休 · 午睡",
                p.rest_start,
                p.rest_start + 20,
                "可小睡一会儿，也可以闭目休息。",
            )
            .evidence(&["S04"]),
            p.rest_start,
            p.resume,
            10,
        );
    }
    for (start, end) in day.spaces(p.rest_start, p.resume) {
        let mut rest = span(
            format!("rest-{start}"),
            Kind::Quiet,
            "午休",
            start,
            end,
            format!("放松休息，到 {} 结束。", clock(end)),
        )
        .fixed(false);
        rest.notify = start == p.rest_start;
        day.place(rest);
    }
}
