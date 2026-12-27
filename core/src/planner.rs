use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{
    collections::{HashMap, HashSet},
    sync::OnceLock,
};

const DAY: i32 = 1440;
type Minute = i32;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Profile {
    wake: Minute,
    office: Minute,
    lunch: Minute,
    rest_start: Minute,
    resume: Minute,
    leave: Minute,
    bed: Minute,
    days: Vec<i32>,
    commute: Minute,
    short: bool,
    net: Option<Minute>,
    age: String,
    water: bool,
    movement: bool,
    nap: bool,
    outdoor: bool,
    coffee: bool,
    minutes: Minute,
    personal: Minute,
    goal: String,
    has_messages: bool,
}

impl Profile {
    fn night(&self) -> Minute {
        if self.bed < self.wake {
            self.bed + DAY
        } else {
            self.bed
        }
    }
    fn eligible(&self) -> HashSet<&'static str> {
        static KNOWLEDGE: OnceLock<Value> = OnceLock::new();
        let pack = KNOWLEDGE.get_or_init(|| {
            serde_json::from_str(include_str!("../../app/src/main/assets/knowledge.json")).unwrap()
        });
        let facts = json!({
            "age_band": if self.age=="ADULT" {"18-60"} else {""},
            "adult": self.age!="UNKNOWN",
            "age_18_64": matches!(self.age.as_str(),"ADULT"|"MATURE"),
            "day_schedule":true, "screen_work":true, "usual_meals_known":true, "bedtime_known":true,
            "fluid_restriction": if self.water {Some(false)} else {None},
            "movement_allowed":self.movement, "exercise_allowed":self.movement && self.minutes>0,
            "outdoor_ok":self.movement && self.outdoor, "nap_preferred":self.nap,
            "break_allowed":self.short, "caffeine_used":self.coffee
        });
        pack["cards"]
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|card| {
                let ok = card["when"]
                    .as_object()?
                    .iter()
                    .all(|(key, condition)| facts.get(key) == Some(condition));
                if ok {
                    card["id"].as_str()
                } else {
                    None
                }
            })
            .collect()
    }
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct Changes {
    workday: Option<bool>,
    overtime: Option<Minute>,
    extra: Minute,
    net: Option<Minute>,
    no_exercise: bool,
    events: Vec<Event>,
    skipped: HashSet<String>,
    deferred: HashMap<String, Minute>,
    energy: String,
}
#[derive(Deserialize)]
struct Event {
    start: Minute,
    end: Minute,
    name: String,
    working: bool,
}

#[derive(Deserialize, Clone, Copy, Serialize, PartialEq, Eq, Debug)]
#[serde(rename_all = "UPPERCASE")]
enum Pace {
    Usual,
    Light,
    Long,
}

impl Pace {
    fn rhythm(self) -> (i32, i32) {
        match self {
            Self::Usual => (55, 5),
            Self::Light => (45, 8),
            Self::Long => (75, 5),
        }
    }
    fn label(self) -> &'static str {
        match self {
            Self::Usual => "常规",
            Self::Light => "舒缓",
            Self::Long => "长段专注",
        }
    }
}

#[derive(Deserialize)]
pub struct Request {
    profile: Profile,
    date: String,
    weekday: i32,
    changes: Changes,
    pace: Option<Pace>,
    delta: Option<i32>,
    later: i32,
    done: i32,
}
impl Request {
    fn recommended(&self) -> Pace {
        match self.changes.energy.as_str() {
            "TIRED" => Pace::Light,
            "GOOD" => Pace::Long,
            "AUTO" if self.delta.is_some_and(|m| m < -30) => Pace::Light,
            _ if self.later >= 3 && self.later > self.done => Pace::Long,
            _ => Pace::Usual,
        }
    }
}

