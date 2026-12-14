package com.pulselens.hr.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One saved heart-rate reading. */
data class Measurement(
    val timestampMs: Long,
    val bpm: Int,
    val quality: Int,           // 0..100
    val confidence: String,     // "high" | "medium" | "low"
    val beats: Int,
) {
    fun category(): String = categoryFor(bpm)

    fun toJson(): JSONObject = JSONObject()
        .put("t", timestampMs)
        .put("bpm", bpm)
        .put("q", quality)
        .put("c", confidence)
        .put("beats", beats)

    companion object {
        fun fromJson(o: JSONObject): Measurement = Measurement(
            timestampMs = o.optLong("t"),
            bpm = o.optInt("bpm"),
            quality = o.optInt("q"),
            confidence = o.optString("c", "low"),
            beats = o.optInt("beats", 0),
        )

        /**
         * Standard resting heart-rate bands for adults (American Heart Association):
         *  - Bradycardia: below 60 bpm
         *  - Normal resting: 60–100 bpm
         *  - Tachycardia: above 100 bpm
         * These are resting reference bands only — heart rate during activity is normally higher.
         */
        fun categoryFor(bpm: Int): String = when {
            bpm < 60 -> "Below typical resting range"
            bpm <= 100 -> "Normal resting range"
            else -> "Above typical resting range"
        }
    }
}

/** Tiny robusute JSON-file store in the app's private files dir (no external dependencies). */
class HistoryStore(private val file: File) {

    fun load(): List<Measurement> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            val out = ArrayList<Measurement>(arr.length())
            for (i in 0 until arr.length()) {
                out.add(Measurement.fromJson(arr.getJSONObject(i)))
            }
            out.sortedByDescending { it.timestampMs }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(list: List<Measurement>) {
        val arr = JSONArray()
        for (m in list) arr.put(m.toJson())
        file.writeText(arr.toString())
    }

    fun add(m: Measurement): List<Measurement> {
        val list = (load() + m).sortedByDescending { it.timestampMs }
        save(list)
        return list
    }

    fun clear() {
        if (file.exists()) file.delete()
    }
}
