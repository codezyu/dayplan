//! Band's offline health and sleep engine. All timestamps in the database are UTC seconds.
mod records;
mod sleep;
mod store;
type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;

pub fn execute(path: &str, op: &str, input: &str) -> Result<String> {
    let mut db = store::open(path)?;
    let response = match op {
        "ingest" => store::ingest(&mut db, serde_json::from_str(input)?)?,
        "sync_heads" => store::sync_heads(&db, input.parse()?)?,
        "dashboard" => store::dashboard(&db, serde_json::from_str(input)?)?,
        "restore" => store::restore(&mut db, input)?,
        "merge" => store::merge(&mut db, input)?,
        "csv" | "json" | "sqlite" => store::export(&db, input, op)?,
        _ => return Err("未知操作".into()),
    };
    Ok(serde_json::to_string(&response)?)
}

#[cfg(target_os = "android")]
mod android {
    use super::*;
    use jni::{
        objects::{JObject, JString},
        sys::jstring,
        JNIEnv,
    };

    #[no_mangle]
    pub extern "system" fn Java_com_codezyu_band_data_BandCore_run(
        mut env: JNIEnv,
        _this: JObject,
        db: JString,
        op: JString,
        args: JString,
    ) -> jstring {
        let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<jstring> {
            let path: String = env.get_string(&db)?.into();
            let operation: String = env.get_string(&op)?.into();
            let input: String = env.get_string(&args)?.into();
            let text = execute(&path, &operation, &input)?;
            Ok(env.new_string(text)?.into_raw())
        }));
        let message = match res {
            Ok(Ok(value)) => return value,
            Ok(Err(e)) => e.to_string(),
            Err(_) => String::from("本地记录处理失败"),
        };
        let _ = env.throw_new("java/io/IOException", message);
        std::ptr::null_mut()
    }
}

#[test]
fn command_contract() {
    let r = execute(":memory:", "dashboard", "[1,86401]").unwrap();
    let v: serde_json::Value = serde_json::from_str(&r).unwrap();
    assert_eq!(v["days"][0]["metrics"], serde_json::json!({}));
    assert!(execute(":memory:", "ingest", "{").is_err());
}
