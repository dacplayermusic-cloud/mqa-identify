package com.mqaidentify.app.data.storage

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.mqaidentify.app.domain.model.DetectionMethod
import com.mqaidentify.app.domain.model.FlacAudioInfo
import com.mqaidentify.app.domain.model.MqaScanResult
import com.mqaidentify.app.domain.model.MqaType

/** Gemerktes Ergebnis einer Datei; result == null bedeutet "kein MQA". */
data class CachedScan(
    val sizeBytes: Long,
    val lastModified: Long,
    val deepVerify: Boolean,
    val result: MqaScanResult?
) {
    fun isReusable(sizeBytes: Long, lastModified: Long, deepVerify: Boolean): Boolean {
        if (lastModified <= 0L) return false
        if (this.sizeBytes != sizeBytes || this.lastModified != lastModified) return false
        // Der Schalter "auch bei Tags prüfen" ändert nur Ergebnisse von getaggten Dateien
        val tagged = result != null && result.detectionMethod != DetectionMethod.SYNC_WORD
        return !tagged || this.deepVerify == deepVerify
    }
}

private const val CACHE_VERSION = 1

/**
 * SQLite-Cache für den inkrementellen Scan. Schlüssel ist die Dokument-URI (enthält den Pfad).
 * CACHE_VERSION erhöhen, sobald sich die MQA-Erkennung ändert, damit alles neu geprüft wird.
 */
class ScanCache(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "scan_cache.db", null, CACHE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE scans (uri TEXT PRIMARY KEY, size INTEGER NOT NULL, " +
                "modified INTEGER NOT NULL, deep INTEGER NOT NULL, mqa_type TEXT, method TEXT, " +
                "tag TEXT, bit_pos INTEGER, orig_rate INTEGER, sample_rate INTEGER, " +
                "bits INTEGER, channels INTEGER, total_samples INTEGER)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS scans")
        onCreate(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onUpgrade(db, oldVersion, newVersion)
    }

    fun loadAll(): Map<String, CachedScan> {
        val out = HashMap<String, CachedScan>()
        readableDatabase.query("scans", null, null, null, null, null, null).use { c ->
            while (c.moveToNext()) {
                val uri = c.getString(c.getColumnIndexOrThrow("uri"))
                val size = c.getLong(c.getColumnIndexOrThrow("size"))
                out[uri] = CachedScan(
                    sizeBytes = size,
                    lastModified = c.getLong(c.getColumnIndexOrThrow("modified")),
                    deepVerify = c.getInt(c.getColumnIndexOrThrow("deep")) == 1,
                    result = readResult(c, uri, size)
                )
            }
        }
        return out
    }

    fun put(uri: String, entry: CachedScan) {
        val values = ContentValues().apply {
            put("uri", uri)
            put("size", entry.sizeBytes)
            put("modified", entry.lastModified)
            put("deep", if (entry.deepVerify) 1 else 0)
            entry.result?.let { r ->
                put("mqa_type", r.mqaType.name)
                put("method", r.detectionMethod.name)
                put("tag", r.tagEvidence)
                put("bit_pos", r.detectedBitPosition)
                put("orig_rate", r.originalSampleRateHz)
                put("sample_rate", r.audioInfo.sampleRateHz)
                put("bits", r.audioInfo.bitsPerSample)
                put("channels", r.audioInfo.channels)
                put("total_samples", r.audioInfo.totalSamples)
            }
        }
        writableDatabase.insertWithOnConflict("scans", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clear() {
        writableDatabase.delete("scans", null, null)
    }

    private fun readResult(c: Cursor, uri: String, size: Long): MqaScanResult? {
        fun text(name: String): String? = c.getString(c.getColumnIndexOrThrow(name))
        fun number(name: String): Int? {
            val i = c.getColumnIndexOrThrow(name)
            return if (c.isNull(i)) null else c.getInt(i)
        }
        val type = text("mqa_type") ?: return null
        val method = text("method") ?: return null
        return MqaScanResult(
            uriString = uri,
            // Name und Ordner kommen beim Wiederverwenden aus der aktuellen Dateiliste
            fileName = "",
            folderPath = "",
            sizeBytes = size,
            audioInfo = FlacAudioInfo(
                sampleRateHz = number("sample_rate") ?: 44_100,
                bitsPerSample = number("bits") ?: 16,
                channels = number("channels") ?: 2,
                totalSamples = c.getLong(c.getColumnIndexOrThrow("total_samples"))
            ),
            mqaType = MqaType.valueOf(type),
            detectionMethod = DetectionMethod.valueOf(method),
            tagEvidence = text("tag"),
            detectedBitPosition = number("bit_pos"),
            originalSampleRateHz = number("orig_rate")
        )
    }
}
