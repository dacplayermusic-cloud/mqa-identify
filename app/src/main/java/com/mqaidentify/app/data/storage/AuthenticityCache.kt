package com.mqaidentify.app.data.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.mqaidentify.app.domain.authenticity.AuthenticityResult
import com.mqaidentify.app.domain.authenticity.AuthenticityVerdict

/** Gemerktes Ergebnis der Echtheitsprüfung einer Datei. */
data class CachedAuthenticity(
    val sizeBytes: Long,
    val lastModified: Long,
    val result: AuthenticityResult
) {
    fun isReusable(sizeBytes: Long, lastModified: Long): Boolean =
        lastModified > 0L && this.sizeBytes == sizeBytes && this.lastModified == lastModified
}

// Erhöhen, sobald sich die Bewertung in AuthenticityAnalyzer ändert, damit alles neu geprüft wird
private const val CACHE_VERSION = 1
private const val SEP = '\u001F'

/** SQLite-Cache der Echtheitsprüfung (Schlüssel: Dokument-URI), gleiches Muster wie [ScanCache]. */
class AuthenticityCache(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "authenticity_cache.db", null, CACHE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE auth (uri TEXT PRIMARY KEY, size INTEGER NOT NULL, modified INTEGER NOT NULL, " +
                "verdict TEXT NOT NULL, cutoff INTEGER, cliff INTEGER, bits INTEGER NOT NULL, reasons TEXT NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS auth")
        onCreate(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onUpgrade(db, oldVersion, newVersion)
    }

    fun loadAll(): Map<String, CachedAuthenticity> {
        val out = HashMap<String, CachedAuthenticity>()
        readableDatabase.query("auth", null, null, null, null, null, null).use { c ->
            val uriI = c.getColumnIndexOrThrow("uri")
            val sizeI = c.getColumnIndexOrThrow("size")
            val modI = c.getColumnIndexOrThrow("modified")
            val verI = c.getColumnIndexOrThrow("verdict")
            val cutI = c.getColumnIndexOrThrow("cutoff")
            val clfI = c.getColumnIndexOrThrow("cliff")
            val bitI = c.getColumnIndexOrThrow("bits")
            val reaI = c.getColumnIndexOrThrow("reasons")
            while (c.moveToNext()) {
                val verdict = runCatching { AuthenticityVerdict.valueOf(c.getString(verI)) }.getOrNull() ?: continue
                val reasons = c.getString(reaI).let { if (it.isEmpty()) emptyList() else it.split(SEP) }
                out[c.getString(uriI)] = CachedAuthenticity(
                    sizeBytes = c.getLong(sizeI),
                    lastModified = c.getLong(modI),
                    result = AuthenticityResult(
                        verdict = verdict,
                        cutoffHz = if (c.isNull(cutI)) null else c.getInt(cutI),
                        cliffDb = if (c.isNull(clfI)) null else c.getInt(clfI),
                        effectiveBits = c.getInt(bitI),
                        reasons = reasons
                    )
                )
            }
        }
        return out
    }

    fun put(uri: String, entry: CachedAuthenticity) {
        val r = entry.result
        val values = ContentValues().apply {
            put("uri", uri)
            put("size", entry.sizeBytes)
            put("modified", entry.lastModified)
            put("verdict", r.verdict.name)
            put("cutoff", r.cutoffHz)
            put("cliff", r.cliffDb)
            put("bits", r.effectiveBits)
            put("reasons", r.reasons.joinToString(SEP.toString()))
        }
        writableDatabase.insertWithOnConflict("auth", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clear() {
        writableDatabase.delete("auth", null, null)
    }
}
