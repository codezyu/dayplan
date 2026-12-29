use crate::{
    records::{Batch, Point, Stage},
    sleep::sessions,
    Result,
};
use rusqlite::{params, Connection, OpenFlags};
use serde::Serialize;
use serde_json::{json, Value};
use std::{
    collections::BTreeMap,
    fs::File,
    io::{BufWriter, Write},
    path::Path,
};

pub fn open(path: &str) -> Result<Connection> {
    let db = Connection::open(path)?;
    db.execute_batch("PRAGMA user_version=1;
        CREATE TABLE IF NOT EXISTS points(t INTEGER NOT NULL,metric TEXT NOT NULL,v INTEGER NOT NULL,
            PRIMARY KEY(t,metric)) WITHOUT ROWID;
        CREATE INDEX IF NOT EXISTS by_metric ON points(metric,t);
        CREATE TABLE IF NOT EXISTS stages(start INTEGER NOT NULL,end INTEGER NOT NULL,phase INTEGER NOT NULL,
            source INTEGER NOT NULL,PRIMARY KEY(start,source)) WITHOUT ROWID;")?;
    Ok(db)
}

pub fn ingest(db: &mut Connection, batch: Batch) -> Result<Value> {
    let (points, stages) = batch.expand()?;
    let tx = db.transaction()?;
    let mut changed_points = 0;
    let mut changed_stages = 0;
    {
        let mut p = tx.prepare(
            "INSERT INTO points VALUES(?,?,?) ON CONFLICT(t,metric) DO UPDATE
             SET v=excluded.v WHERE points.v<>excluded.v",
        )?;
        for Point(t, k, v) in &points {
            changed_points += p.execute(params![t, k, v])?;
        }
        let mut s = tx.prepare(
            "INSERT INTO stages VALUES(?,?,?,?) ON CONFLICT(start,source) DO UPDATE
             SET end=excluded.end,phase=excluded.phase
             WHERE stages.end<>excluded.end OR stages.phase<>excluded.phase",
        )?;
        for Stage(a, b, kind, source) in &stages {
            if *a > 0 && a < b {
                changed_stages += s.execute(params![a, b, kind, source])?;
            }
        }
    }
    tx.commit()?;
    Ok(json!({"points":changed_points,"stages":changed_stages}))
}

/// Only use committed samples as resume points. Totals, scores and HRV are independently
/// timestamped; using them here could skip the last pages of an interrupted transfer.
pub fn sync_heads(db: &Connection, until: i64) -> Result<Value> {
    let mut latest = db.prepare("SELECT MAX(t) FROM points WHERE metric=?1 AND t<=?2")?;
    let mut activity = 0i64;
    for metric in ["steps", "distance", "energy", "hr", "rest", "spo2"] {
        let at: Option<i64> = latest.query_row(params![metric, until], |r| r.get(0))?;
        activity = activity.max(at.unwrap_or_default());
    }
    let stress: Option<i64> = latest.query_row(params!["stress", until], |r| r.get(0))?;
    // Each completed interval is [start,end). Rebuilding the last session and using its
    // start here used to download an entire previous night on every daytime refresh.
    let (legacy, file): (Option<i64>, Option<i64>) = db.query_row(
        "SELECT MAX(CASE WHEN source=1 THEN end END),
                MAX(CASE WHEN source IN (0,2) THEN end END)
         FROM stages WHERE start BETWEEN ?1 AND ?2 AND end<=?2 AND end>start",
        params![until - 7 * 86400, until],
        |r| Ok((r.get(0)?, r.get(1)?)),
    )?;
    Ok(json!({"activity":activity,"sleep":legacy,"sleepFile":file,"stress":stress}))
}

#[derive(Default, Serialize)]
struct Day {
    start: i64,
    metrics: BTreeMap<String, i64>,
    nights: i64,
    nap: i64,
}

pub fn dashboard(db: &Connection, bounds: Vec<i64>) -> Result<Value> {
    if bounds.len() < 2 || !bounds.windows(2).all(|x| x[1] > x[0]) {
        return Err("无效日期区间".into());
    }
    let mut days: Vec<_> = bounds[..bounds.len() - 1]
        .iter()
        .map(|&start| Day {
            start,
            ..Day::default()
        })
        .collect();
    let begin = bounds[0];
    let end = *bounds.last().unwrap();
    let focus = days.last().unwrap().start;
    let mut query = db.prepare(
        "SELECT start,end,phase,source FROM stages WHERE end>=? AND start<? ORDER BY start",
    )?;
    let stages = query
        .query_map(params![begin - 86400, end + 86400], |r| {
            Ok(Stage(r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
        })?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    let mut wake = vec![];
    for s in sessions(stages) {
        if s.end < begin || s.end >= end {
            continue;
        }
        let d = &mut days[bounds.partition_point(|&b| b <= s.end) - 1];
        if s.nap {
            d.nap += s.recorded;
        } else {
            d.nights += s.recorded;
        }
        *d.metrics.entry("sleep".into()).or_default() += s.recorded;
        if s.end >= focus {
            wake.push(s);
        }
    }
    let points_from = wake.first().map_or(focus, |s| s.start.min(focus));
    let mut points = vec![];
    let mut query = db.prepare("SELECT t,metric,v FROM points WHERE t>=? AND t<? ORDER BY t")?;
    let rows = query.query_map(params![begin.min(points_from), end], |r| {
        Ok(Point(r.get(0)?, r.get(1)?, r.get(2)?))
    })?;
    let mut aggregates: Vec<BTreeMap<String, (i64, i64)>> =
        (0..days.len()).map(|_| BTreeMap::new()).collect();
    let mut totals = vec![BTreeMap::new(); days.len()];
    for r in rows {
        let p = r?;
        if p.0 >= begin {
            let i = bounds.partition_point(|&b| b <= p.0) - 1;
            if let Some(metric) = p.1.strip_prefix("total_") {
                // 07/03 tag 06 has no verified scale on Band 8. Keep it in
                // the raw series/backups, but never publish it as kcal.
                if metric != "energy" {
                    totals[i].insert(metric.to_owned(), p.2 as i64);
                }
            } else {
                let item = aggregates[i].entry(p.1.clone()).or_default();
                item.0 += p.2 as i64;
                item.1 += 1;
            }
        }
        if p.0 >= points_from {
            points.push(p);
        }
    }
    for ((day, stats), reported) in days.iter_mut().zip(aggregates).zip(totals) {
        for (metric, (sum, count)) in stats {
            let value = match metric.as_str() {
                // 07/0B samples are cal, including in existing databases.
                // Convert once per local day so sub-kcal minutes add up.
                "energy" => sum / 1000,
                "steps" | "distance" => sum,
                _ => (sum + count / 2) / count,
            };
            day.metrics.insert(metric, value);
        }
        // A reported total covers the full day even if the band has pruned older pages.
        for (k, v) in reported {
            let entry = day.metrics.entry(k).or_default();
            *entry = (*entry).max(v);
        }
    }
    Ok(json!({"days":days,"sessions":wake,"points":points}))
}

pub fn export(db: &Connection, path: &str, format: &str) -> Result<Value> {
    if format == "sqlite" {
        db.backup(rusqlite::DatabaseName::Main, path, None)?;
        return Ok(json!({}));
    }
    let mut output = BufWriter::new(File::create(path)?);
    let csv = format == "csv";
    if csv {
        writeln!(output, "start_unix,end_unix,metric,value,source")?;
    } else {
        write!(output, "{{\"version\":1,\"points\":[")?;
    }
    let mut q = db.prepare("SELECT t,metric,v FROM points ORDER BY t,metric")?;
    for (i, row) in q
        .query_map([], |r| Ok(Point(r.get(0)?, r.get(1)?, r.get(2)?)))?
        .enumerate()
    {
        let p = row?;
        if csv {
            writeln!(output, "{},,{},{},band", p.0, p.1, p.2)?;
        } else {
            if i > 0 {
                write!(output, ",")?;
            }
            serde_json::to_writer(&mut output, &p)?;
        }
    }
    if !csv {
        write!(output, "],\"stages\":[")?;
    }
    let mut q = db.prepare("SELECT start,end,phase,source FROM stages ORDER BY start,source")?;
    for (i, row) in q
        .query_map([], |r| {
            Ok(Stage(r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
        })?
        .enumerate()
    {
        let s = row?;
        if csv {
            writeln!(output, "{},{},sleep_phase,{},{}", s.0, s.1, s.2, s.3)?;
        } else {
            if i > 0 {
                write!(output, ",")?;
            }
            serde_json::to_writer(&mut output, &s)?;
        }
    }
    if !csv {
        write!(output, "]}}")?;
    }
    output.flush()?;
    Ok(json!({}))
}

pub fn restore(db: &mut Connection, path: &str) -> Result<Value> {
    import(db, path, true)
}

/// The old Dayplan installation may hold samples no longer present in Band.
/// Incoming measurements replace only the same timestamp, metric or sleep source.
pub fn merge(db: &mut Connection, path: &str) -> Result<Value> {
    import(db, path, false)
}

fn import(db: &mut Connection, path: &str, replace: bool) -> Result<Value> {
    let input = Connection::open_with_flags(Path::new(path), OpenFlags::SQLITE_OPEN_READ_ONLY)?;
    if input.query_row("PRAGMA user_version", [], |r| r.get::<_, i64>(0))? != 1 {
        return Err("请选择 Band 导出的 SQLite 备份".into());
    }
    let tx = db.transaction()?;
    if replace {
        tx.execute_batch("DELETE FROM points; DELETE FROM stages;")?;
    }
    {
        let mut points = tx.prepare("INSERT OR REPLACE INTO points VALUES(?,?,?)")?;
        let mut stages = tx.prepare("INSERT OR REPLACE INTO stages VALUES(?,?,?,?)")?;
        let mut q = input.prepare("SELECT t,metric,v FROM points")?;
        let mut rows = q.query([])?;
        while let Some(r) = rows.next()? {
            points.execute(params![
                r.get::<_, i64>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, i32>(2)?
            ])?;
        }
        let mut q = input.prepare("SELECT start,end,phase,source FROM stages")?;
        let mut rows = q.query([])?;
        while let Some(r) = rows.next()? {
            stages.execute(params![
                r.get::<_, i64>(0)?,
                r.get::<_, i64>(1)?,
                r.get::<_, u8>(2)?,
                r.get::<_, u8>(3)?
            ])?;
        }
    }
    tx.commit()?;
    Ok(json!({}))
}

#[cfg(test)]
mod tests {
    use super::*;
    fn fixture(db: &mut Connection) {
        let text = r#"{"points":[[86401,"steps",17],[86405,"steps",3],[86405,"hr",71],[86408,"hr",72],[86406,"total_steps",62],[86300,"hr",52]],"stages":[[86000,86500,0,0],[86400,86460,4,2],[90000,90600,5,2]]}"#;
        ingest(db, serde_json::from_str(text).unwrap()).unwrap();
    }
    #[test]
    fn migration_is_repeatable_and_preserves_dayplan_only_samples() {
        let mut db = open(":memory:").unwrap();
        fixture(&mut db);
        let p = std::env::temp_dir().join(format!("band-migration-{}.db", std::process::id()));
        let path = p.to_str().unwrap();
        {
            let mut old = open(path).unwrap();
            ingest(&mut old,serde_json::from_str(r#"{"points":[[86401,"steps",53],[86500,"hr",60]],"stages":[[86400,86560,1,2]]}"#).unwrap()).unwrap();
        }
        for _ in 0..2 {
            merge(&mut db, path).unwrap();
            assert_eq!(
                db.query_row("SELECT SUM(v) FROM points WHERE metric='steps'", [], |r| {
                    r.get::<_, i64>(0)
                })
                .unwrap(),
                56
            );
            assert_eq!(
                db.query_row("SELECT count(*) FROM points WHERE metric='hr'", [], |r| r
                    .get::<_, i64>(
                    0
                ))
                .unwrap(),
                4
            );
            assert_eq!(
                db.query_row("SELECT count(*) FROM stages", [], |r| r.get::<_, i64>(0))
                    .unwrap(),
                3
            );
        }
        Connection::open(path)
            .unwrap()
            .execute("DROP TABLE stages", [])
            .unwrap();
        db.execute("UPDATE points SET v=18 WHERE t=86401", [])
            .unwrap();
        assert!(merge(&mut db, path).is_err());
        assert_eq!(
            db.query_row("SELECT v FROM points WHERE t=86401", [], |r| r
                .get::<_, i64>(0))
                .unwrap(),
            18
        );
        std::fs::remove_file(p).unwrap();
    }

    #[test]
    fn page_replay_and_midnight() {
        let mut db = open(":memory:").unwrap();
        fixture(&mut db);
        fixture(&mut db);
        let r = dashboard(&db, vec![0, 86400, 172800]).unwrap();
        assert_eq!(r["days"][1]["metrics"]["steps"], 62);
        assert_eq!(r["days"][1]["metrics"]["hr"], 72);
        assert_eq!(r["days"][1]["nights"], 440);
        assert_eq!(r["days"][1]["nap"], 600);
        assert_eq!(r["days"][1]["metrics"]["sleep"], 1040);
        assert!(r["days"][0]["metrics"]["sleep"].is_null());
        assert_eq!(r["points"].as_array().unwrap().len(), 6);
    }
    #[test]
    fn energy_uses_the_daily_sum_of_calories_and_keeps_original_samples() {
        let mut db = open(":memory:").unwrap();
        let batch = json!({"points":[
            [86400, "steps", 250], [86400, "energy", 3456],
            [86460, "energy", 60000], [86520, "energy", 60000],
            [86523, "total_steps", 4567], [86523, "total_energy", 123],
            [172800, "energy", 750], [172860, "energy", 750],
            [259200, "energy", 0], [345600, "total_energy", 3456]
        ]});
        for _ in 0..2 {
            ingest(&mut db, serde_json::from_value(batch.clone()).unwrap()).unwrap();
        }
        let r = dashboard(&db, vec![86400, 172800, 259200, 345600, 432000]).unwrap();
        assert_eq!(r["days"][0]["metrics"]["steps"], 4567);
        assert_eq!(r["days"][0]["metrics"]["energy"], 123);
        assert_eq!(r["days"][1]["metrics"]["energy"], 1);
        assert_eq!(r["days"][2]["metrics"]["energy"], 0);
        assert!(r["days"][3]["metrics"]["energy"].is_null());
        let d = dashboard(&db, vec![86400, 172800]).unwrap();
        assert_eq!(d["days"][0]["metrics"]["energy"], 123);
        assert!(d["points"]
            .as_array()
            .unwrap()
            .contains(&json!([86400, "energy", 3456])));
    }

    #[test]
    fn raw_total_cannot_override_minute_calories() {
        let mut db = open(":memory:").unwrap();
        let raw = r#"{"minutes":[[86400,"0600fa0d80"]],"points":[[86410,"total_energy",3456]]}"#;
        ingest(&mut db, serde_json::from_str(raw).unwrap()).unwrap();
        let r = dashboard(&db, vec![86400, 172800]).unwrap();
        assert_eq!(r["days"][0]["metrics"]["steps"], 250);
        assert_eq!(r["days"][0]["metrics"]["energy"], 3);
    }

    #[test]
    fn sync_heads_only_advance_with_their_own_committed_records() {
        let mut db = open(":memory:").unwrap();
        assert_eq!(sync_heads(&db, 100000).unwrap()["activity"], 0);
        let page = r#"{"points":[[97500,"hr",65],[97560,"steps",8],[99000,"total_steps",1080],
                    [99700,"stress",41],[99900,"hrv",21],[990000,"hr",72]],
                    "stages":[[77000,82000,1,1],[82000,83000,3,1],
                    [73000,79000,1,2],[79000,90000,3,2],[90000,91000,2,2]]}"#;
        ingest(&mut db, serde_json::from_str(page).unwrap()).unwrap();
        let heads = sync_heads(&db, 100000).unwrap();
        assert_eq!(
            heads,
            json!({"activity":97560,"sleep":83000,"sleepFile":91000,"stress":99700})
        );
        let empty = Batch::default();
        ingest(&mut db, empty).unwrap();
        assert_eq!(sync_heads(&db, 100000).unwrap(), heads);
        let more = r#"{"points":[[97620,"spo2",98]]}"#;
        ingest(&mut db, serde_json::from_str(more).unwrap()).unwrap();
        assert_eq!(sync_heads(&db, 100000).unwrap()["activity"], 97620);
    }

    #[test]
    fn sleep_progress_includes_naps_and_backfill_only_writes_changes() {
        let mut db = open(":memory:").unwrap();
        let batch = json!({"stages":[[42000,68000,1,2],[68000,70000,3,2],
                         [82000,84000,5,2],[83000,85000,1,1],[91000,97000,1,2]]});
        let saved = ingest(&mut db, serde_json::from_value(batch.clone()).unwrap()).unwrap();
        assert_eq!(saved["stages"], 5);
        let heads = sync_heads(&db, 92000).unwrap();
        assert_eq!(heads["sleepFile"], 84000);
        assert_eq!(heads["sleep"], 85000);
        let repeated = ingest(&mut db, serde_json::from_value(batch).unwrap()).unwrap();
        assert_eq!(repeated["stages"], 0);
        let patch = json!({"stages":[[82000,84500,5,2],[68000,70000,3,2]]});
        let diff = ingest(&mut db, serde_json::from_value(patch).unwrap()).unwrap();
        assert_eq!(diff["stages"], 1);
        assert_eq!(sync_heads(&db, 92000).unwrap()["sleepFile"], 84500);
        assert_eq!(dashboard(&db, vec![1, 90000]).unwrap()["days"][0]["nap"], 2500);
    }

    #[test]
    fn export_and_restore() {
        let mut db = open(":memory:").unwrap();
        fixture(&mut db);
        let path = std::env::temp_dir().join(format!("band-export-{}", std::process::id()));
        let file = path.to_str().unwrap();
        export(&db, file, "json").unwrap();
        let j: Value = serde_json::from_slice(&std::fs::read(file).unwrap()).unwrap();
        assert_eq!(j["stages"].as_array().unwrap().len(), 3);
        export(&db, file, "csv").unwrap();
        assert_eq!(std::fs::read_to_string(file).unwrap().lines().count(), 10);
        std::fs::remove_file(file).unwrap();
        export(&db, file, "sqlite").unwrap();
        let mut other = open(":memory:").unwrap();
        restore(&mut other, file).unwrap();
        assert_eq!(
            dashboard(&other, vec![86400, 172800]).unwrap(),
            dashboard(&db, vec![86400, 172800]).unwrap()
        );
        std::fs::remove_file(file).unwrap();
    }
}
