use serde_json::{json, Value};
fn run(i: &Value) -> Value {
    serde_json::from_str(&dayplan::plan(&i.to_string()).unwrap()).unwrap()
}
fn day() -> Value {
    let req = json!({"date":"2025-06-17","weekday":2,"later":0,"done":0,
        "profile":{"wake":450,"breakfast":480,"office":540,"lunch":720,"restStart":765,
            "resume":810,"leave":1080,"dinner":1140,"bed":1380,"days":[1,2,3,4,5],
            "commute":30,"short":true,"age":"UNKNOWN","water":true,"movement":true,
            "nap":false,"outdoor":true,"coffee":false,"minutes":20,"personal":0,
            "goal":"test","hasMessages":false},
        "changes":{"workday":false}});
    json!({"op":"wellbeing","nowSeconds":620*60,"plan":run(&req),"profile":req["profile"],
        "status":"UNKNOWN","noExercise":false})
}
#[test]
fn records_food_and_energy_without_generating_dietary_decisions() {
    let mut i = day();
    i["nowSeconds"] = json!(835 * 60);
    i["energy"] = json!({"days":[[{"minute":800,"amount":510,"estimateHigh":850,"manual":true}]]});
    i["done"] = json!(["breakfast", "lunch"]);
    let v = run(&i);
    assert_eq!(v["mealsDone"], 2);
    assert_eq!(v["energy"]["estimateLow"], 510);
    assert_eq!(v["energy"]["estimateHigh"], 850);
    assert_eq!(v["advice"], json!([]));
}
#[test]
fn independent_switches_cannot_create_hydration_predictions() {
    let mut i = day();
    for a in ["UNKNOWN", "ADULT"] {
        i["profile"]["age"] = json!(a);
        assert!(run(&i)["hydration"]["next"].is_null());
    }
}
