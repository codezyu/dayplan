use serde_json::{json, Value};

fn run(request: &Value) -> Value {
    serde_json::from_str(&dayplan::plan(&request.to_string()).unwrap()).unwrap()
}

fn work_intervals(plan: &Value) -> Vec<(i64, i64)> {
    plan["items"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|block| block["work"] == true)
        .map(|block| {
            (
                block["start"].as_i64().unwrap(),
                block["end"].as_i64().unwrap(),
            )
        })
        .collect()
}

#[test]
fn offline_time_corrects_computer_exposure_without_changing_phone_or_work() {
    // The fixed appointment ends the first work interval at 11:15. Later work
    // stays on the calendar, but has not yet contributed to screen exposure.
    let mut request = json!({
        "date":"2026-12-28","weekday":1,"later":0,"done":0,
        "profile":{"wake":480,"breakfast":510,"office":630,"lunch":780,"restStart":810,
            "resume":840,"leave":1260,"dinner":1110,"bed":1410,"days":[1,2,3,4,5],
            "commute":30,"short":false,"age":"ADULT","water":true,"movement":false,
            "nap":false,"outdoor":false,"coffee":false,"minutes":0,"personal":0,
            "goal":"个人计划","hasMessages":false},
        "changes":{"events":[{"name":"预约","start":675,"end":690,"working":false}]}
    });
    let plan = run(&request);
    let work = work_intervals(&plan);
    assert_eq!(work[0], (630, 675));
    let mut input = json!({
        "op":"wellbeing", "nowSeconds":685 * 60, "status":"UNKNOWN",
        "profile":request["profile"], "plan":plan, "noExercise":false,
        "phone":[[665 * 60,685 * 60]]
    });
    let original = run(&input);
    assert_eq!(original["exposure"]["computerMinutes"], 45);
    assert_eq!(original["exposure"]["phoneMinutes"], 20);
    assert_eq!(original["exposure"]["screenMinutes"], 55);
    assert_eq!(original["exposure"]["overlapMinutes"], 10);
    assert_eq!(original["exposure"]["lastHour"], 55);
    assert_eq!(original["exposure"]["lastHalfHour"], 30);

    input["awayFromComputer"] = json!([[630 * 60, 675 * 60]]);
    let corrected = run(&input);
    assert_eq!(corrected["exposure"]["computerMinutes"], 0);
    assert_eq!(corrected["exposure"]["phoneMinutes"], 20);
    assert_eq!(corrected["exposure"]["screenMinutes"], 20);
    assert_eq!(corrected["exposure"]["overlapMinutes"], 0);
    assert_eq!(corrected["exposure"]["lastHour"], 20);
    assert_eq!(corrected["exposure"]["lastHalfHour"], 20);
    assert_eq!(corrected["exposure"]["recentMinutes"], 20);

    request["op"] = json!("choices");
    request["previous"] = plan;
    request["offset"] = json!(685);
    request["regulation"] = corrected["body"]["regulation"].clone();
    let updated = run(&request);
    assert_eq!(updated["local"]["issues"], json!([]));
    assert_eq!(work_intervals(&updated["local"]), work);

    // Unsorted, overlapping corrections remove 10:40–10:55 only once. The
    // 11:10–11:20 correction overlaps five work minutes and leaves phone intact.
    input["awayFromComputer"] = json!([
        [670 * 60, 680 * 60],
        [645 * 60, 655 * 60],
        [-1200, -60],
        [640 * 60, 650 * 60]
    ]);
    let partial = run(&input);
    assert_eq!(partial["exposure"]["computerMinutes"], 25);
    assert_eq!(partial["exposure"]["phoneMinutes"], 20);
    assert_eq!(partial["exposure"]["screenMinutes"], 40);
    assert_eq!(partial["exposure"]["recentMinutes"], 30);
    assert_eq!(partial["exposure"]["lastTwoHours"], 40);

    input["nowSeconds"] = json!(630 * 60 + 35);
    input["awayFromComputer"] = json!([]);
    input["phone"] = json!([[630 * 60 - 35, 630 * 60]]);
    let adjacent = run(&input);
    assert_eq!(adjacent["exposure"]["overlapMinutes"], 0);
    assert_eq!(adjacent["exposure"]["lastHalfHour"], 1);
}