#[derive(Serialize, Debug)]
struct Block {
    id: String,
    kind: &'static str,
    start: Minute,
    end: Minute,
    title: String,
    note: String,
    why: String,
    ids: Vec<&'static str>,
    fixed: bool,
    work: bool,
    notify: bool,
}
fn span(
    id: impl Into<String>,
    kind: &'static str,
    title: impl Into<String>,
    start: Minute,
    end: Minute,
    note: impl Into<String>,
) -> Block {
    Block {
        id: id.into(),
        kind,
        start,
        end,
        title: title.into(),
        note: note.into(),
        why: "结合你的作息和可用时间安排。".into(),
        ids: vec![],
        fixed: false,
        work: false,
        notify: true,
    }
}
impl Block {
    fn fixed(mut self, working: bool) -> Self {
        self.fixed = true;
        self.work = working;
        self.why = "你指定的时段或时长，调整计划时优先保留。".into();
        self
    }
    fn quiet(mut self) -> Self {
        self.notify = false;
        self
    }
    fn evidence(mut self, ids: &[&'static str]) -> Self {
        self.ids = ids.to_vec();
        self
    }
}

#[derive(Serialize)]
pub struct Plan {
    date: String,
    pace: Pace,
    ai: bool,
    issues: Vec<String>,
    notes: Vec<String>,
    items: Vec<Block>,
}

fn clock(m: Minute) -> String {
    format!("{:02}:{:02}", m.rem_euclid(DAY) / 60, m.rem_euclid(60))
}
struct Slots<'a> {
    plan: Plan,
    req: &'a Request,
    eligible: HashSet<&'static str>,
}
impl Slots<'_> {
    fn place(&mut self, mut slot: Block) {
        slot.ids.retain(|id| self.eligible.contains(id));
        let i = self.plan.items.partition_point(|b| b.start < slot.start);
        self.plan.items.insert(i, slot);
    }
    fn pin(&mut self, slot: Block) {
        if let Some(collision) = self
            .plan
            .items
            .iter()
            .find(|b| b.end > slot.start && b.start < slot.end)
        {
            let overlap = collision.end.min(slot.end) - collision.start.max(slot.start);
            self.plan.issues.push(format!(
                "「{}」与{}重叠 {} 分钟。",
                slot.title, collision.title, overlap
            ));
        } else {
            self.place(slot)
        }
    }
    fn spaces(&self, a: Minute, b: Minute) -> Vec<(Minute, Minute)> {
        let mut gaps = vec![];
        let mut edge = a;
        for item in &self.plan.items {
            if item.start >= b {
                break;
            }
            if item.end <= edge {
                continue;
            }
            if item.start > edge {
                gaps.push((edge, item.start));
            }
            edge = item.end;
        }
        if edge < b {
            gaps.push((edge, b));
        }
        gaps
    }
    fn work(&mut self, from: Minute, to: Minute, notify: bool) {
        if to <= from {
            return;
        }
        let mut block = span(
            format!("work-{from}"),
            "WORK",
            "专注工作",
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
        if self.eligible.contains("M01") {
            actions.push("起身走动")
        }
        actions.push("看看远处");
        if self.eligible.contains("N02") {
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
                        "PAUSE",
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

    // The block carries its preferred start and full length. When no complete gap
    // fits, optional items can shrink, but may not go below their own minimum.
    fn flex(&mut self, mut slot: Block, earliest: Minute, latest: Minute, min: Minute) {
        if !slot.fixed && self.req.changes.skipped.contains(&slot.id) {
            return;
        }
        let first = earliest
            .max(self.req.profile.wake)
            .max(*self.req.changes.deferred.get(&slot.id).unwrap_or(&0));
        let last = latest.min(self.req.profile.night());
        let length = slot.end - slot.start;
        let gaps = self.spaces(first, last);
        let best = gaps
            .iter()
            .copied()
            .filter(|(l, r)| r - l >= min)
            .min_by_key(|&(l, r)| {
                let duration = length.min(r - l);
                (
                    length - duration,
                    (slot.start.clamp(l, r - duration) - slot.start).abs(),
                )
            });
        if let Some((left, right)) = best {
            let duration = length.min(right - left);
            slot.start = slot.start.clamp(left, right - duration);
            slot.end = slot.start + duration;
            self.place(slot);
        } else if slot.fixed {
            let available = gaps.iter().map(|(l, r)| r - l).max().unwrap_or(0);
            self.plan.issues.push(format!(
                "「{}」需要连续 {} 分钟，还差 {} 分钟。",
                slot.title,
                length,
                length - available
            ));
        } else if matches!(slot.kind, "BREAKFAST" | "LUNCH" | "DINNER" | "WIND") {
            self.plan.notes.push(format!(
                "当前没有足够的{}时间，建议调整相邻安排。",
                slot.title
            ));
        }
    }
}

pub fn schedule(req: Request) -> Plan {
    let p = &req.profile;
    let c = &req.changes;
    let pace = req.pace.unwrap_or_else(|| req.recommended());
    let working = c.workday.unwrap_or_else(|| p.days.contains(&req.weekday));
    let plan = Plan {
        date: req.date.clone(),
        pace,
        ai: false,
        issues: vec![],
        notes: vec![],
        items: vec![],
    };
    let mut day = Slots {
        plan,
        req: &req,
        eligible: p.eligible(),
    };
    let night = p.night();
    let wind = night - 30;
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
                "GO",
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
                "HOME",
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
                    "EVENT",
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
    } else if c.overtime.is_some() || c.net.is_some() {
        day.plan
            .issues
            .push("今天是休息日。可以改为工作日，或指定一段工作时间。".into());
    }

    let morning_end = if working {
        p.office - p.commute
    } else {
        (p.wake + 60).max(p.office)
    };
    let evening = if working { leave + p.commute } else { p.leave };
    if day.eligible.contains("S01") && p.wake + DAY - night < 420 {
        day.plan
            .notes
            .push("计划留给睡眠的窗口不足 7 小时，可考虑早点收尾。".into());
    }
    if c.extra > 0 {
        let start = (evening + 40).max(19 * 60);
        day.flex(
            span(
                "extra",
                "EXTRA",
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
    day.flex(
        span(
            "start",
            "START",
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
            "breakfast",
            "BREAKFAST",
            "早餐",
            p.wake + 15,
            p.wake + 40,
            "留出时间吃早餐。",
        )
        .quiet()
        .evidence(&["N01"]),
        p.wake,
        morning_end,
        10,
    );
    let lunch = if day.eligible.contains("S05") {
        "先吃午餐，下午可选无咖啡因饮品。"
    } else {
        "暂时放下手头的事，吃午餐。"
    };
    day.flex(
        span("lunch", "LUNCH", "午餐", p.lunch, p.lunch + 35, lunch).evidence(&["N01", "S05"]),
        p.lunch,
        p.rest_start,
        (p.rest_start - p.lunch).clamp(1, 10),
    );
    day.flex(
        span(
            "dinner",
            "DINNER",
            "晚餐",
            evening,
            evening + 35,
            "晚餐时间，留点空闲慢慢吃。",
        )
        .evidence(&["N01", "N03"]),
        p.leave,
        night,
        10,
    );
    day.flex(
        span(
            "wind",
            "WIND",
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
    if p.personal > 0 {
        let start = if working { evening + 75 } else { p.office };
        day.flex(
            span(
                "goal",
                "GOAL",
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
    // Reserve the rest window before placing any optional messages or activity.
    // An optional nap fits inside it. Never interrupt a meeting or notify twice.
    if day.eligible.contains("S04") {
        day.flex(
            span(
                "nap",
                "NAP",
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
            "QUIET",
            "午休",
            start,
            end,
            format!("放松休息，到 {} 结束。", clock(end)),
        )
        .fixed(false);
        rest.notify = start == p.rest_start;
        day.place(rest);
    }
    if p.has_messages {
        day.flex(
            span(
                "inbox",
                "INBOX",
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
                "INBOX",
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
    if p.movement && !c.no_exercise && p.minutes > 0 {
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
            span("move", "MOVE", title, target, target + length, text).evidence(&["S06", "M01"]),
            first,
            wind,
            length.min(10),
        );
    }
    day.place(
        span(
            "night",
            "SLEEP",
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
                "FREE",
                "自由时间",
                a,
                b,
                format!("这段时间留给自己，{} 进入下一项。", clock(b)),
            )
            .quiet(),
        );
    }
    day.plan
}
