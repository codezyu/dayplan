package com.codezyu.dayplan

import android.database.sqlite.SQLiteDatabase

/** Unix seconds. For a sleep stage, value is the exclusive end time in seconds. */
internal data class BandSample(
    val t: Long,
    val metric: String,
    val value: Long,
    val source: Int? = null,
    val phase: Int? = null,
)

internal data class BandStamp(
    val readAtMs: Long,
    val lastSyncMs: Long?,
    val activityCheckMs: Long?,
    val count: Long,
)

internal fun SQLiteDatabase.createBandTimeline() {
    execSQL(
        """CREATE TABLE band_points(
            t INTEGER NOT NULL, metric TEXT NOT NULL, value INTEGER NOT NULL,
            PRIMARY KEY(t,metric)) WITHOUT ROWID"""
    )
    execSQL(
        """CREATE TABLE band_stages(
            t INTEGER NOT NULL, source INTEGER NOT NULL, end_s INTEGER NOT NULL,
            phase INTEGER NOT NULL, PRIMARY KEY(t,source)) WITHOUT ROWID"""
    )
    execSQL(
        """CREATE TABLE band_stamp(
            id INTEGER PRIMARY KEY, read_ms INTEGER NOT NULL, sync_ms INTEGER,
            activity_check_ms INTEGER, sample_count INTEGER NOT NULL)"""
    )
}

internal fun Store.bandStamp(): BandStamp? =
    readableDatabase
        .rawQuery(
            "SELECT read_ms,sync_ms,activity_check_ms,sample_count FROM band_stamp WHERE id=1",
            null,
        )
        .use { row ->
            if (!row.moveToFirst()) null
            else
                BandStamp(
                    row.getLong(0),
                    if (row.isNull(1)) null else row.getLong(1),
                    if (row.isNull(2)) null else row.getLong(2),
                    row.getLong(3),
                )
        }

private inline fun Store.writeTimeline(write: SQLiteDatabase.() -> Unit) {
    val db = writableDatabase
    db.beginTransaction()
    try {
        db.write()
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

/** A failed or interrupted import leaves both the former samples and their stamp intact. */
internal fun Store.replaceBand(
    from: Long,
    until: Long,
    rows: Sequence<BandSample>,
    readAtMs: Long,
    lastSyncMs: Long?,
    activityCheckMs: Long?,
) = writeTimeline {
    if (from == 0L) {
        deleteBandTimeline()
    } else {
        val bounds = arrayOf(from.toString(), until.toString())
        delete("band_points", "t>=? AND t<?", bounds)
        delete("band_stages", "t>=? AND t<?", bounds)
    }
    val pointSql = "INSERT OR REPLACE INTO band_points(t,metric,value) VALUES(?,?,?)"
    val stageSql = "INSERT OR REPLACE INTO band_stages(t,source,end_s,phase) VALUES(?,?,?,?)"
    compileStatement(pointSql).use { point ->
        compileStatement(stageSql).use { stage ->
            for (row in rows) {
                require(row.t >= from && row.t < until)
                if (row.metric == "stage") {
                    stage.bindLong(1, row.t)
                    stage.bindLong(2, requireNotNull(row.source).toLong())
                    stage.bindLong(3, row.value)
                    stage.bindLong(4, requireNotNull(row.phase).toLong())
                    stage.execute()
                } else {
                    point.bindLong(1, row.t)
                    point.bindString(2, row.metric)
                    point.bindLong(3, row.value)
                    point.execute()
                }
            }
        }
    }
    execSQL(
        """INSERT OR REPLACE INTO band_stamp(id,read_ms,sync_ms,activity_check_ms,sample_count)
            VALUES(1,?,?,?,(SELECT COUNT(*) FROM band_points)+(SELECT COUNT(*) FROM band_stages))""",
        arrayOf(readAtMs, lastSyncMs, activityCheckMs),
    )
}

/** Select by start time only, including when a sleep stage crosses a window boundary. */
internal fun Store.bandSamples(from: Long, until: Long): List<BandSample> {
    val start = from.toString()
    val stop = until.toString()
    return readableDatabase
        .rawQuery(
            """SELECT t,metric,value,NULL AS source,NULL AS phase FROM band_points WHERE t>=? AND t<?
            UNION ALL
            SELECT t,'stage',end_s,source,phase FROM band_stages WHERE t>=? AND t<?
            ORDER BY t,metric,source""",
            arrayOf(start, stop, start, stop),
        )
        .use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
                        BandSample(
                            rows.getLong(0),
                            rows.getString(1),
                            rows.getLong(2),
                            if (rows.isNull(3)) null else rows.getInt(3),
                            if (rows.isNull(4)) null else rows.getInt(4),
                        )
                    )
                }
            }
        }
}

internal fun SQLiteDatabase.deleteBandTimeline() {
    execSQL("DELETE FROM band_points")
    execSQL("DELETE FROM band_stages")
    execSQL("DELETE FROM band_stamp")
}

internal fun Store.clearBandTimeline() = writeTimeline {
    deleteBandTimeline()
    execSQL("DELETE FROM option WHERE name='band_timeline'")
}
