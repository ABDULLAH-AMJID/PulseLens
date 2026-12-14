package com.pulselens.hr.ui

import android.app.Activity
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.pulselens.hr.R
import com.pulselens.hr.data.HistoryStore
import com.pulselens.hr.data.Measurement
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Saved measurements list. */
class HistoryActivity : Activity() {

    private lateinit var store: HistoryStore
    private lateinit var container: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var subtitle: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)

        store = HistoryStore(File(filesDir, "measurements.json"))
        container = findViewById(R.id.historyContainer)
        emptyText = findViewById(R.id.emptyText)
        subtitle = findViewById(R.id.historySubtitle)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnClearAll).setOnClickListener {
            if (store.load().isNotEmpty()) {
                store.clear()
                Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
                render()
            }
        }

        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val list = store.load()
        container.removeAllViews()
        emptyText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE

        if (list.isEmpty()) {
            subtitle.text = "Your saved measurements"
            return
        }
        val avg = list.map { it.bpm }.average().roundToInt()
        subtitle.text = "${list.size} measurement${if (list.size == 1) "" else "s"} · average $avg bpm"

        val inflater = LayoutInflater.from(this)
        for (m in list) {
            val row = inflater.inflate(R.layout.row_history, container, false)
            row.findViewById<TextView>(R.id.rowBpm).text = m.bpm.toString()

            val cat = row.findViewById<TextView>(R.id.rowCategory)
            cat.text = m.category()
            cat.setTextColor(
                when {
                    m.bpm < 60 -> getColor(R.color.orange)
                    m.bpm <= 100 -> getColor(R.color.green)
                    else -> getColor(R.color.accent2)
                }
            )

            val date = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()).format(Date(m.timestampMs))
            row.findViewById<TextView>(R.id.rowDate).text = date
            row.findViewById<TextView>(R.id.rowMeta).text = "Confidence: ${m.confidence} · Quality ${m.quality}%"
            container.addView(row)
        }
    }
}
