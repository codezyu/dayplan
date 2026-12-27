use serde_json::{json, Value};

fn request() -> Value {
    json!({
        "profile":{"wake":420,"breakfast":450,"office":540,"lunch":720,"restStart":780,"resume":840,"leave":1080,"dinner":1110,"bed":1380,
            "days":[1,2,3,4,5],"commute":30,"short":true,"age":"ADULT","water":true,
            "movement":true,"nap":true,"outdoor":true,"coffee":false,"minutes":25,"personal":0,
            "goal":"个人计划","hasMessages":true},
        "changes":{"energy":"AUTO"},"date":"2026-12-28","weekday":1,"later":0,"done":0
    })
}

fn plan(req: &Value) -> Value {
    serde_json::from_str(&dayplan::plan(&req.to_string()).unwrap()).unwrap()
}

fn domain<'a>(out: &'a Value, id: &str) -> &'a Value {
    out["body"]["domains"]
        .as_array()
        .unwrap()
        .iter()
        .find(|d| d["id"] == id)
        .unwrap()
}

#[test]
fn switching_to_a_phone_is_not_an_eye_or_attention_break() {
    let mut req = request();
    req["profile"]["office"] = json!(550);
    let mut input = board(&req, 605);
    input["plan"]["items"] = json!([{"id":"work","start":550,"end":595,"kind":"WORK","title":"工作","note":"","why":"","ids":[],"fixed":true,"work":true,"notify":true}]);
    input["phone"] = json!([[595 * 60, 605 * 60]]);
    input["musicSeconds"] = json!(4200);
    input["playingSeconds"] = json!(4000);
    input["physiology"] = json!({"musicActive":true,"musicCovered":true});
    let active = plan(&input);
    assert_eq!(active["exposure"]["screenMinutes"], 55);
    for id in ["EYES", "MIND", "EARS"] {
        assert_eq!(domain(&active, id)["priority"], "NOW")
    }
    input["nowSeconds"] = json!(607 * 60);
    let looked_away = plan(&input);
    assert_ne!(domain(&looked_away, "EYES")["priority"], "NOW");
    assert_eq!(domain(&looked_away, "MIND")["priority"], "NOW");
    input["nowSeconds"] = json!(611 * 60);
    let rested = plan(&input);
    assert_eq!(rested["exposure"]["recentMinutes"], 0);
    assert_ne!(domain(&rested, "MIND")["priority"], "NOW");
    assert_eq!(domain(&rested, "EARS")["priority"], "NOW");
    assert_eq!(rested["exposure"]["lastTwoHours"], 55);
}

#[test]
fn a_measured_pulse_is_classified_by_sample_time_not_sync_time() {
    let mut input = board(&request(), 600);
    input["physiology"] = json!({"pulse":128,"pulseAt":595*60,"pulseSource":"Band","restHr":55,"restHistory":[55,56,58,59],
    "workouts":[[570*60,597*60],[580*60,598*60]]});
    let out = plan(&input);
    assert_eq!(out["body"]["pulseContext"], "运动时采样");
    assert_eq!(out["body"]["workoutMinutes"], 28);
    assert_eq!(out["body"]["regulation"]["recoverUntil"], 613);
    assert_eq!(out["body"]["regulation"]["moveBreak"], false);
    assert_eq!(out["body"]["regulation"]["light"], false);
    assert!(domain(&out, "HEART")["basis"]
        .as_str()
        .unwrap()
        .contains("近期中位数 57"));
    input["physiology"]["pulseAt"] = json!(599 * 60);
    assert_eq!(plan(&input)["body"]["pulseContext"], "运动后采样");
    input["nowSeconds"] = json!(640 * 60);
    let later = plan(&input);
    assert_eq!(domain(&later, "HEART")["state"], "仅作历史参考");
    assert!(later["body"]["regulation"]["recoverUntil"].is_null());
    input["physiology"] = json!({"pulse":85,"pulseAt":630*60,"lastStepAt":629*60});
    assert_eq!(plan(&input)["body"]["pulseContext"], "接近步数记录");
    input["physiology"] = json!({});
    assert_eq!(domain(&plan(&input), "HEART")["priority"], "UNKNOWN");
}

