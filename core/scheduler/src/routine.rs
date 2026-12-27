use crate::model::*;
use crate::slots::Slots;

// Commutes and appointments are already occupied. Reserve regular meals before
// work, so a long shift spans both sides of dinner without counting it as work.
pub(super) fn meals(day: &mut Slots) {
    let p = &day.req.profile;
    day.flex(
        span(
            "breakfast",
            Kind::Breakfast,
            "早餐",
            p.breakfast,
            p.breakfast + 25,
            "留出时间吃早餐。",
        )
        .evidence(&["N01"]),
        p.breakfast,
        p.lunch,
        (p.lunch - p.breakfast).clamp(1, 10),
    );
    crate::midday::lunch(day);
    day.flex(
        span(
            "dinner",
            Kind::Dinner,
            "晚餐",
            p.dinner,
            p.dinner + 35,
            "晚餐时间，留点空闲慢慢吃。",
        )
        .evidence(&["N01", "N03"]),
        p.dinner,
        p.night(),
        (p.night() - p.dinner).clamp(1, 10),
    );
}

pub(super) fn schedule(day: &mut Slots, working: bool) {
    let p = &day.req.profile;
    let night = p.night();
    let wind = night - 30;
    let morning_end = if working {
        p.office - p.commute
    } else {
        (p.wake + 60).max(p.office)
    };
    if day.eligible.contains("S01") && p.wake + DAY - night < 420 {
        day.plan
            .notes
            .push("计划留给睡眠的窗口不足 7 小时，可考虑早点收尾。".into());
    }
    day.flex(
        span(
            "start",
            Kind::Start,
            "起床洗漱",
            p.wake,
            p.wake + 15,
            "洗漱，准备开始今天。",
        )
        .quiet(),
        p.wake,
        morning_end,
        5,
    );
    day.flex(
        span(
            "wind",
            Kind::Wind,
            "睡前收尾",
            wind,
            night,
            format!("放下电子设备，洗漱，准备 {} 就寝。", clock(night)),
        )
        .evidence(&["S03", "S02"]),
        wind,
        night,
        5,
    );
}

pub(super) fn finish(day: &mut Slots) {
    let p = &day.req.profile;
    let night = p.night();
    day.place(
        span(
            "night",
            Kind::Sleep,
            "睡觉",
            night,
            p.wake + DAY,
            format!("休息到 {}，这段时间不发提醒。", clock(p.wake)),
        )
        .fixed(false)
        .quiet()
        .evidence(&["S01", "S02"]),
    );
    for (a, b) in day.spaces(p.wake, night) {
        day.place(
            span(
                format!("free-{a}"),
                Kind::Free,
                "自由时间",
                a,
                b,
                format!("这段时间留给自己，{} 进入下一项。", clock(b)),
            )
            .quiet(),
        );
    }
}
