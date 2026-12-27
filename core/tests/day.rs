use serde_json::{json, Value};

fn request() -> Value {
    json!({
        "profile":{"wake":420,"office":540,"lunch":720,"restStart":780,"resume":840,"leave":1080,"bed":1380,
            "days":[1,2,3,4,5],"commute":30,"short":true,"age":"ADULT","water":true,
            "movement":true,"nap":true,"outdoor":true,"coffee":false,"minutes":25,"personal":0,
            "goal":"个人计划","hasMessages":true},
        "changes":{"energy":"AUTO"},"date":"2026-12-28","weekday":1,"later":0,"done":0
    })
}

fn plan(req: &Value) -> Value {
    serde_json::from_str(&dayplan::plan(&req.to_string()).unwrap()).unwrap()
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
        json!(["W01", "W02", "M01", "N02"])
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
    req["delta"] = json!(-40);
    assert_eq!(plan(&req)["pace"], "LIGHT");
    req["changes"]["energy"] = json!("NORMAL");
    assert_eq!(plan(&req)["pace"], "USUAL");
    req["later"] = json!(4);
    assert_eq!(plan(&req)["pace"], "LONG");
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