#[test]
fn body_anticipates_rest_before_planning_and_preserves_hours() {
    let mut req = request();
    let old = plan(&req);
    let mut observations = board(&req, 565);
    observations["phone"] = json!([[520 * 60, 540 * 60]]);
    let measured = plan(&observations);
    assert_eq!(measured["body"]["regulation"]["pauseBy"], 570);
    req["previous"] = old.clone();
    req["op"] = json!("choices");
    req["offset"] = json!(565);
    req["regulation"] = measured["body"]["regulation"].clone();
    let candidates = plan(&req);
    let next = &candidates["local"];
    assert_eq!(item(next, "break-am-0")["start"], 570);
    assert_eq!(item(next, "break-am-0")["end"], 575);
    let minutes = |day: &Value| {
        day["items"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|b| b["work"] == true)
            .map(|b| b["end"].as_i64().unwrap() - b["start"].as_i64().unwrap())
            .sum::<i64>()
    };
    assert_eq!(minutes(next), minutes(&old));
    assert_eq!(item(next, "lunch"), item(&old, "lunch"));
    check(next, 420);
    let mut at_break = req.clone();
    at_break["previous"] = next.clone();
    at_break["offset"] = json!(570);
    at_break["regulation"]["offscreen"] = json!(true);
    let held = plan(&at_break);
    check(&held["local"], 420);
    assert_eq!(item(&held["local"], "break-am-0")["start"], 570);
    assert_eq!(item(&held["local"], "break-am-0")["end"], 575);
    assert_eq!(minutes(&held["local"]), minutes(&old));
    req["changes"]["deferred"] = json!({"break-am-0":615});
    assert_eq!(item(&plan(&req)["local"], "break-am-0")["start"], 615);
    req["changes"] =
        json!({"energy":"AUTO","events":[{"start":565,"end":625,"name":"会议","working":true}]});
    assert_eq!(item(&plan(&req)["local"], "event-565")["end"], 625);
    req["profile"]["short"] = json!(false);
    assert!(!plan(&req)["local"].to_string().contains("PAUSE"));
}

#[test]
fn body_breaks_respect_the_work_budget_and_user_feedback() {
    let mut req = request();
    req["offset"] = json!(680);
    req["regulation"] = json!({"pauseBy":665,"offscreen":true});
    let extra = plan(&req);
    check(&extra, 420);
    assert_eq!(item(&extra, "break-body-665")["start"], 681);
    req["op"] = json!("respond");
    req["previous"] = extra;
    req["itemId"] = json!("break-body-665");
    req["response"] = json!("LATER");
    let later = plan(&req);
    check(&later["plan"], 420);
    assert_eq!(item(&later["plan"], "break-body-665")["start"], 691);
    req["response"] = json!("SKIP");
    let skipped = plan(&req);
    check(&skipped["plan"], 420);
    assert!(skipped["plan"]["items"]
        .as_array()
        .unwrap()
        .iter()
        .all(|b| b["id"] != "break-body-665"));
    req["op"] = json!("choices");
    req["profile"]["net"] = json!(395);
    let constrained = plan(&req);
    let selected = &constrained["local"];
    check(selected, 420);
    assert!(selected["items"]
        .as_array()
        .unwrap()
        .iter()
        .all(|b| b["id"] != "break-body-665"));
}

