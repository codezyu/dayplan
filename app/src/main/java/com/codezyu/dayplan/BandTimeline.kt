package com.codezyu.dayplan

import android.database.sqlite.SQLiteDatabase
import com.codezyu.band.data.BandCore
import com.codezyu.band.data.HealthStore
import java.time.LocalDate
import java.time.ZoneId

data class BandLocal(
    val readAtMs: Long?,
    val count: Long,
    val activityCheckMs: Long?,
    val failed: Boolean,
)

/** Upgrade the old mirror once. Close and commit before retiring its rows in Dayplan. */
internal fun HealthStore.adoptCache(old: Store, stamp: BandStamp) =
    synchronized(BandCore) {
        syncHeads(0) // create the Band schema through its owner
        val db =
            SQLiteDatabase.openDatabase(
                file,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )
        db.use {
            db.beginTransaction()
            try {
                var count = 0L
                fun copy(select: String, insert: String) {
                    old.readableDatabase.rawQuery(select, null).use { rows ->
                        db.compileStatement(insert).use { statement ->
                            while (rows.moveToNext()) {
                                for (n in 0 until rows.columnCount) {
                                    if (
                                        rows.getType(n) == android.database.Cursor.FIELD_TYPE_STRING
                                    )
                                        statement.bindString(n + 1, rows.getString(n))
                                    else statement.bindLong(n + 1, rows.getLong(n))
                                }
                                statement.execute()
                                count++
                            }
                        }
                    }
                }
                copy(
                    "SELECT t,metric,value FROM band_points",
                    "INSERT OR IGNORE INTO points(t,metric,v) VALUES(?,?,?)",
                )
                copy(
                    "SELECT t,end_s,phase,source FROM band_stages",
                    "INSERT OR IGNORE INTO stages(start,end,phase,source) VALUES(?,?,?,?)",
                )
                check(count == stamp.count)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        rememberHistory(stamp.lastSyncMs, stamp.activityCheckMs, stamp.readAtMs)
    }

internal fun HealthStore.historyFor(
    date: LocalDate,
    zone: ZoneId,
): Pair<BandStamp, List<BandSample>>? =
    synchronized(BandCore) {
        val from =
            date.minusDays(BAND_HISTORY_DAYS + 1).atStartOfDay(zone).toEpochSecond().toString()
        val until = date.plusDays(1).atStartOfDay(zone).toEpochSecond().toString()
        SQLiteDatabase.openDatabase(
                file,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )
            .use { db ->
                val count =
                    db.compileStatement(
                            "SELECT (SELECT count(*) FROM points)+(SELECT count(*) FROM stages)"
                        )
                        .use { it.simpleQueryForLong() }
                if (count == 0L && lastSync == 0L && lastActivityCheck == 0L)
                    return@synchronized null
                val stamp =
                    BandStamp(
                        lastChange,
                        lastSync.takeIf { it > 0 },
                        lastActivityCheck.takeIf { it > 0 },
                        count,
                    )
                val rows =
                    db.rawQuery(
                            """SELECT t,metric,v,NULL AS source,NULL AS phase FROM points WHERE t>=? AND t<?
            UNION ALL
            SELECT start AS t,'stage' AS metric,end AS v,source,phase FROM stages WHERE start>=? AND start<?
            ORDER BY t,metric,source""",
                            arrayOf(from, until, from, until),
                        )
                        .use { cursor ->
                            buildList {
                                while (cursor.moveToNext()) add(
                                    BandSample(
                                        cursor.getLong(0),
                                        cursor.getString(1),
                                        cursor.getLong(2),
                                        if (cursor.isNull(3)) null else cursor.getInt(3),
                                        if (cursor.isNull(4)) null else cursor.getInt(4),
                                    )
                                )
                            }
                        }
                stamp to rows
            }
    }