#[test]
fn every_regulated_candidate_preserves_fixed_events_and_covers_the_day() {
    for minute in (490..=1300).step_by(13) {
        let mut req = request();
        req["changes"]["events"] = json!([{"start":610,"end":645,"working":true,"name":"会议"}]);
        let old = plan(&req);
        req["op"] = json!("choices");
        req["offset"] = json!(minute);
        req["previous"] = old.clone();
        req["regulation"] = json!({"light":minute%2==0,"pauseBy":minute-6,"offscreen":true,"recoverUntil":minute+10});
        let result = plan(&req);
        for p in result["choices"].as_array().unwrap() {
            check(p, 420);
            assert_eq!(item(p, "event-610")["start"], 610);
            assert_eq!(item(p, "event-610")["end"], 645);
            assert_eq!(item(p, "night")["start"], 1380);
            assert_eq!(item(p, "lunch")["start"], 720);
            for t in [540, 580, 615, 770, 910, 1040] {
                if t < minute {
                    let kind = |plan: &Value| {
                        plan["items"]
                            .as_array()
                            .unwrap()
                            .iter()
                            .find(|b| {
                                b["start"].as_i64().unwrap() <= t && b["end"].as_i64().unwrap() > t
                            })
                            .unwrap()["kind"]
                            .clone()
                    };
                    assert_eq!(kind(p), kind(&old));
                }
            }
        }
    }
}

#[test]
fn no_future_effects_and_no_double_counting_heavy_exercise() {
    let mut req = request();
    let mut before = board(&req, 500);
    let initial = plan(&before);
    assert_eq!(initial["exposure"]["screenMinutes"], 0);
    before["physiology"] =
        json!({"sleepMinutes":325,"restHr":61,"signals":["STEPS","ENERGY_KCAL"]});
    let sensitive = plan(&before);
    assert_eq!(sensitive["body"]["regulation"]["light"], true);
    req["regulation"] = sensitive["body"]["regulation"].clone();
    req["op"] = json!("choices");
    let options = plan(&req);
    assert_eq!(options["local"]["pace"], "LIGHT");
    assert!(options["choices"]
        .as_array()
        .unwrap()
        .iter()
        .all(|p| p["pace"] == "LIGHT"));
}

fn board(req: &Value, at: i32) -> Value {
    json!({"op":"wellbeing","nowSeconds":at*60,"plan":plan(req),"profile":req["profile"],"status":"USUAL","noExercise":false})
}

fn checkpoint(reply: &Value, name: &str) -> Option<i64> {
    reply["body"]["checks"]
        .as_array()
        .unwrap()
        .iter()
        .find(|item| item["kind"] == name)
        .and_then(|item| item["at"].as_i64())
}

#[test]
fn drink_checks_follow_last_drink_and_skip_unconfirmed_eligibility() {
    let mut r = request();
    r["changes"]["workday"] = json!(false);
    let mut input = board(&r, 496);
    assert_eq!(checkpoint(&plan(&input), "WATER"), Some(540));
    input["water"] = json!({"lastMinute":495,"days":[[{"amount":120,"manual":true,"minute":495}]]});
    assert_eq!(checkpoint(&plan(&input), "WATER"), Some(615));
    for count in [330, 490, 500] {
        input["water"]["days"]
            .as_array_mut()
            .unwrap()
            .push(json!([{"amount":count,"manual":true,"minute":450}]));
    }
    assert_eq!(checkpoint(&plan(&input), "WATER"), Some(585));
    input["water"] = json!({"lastMinute":494,"days":[[]]});
    let ack = plan(&input);
    assert_eq!(checkpoint(&ack, "WATER"), Some(614));
    assert!(ack["water"]["recorded"].is_null());
    input["profile"]["age"] = json!("UNKNOWN");
    assert!(checkpoint(&plan(&input), "WATER").is_none());
    input["profile"]["age"] = json!("ADULT");
    input["profile"]["water"] = json!(false);
    assert!(checkpoint(&plan(&input), "WATER").is_none());
}

#[test]
fn recheck_cancels_unneeded_screen_walk_and_music_prompts() {
    let mut r = request();
    r["changes"]["workday"] = json!(false);
    let mut input = board(&r, 600);
    input["phone"] = json!([[550 * 60, 600 * 60]]);
    input["physiology"] = json!({"musicActive":true});
    input["playingSeconds"] = json!(3600);
    let first = plan(&input);
    for k in ["SCREEN", "MOVEMENT", "QUIET"] {
        assert_eq!(checkpoint(&first, k), Some(600));
    }
    input["recentMotion"] = json!(true);
    assert!(checkpoint(&plan(&input), "MOVEMENT").is_none());
    input["nowSeconds"] = json!(610 * 60);
    input["physiology"]["musicActive"] = json!(false);
    let later = plan(&input);
    for k in ["SCREEN", "MOVEMENT", "QUIET"] {
        assert!(checkpoint(&later, k).is_none());
    }
}
#[test]
fn dashboard_counts_only_elapsed_work_and_takes_a_union() {
    let req = request();
    let mut input = board(&req, 595);
    input["phone"] = json!([[525 * 60, 555 * 60], [545 * 60, 550 * 60]]);
    let out = plan(&input);
    assert_eq!(out["exposure"]["computerMinutes"], 55);
    assert_eq!(out["exposure"]["phoneMinutes"], 30);
    assert_eq!(out["exposure"]["screenMinutes"], 70);
    assert_eq!(out["exposure"]["recentMinutes"], 70);
    assert_eq!(out["advice"][0]["blockId"], "break-am-0");
    assert_eq!(out["advice"][0]["at"], 595);
    assert_eq!(out["advice"][0]["evidence"], "M01");
    input["recentMotion"] = json!(true);
    assert_eq!(plan(&input)["advice"][0]["evidence"], "W02");
    input["noExercise"] = json!(true);
    input["profile"]["water"] = json!(false);
    assert!(!plan(&input).to_string().contains("N02"));
    assert!(!plan(&input).to_string().contains("M01"));
}
#[test]
fn dashboard_keeps_unknowns_and_respects_rest_and_meal_boundaries() {
    let mut r = request();
    r["date"] = json!("2027-01-01");
    let mut input = board(&r, 790);
    input["status"] = json!("EASE");
    input["steps"] = json!(0);
    input["activeKcal"] = json!(233);
    input["musicSeconds"] = json!(4600);
    input["playingSeconds"] = json!(3700);
    input["physiology"] = json!({"musicActive":true,"musicCovered":true});
    let out = plan(&input);
    assert!(out["exposure"]["phoneMinutes"].is_null());
    assert_eq!(out["exposure"]["computerMinutes"], 0);
    assert_eq!(out["exposure"]["musicMinutes"], 76);
    assert_eq!(out["steps"], 0);
    assert_eq!(out["activeKcal"], 233);
    assert!(out["totalKcal"].is_null());
    assert!(out["energy"]["recorded"].is_null());
    assert!(out["water"]["recorded"].is_null());
    assert_eq!(out["mealsDue"], 2);
    assert_eq!(out["mealsDone"], 0);
    assert!(out["advice"]
        .as_array()
        .unwrap()
        .iter()
        .all(|a| a["at"].as_i64().unwrap() >= 840));
    assert!(out.to_string().contains("A01"));
    input["nowSeconds"] = json!(0);
    assert_eq!(plan(&input)["advice"], json!([]));
}

#[test]
fn drinks_match_by_time_not_daily_total_and_recent_water_cancels_advice() {
    let mut input = board(&request(), 14 * 60 + 30);
    input["water"] = json!({"days":[[
        {"amount":250,"manual":false,"minute":495},
        {"amount":250,"manual":true,"minute":840}
    ],[{"amount":600,"manual":false,"minute":495}],[{"amount":650,"manual":false,"minute":495}],[{"amount":700,"manual":false,"minute":495}]],"lastMinute":840});
    let result = plan(&input);
    assert_eq!(result["water"]["recorded"], 500);
    assert_eq!(result["water"]["typical"], 650);
    assert!(!result["advice"].to_string().contains("N02"));
    input["water"]["days"][0][1]["minute"] = json!(496);
    input["water"]["lastMinute"] = json!(496);
    let same = plan(&input);
    assert_eq!(same["water"]["recorded"], 250);
    assert!(same["advice"].to_string().contains("N02"));
}

#[test]
fn after_midnight_counts_only_the_tail_of_yesterdays_work() {
    let mut r = request();
    r["profile"]["bed"] = json!(90);
    r["changes"]["events"] = json!([{"start":1430,"end":1470,"working":true,"name":"工作"}]);
    let mut input = board(&request(), 25);
    input["previous"] = plan(&r);
    let out = plan(&input);
    assert_eq!(out["exposure"]["computerMinutes"], 25);
    assert_eq!(out["advice"], json!([]));
}
fn item<'a>(result: &'a Value, id: &str) -> &'a Value {
    result["items"]
        .as_array()
        .unwrap()
        .iter()
        .find(|v| v["id"] == id)
        .unwrap()
}

fn check(result: &Value, wake: i64) {
    let mut at = wake;
    for block in result["items"].as_array().unwrap() {
        assert_eq!(block["start"], at, "{block}");
        assert!(block["end"].as_i64().unwrap() > at);
        at = block["end"].as_i64().unwrap();
    }
    assert_eq!(at, wake + 1440);
}

#[test]
fn meals_keep_their_clocks_on_a_late_shift_and_on_sunday() {
    let mut r = request();
    let p = &mut r["profile"];
    for (field, minute) in [
        ("wake", 480),
        ("breakfast", 510),
        ("office", 630),
        ("lunch", 780),
        ("restStart", 810),
        ("resume", 840),
        ("dinner", 1110),
        ("leave", 1260),
        ("bed", 1410),
    ] {
        p[field] = json!(minute);
    }
    p["nap"] = json!(false);
    p["short"] = json!(false);
    for (day, weekday, work) in [("2026-12-27", 7, 0), ("2026-12-28", 1, 535)] {
        r["date"] = json!(day);
        r["weekday"] = json!(weekday);
        let out = plan(&r);
        check(&out, 480);
        assert_eq!(out["issues"], json!([]));
        for (id, start, end) in [
            ("breakfast", 510, 535),
            ("lunch", 780, 810),
            ("rest-810", 810, 840),
            ("dinner", 1110, 1145),
        ] {
            assert_eq!(item(&out, id)["start"], start);
            assert_eq!(item(&out, id)["end"], end);
            assert_eq!(item(&out, id)["work"], false);
        }
        assert_eq!(
            out["items"]
                .as_array()
                .unwrap()
                .iter()
                .filter(|b| b["work"] == true)
                .map(|b| b["end"].as_i64().unwrap() - b["start"].as_i64().unwrap())
                .sum::<i64>(),
            work
        );
        if work > 0 {
            assert_eq!(item(&out, "work-1145")["end"], 1260);
        }
    }
    r["changes"] = json!({"net":536});
    assert_ne!(plan(&r)["issues"], json!([]));
    r["changes"] = json!({"shift":{"start":900,"end":1200}});
    let shift = plan(&r);
    check(&shift, 480);
    assert_eq!(item(&shift, "dinner")["start"], 1110);
    assert_eq!(item(&shift, "work-1145")["end"], 1200);
}

#[test]
fn meals_respect_appointments_commutes_feedback_and_custom_times() {
    let mut r = request();
    r["profile"]["breakfast"] = json!(558);
    r["profile"]["dinner"] = json!(1090);
    let p = plan(&r);
    check(&p, 420);
    assert_eq!(item(&p, "breakfast")["start"], 558);
    assert_eq!(item(&p, "home")["end"], 1110);
    assert_eq!(item(&p, "dinner")["start"], 1110);
    r["profile"]["dinner"] = json!(1121);
    r["changes"] = json!({"events":[{"name":"会议","start":1120,"end":1135,"working":false}]});
    let conflict = plan(&r);
    assert_eq!(item(&conflict, "dinner")["start"], 1135);
    assert_eq!(item(&conflict, "event-1120")["end"], 1135);
    r["changes"] = json!({"workday":false,"deferred":{"dinner":1141},"skipped":["breakfast"]});
    let adjusted = plan(&r);
    assert_eq!(item(&adjusted, "dinner")["start"], 1141);
    assert!(adjusted["items"]
        .as_array()
        .unwrap()
        .iter()
        .all(|b| b["kind"] != "BREAKFAST"));
}

#[test]
fn default_office_day() {
    let out = plan(&request());
    check(&out, 420);
    assert_eq!(out["issues"], json!([]));
    assert_eq!(item(&out, "break-am-0")["start"], 595);
    assert_eq!(item(&out, "break-am-1")["start"], 655);
    assert_eq!(item(&out, "night")["start"], 1380);
    assert_eq!(item(&out, "wind")["start"], 1350);
    assert_eq!(
        item(&out, "break-am-0")["ids"],
        json!(["W01", "W02", "M01"])
    );
    let morning: i64 = out["items"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|it| it["work"] == true && it["end"].as_i64().unwrap() <= 720)
        .map(|it| it["end"].as_i64().unwrap() - it["start"].as_i64().unwrap())
        .sum();
    assert_eq!(morning, 170);
}

#[test]
fn holidays_makeup_personal_leave_and_holiday_shift() {
    let mut r = request();
    r["date"] = json!("2027-01-01");
    r["weekday"] = json!(5);
    let off = plan(&r);
    assert_eq!(off["dayLabel"], "元旦 · 放假");
    check(&off, 420);
    assert!(off["items"]
        .as_array()
        .unwrap()
        .iter()
        .all(|b| b["work"] == false && b["kind"] != "GO" && b["kind"] != "HOME"));
    r["date"] = json!("2027-01-31");
    r["weekday"] = json!(7);
    let make_up = plan(&r);
    assert_eq!(make_up["dayLabel"], "春节 · 调休上班");
    assert_eq!(item(&make_up, "go")["end"], 540);
    r["changes"]["workday"] = json!(false);
    let leave = plan(&r);
    assert_eq!(leave["dayLabel"], "春节 · 个人休假");
    assert!(!leave.to_string().contains("\"WORK\""));
    r["date"] = json!("2027-10-01");
    r["changes"] = json!({"shift":{"start":840,"end":1020},"energy":"AUTO"});
    r["profile"]["net"] = json!(390);
    let shift = plan(&r);
    assert_eq!(shift["dayLabel"], "国庆节 · 加班");
    assert_eq!(shift["issues"], json!([]));
    assert_eq!(item(&shift, "work-840")["title"], "加班");
    assert_eq!(item(&shift, "break-pm-0")["start"], 895);
    check(&shift, 420);
    for b in shift["items"].as_array().unwrap() {
        assert!(b["kind"] != "GO" && b["kind"] != "HOME");
        if b["work"] == true {
            assert!(b["start"].as_i64().unwrap() >= 840 && b["end"].as_i64().unwrap() <= 1020);
        }
    }
    r["changes"]["shift"] = json!({"start":600,"end":1020});
    let all = plan(&r);
    assert_eq!(item(&all, "lunch")["start"], 720);
    assert!(!all["items"]
        .as_array()
        .unwrap()
        .iter()
        .any(|b| b["work"] == true
            && b["start"].as_i64().unwrap() < 840
            && b["end"].as_i64().unwrap() > 720));
    r["changes"]["shift"] = json!({"start":780,"end":830});
    assert_ne!(plan(&r)["issues"], json!([]));
    r["changes"] = json!({"workday":true});
    assert_eq!(item(&plan(&r), "go")["end"], 540);
}

#[test]
fn lunch_and_quiet_time_follow_separate_clocks() {
    let mut req = request();
    req["profile"]["nap"] = json!(false);
    req["profile"]["lunch"] = json!(703);
    req["profile"]["restStart"] = json!(763);
    req["profile"]["resume"] = json!(815);
    for pace in ["USUAL", "LIGHT", "LONG"] {
        req["pace"] = json!(pace);
        let out = plan(&req);
        check(&out, 420);
        assert_eq!(item(&out, "lunch")["start"], 703);
        assert_eq!(item(&out, "lunch")["end"], 738);
        let quiet = item(&out, "rest-763");
        assert_eq!(quiet["kind"], "QUIET");
        assert_eq!(quiet["start"], 763);
        assert_eq!(quiet["end"], 815);
        assert_eq!(quiet["notify"], true);
        assert_eq!(item(&out, "work-815")["start"], 815);
        assert!(out["items"].as_array().unwrap().iter().all(|b| {
            b["end"].as_i64().unwrap() <= 703
                || b["start"].as_i64().unwrap() >= 815
                || b["work"] == false
        }));
    }
}

#[test]
fn nap_is_optional_and_does_not_duplicate_the_rest_reminder() {
    let mut req = request();
    req["profile"]["restStart"] = json!(737);
    let out = plan(&req);
    check(&out, 420);
    assert_eq!(item(&out, "lunch")["end"], 737);
    assert_eq!(item(&out, "nap")["start"], 737);
    assert_eq!(item(&out, "nap")["end"], 757);
    assert_eq!(item(&out, "rest-757")["notify"], false);
    assert_eq!(item(&out, "rest-757")["end"], 840);
    req["changes"] = json!({"events":[{"start":760,"end":790,"name":"会议","working":true}]});
    let busy = plan(&req);
    check(&busy, 420);
    assert_eq!(item(&busy, "rest-757")["end"], 760);
    assert_eq!(item(&busy, "rest-790")["end"], 840);
    assert_eq!(item(&busy, "event-760")["kind"], "EVENT");
}

#[test]
fn no_water_advice_if_unknown() {
    let mut req = request();
    req["profile"]["water"] = json!(false);
    let out = plan(&req);
    assert!(!out.to_string().contains("N02"));
    assert!(!out.to_string().contains("喝点水"));
    req["profile"]["age"] = json!("UNKNOWN");
    let unknown = plan(&req);
    assert!(!unknown.to_string().contains("S01"));
    assert!(!unknown.to_string().contains("M01"));
}

#[test]
fn sleep_bias_and_report_override() {
    let mut req = request();
    let estimate = plan(&json!({
        "op":"estimate", "today":{"sleepMinutes":410},
        "history":[{"sleepMinutes":450},{"sleepMinutes":440},{"sleepMinutes":460}]
    }));
    assert_eq!(estimate["sleepDelta"], -40);
    assert_eq!(estimate["signals"], json!(["SHORT_SLEEP"]));
    req["state"] = estimate["status"].clone();
    assert_eq!(plan(&req)["pace"], "LIGHT");
    req["changes"]["energy"] = json!("NORMAL");
    assert_eq!(plan(&req)["pace"], "USUAL");
    req["later"] = json!(4);
    assert_eq!(plan(&req)["pace"], "LONG");
}

#[test]
fn candidates_are_distinct_and_keep_the_best_feasible_pace() {
    let mut req = request();
    req["op"] = json!("choices");
    req["state"] = json!("EASE");
    let options = plan(&req);
    assert_eq!(options["local"]["pace"], "LIGHT");
    assert_eq!(options["local"], options["choices"][0]);
    assert_eq!(options["choices"].as_array().unwrap().len(), 3);
    for candidate in options["choices"].as_array().unwrap() {
        assert_eq!(candidate["issues"], json!([]));
        check(candidate, 420);
    }
    req["profile"]["short"] = json!(false);
    req["profile"]["movement"] = json!(false);
    assert_eq!(plan(&req)["choices"].as_array().unwrap().len(), 1);
    req["changes"]["overtime"] = json!(1380);
    let no_options = plan(&req);
    assert_eq!(no_options["choices"], json!([]));
    assert_ne!(no_options["local"]["issues"], json!([]));
}

#[test]
fn feedback_keeps_history_and_respects_fixed_blocks() {
    let mut req = request();
    req["previous"] = plan(&req);
    req["op"] = json!("respond");
    req["offset"] = json!(597);
    req["itemId"] = json!("break-am-0");
    req["response"] = json!("DONE");
    let done = plan(&req);
    check(&done["plan"], 420);
    assert_eq!(item(&done["plan"], "break-am-0")["end"], 597);
    assert_eq!(item(&done["plan"], "work-600")["start"], 597);
    req["response"] = json!("LATER");
    let late = plan(&req);
    assert_eq!(late["changes"]["deferred"]["break-am-0"], 607);
    assert_eq!(item(&late["plan"], "break-am-0")["start"], 607);
    check(&late["plan"], 420);
    req["response"] = json!("SKIP");
    let skip = plan(&req);
    assert_eq!(skip["changes"]["skipped"], json!(["break-am-0"]));
    check(&skip["plan"], 420);
    req["itemId"] = json!("night");
    assert_eq!(plan(&req)["error"], "当前时段不能改动");
    req["itemId"] = json!("missing");
    assert_eq!(plan(&req)["error"], "日程已更新");
}

#[test]
fn extra_time_and_overtime() {
    let mut req = request();
    req["changes"]["extra"] = json!(60);
    let out = plan(&req);
    check(&out, 420);
    let extra = item(&out, "extra");
    assert_eq!(
        extra["end"].as_i64().unwrap() - extra["start"].as_i64().unwrap(),
        60
    );
    req["changes"] = json!({"overtime":1290});
    let out = plan(&req);
    assert_eq!(item(&out, "home")["start"], 1290);
    check(&out, 420);
    req["changes"] = json!({"overtime":1380});
    assert_ne!(plan(&req)["issues"], json!([]));
}

#[test]
fn meetings_and_conflicts() {
    let mut req = request();
    req["changes"] = json!({"events":[{"start":590,"end":630,"name":"会议","working":true}]});
    let out = plan(&req);
    check(&out, 420);
    assert_eq!(item(&out, "event-590")["start"], 590);
    assert!(!out["items"]
        .as_array()
        .unwrap()
        .iter()
        .any(|v| v["kind"] == "PAUSE" && v["start"] == 595));
    req["changes"]["net"] = json!(420);
    assert_ne!(plan(&req)["issues"], json!([]));
    req["changes"]["events"][0]["start"] = json!(512);
    assert!(plan(&req)["issues"][0].as_str().unwrap().contains("重叠"));
}

#[test]
fn skip_and_delay() {
    let mut req = request();
    req["changes"] = json!({"deferred":{"break-am-0":605},"skipped":["inbox"]});
    let out = plan(&req);
    check(&out, 420);
    assert_eq!(item(&out, "break-am-0")["start"], 605);
    assert_eq!(item(&out, "break-am-1")["start"], 655);
    assert!(!out.to_string().contains("\"inbox\""));
}

#[test]
fn busy_time_only_moves_overlapping_breaks() {
    let mut req = request();
    let before = plan(&req);
    req["changes"]["events"] = json!([{"start":590,"end":620,"working":true,"name":"会议"}]);
    let after = plan(&req);
    check(&after, 420);
    assert_eq!(item(&before, "break-am-1"), item(&after, "break-am-1"));
    assert_eq!(item(&before, "break-pm-0"), item(&after, "break-pm-0"));
    assert_eq!(item(&before, "dinner"), item(&after, "dinner"));
}

#[test]
fn stable_coverage_different_hours() {
    for bed in [0, 60, 1320, 1380] {
        for minutes in [0, 10, 25, 60] {
            for pace in ["USUAL", "LIGHT", "LONG"] {
                for workday in [true, false] {
                    let mut req = request();
                    req["changes"]["workday"] = json!(workday);
                    req["profile"]["minutes"] = json!(minutes);
                    req["profile"]["bed"] = json!(bed);
                    req["pace"] = json!(pace);
                    let out = plan(&req);
                    check(&out, 420);
                    if !workday {
                        assert!(!out.to_string().contains("\"WORK\""))
                    }
                }
            }
        }
    }
}
