package com.jarvis.assistant.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jarvis.assistant.R
import com.jarvis.assistant.memory.MemoryStore
import com.jarvis.assistant.memory.WorkoutLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Type things in by hand: notes Jarvis should always remember, and gym lifts for the workout log. */
class NotesActivity : Activity() {
    private lateinit var notesList: LinearLayout
    private lateinit var workoutList: LinearLayout

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun label(text: String, size: Float, color: Int, top: Int = 0) = TextView(this).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val accent = getColor(R.color.accent)
        val dim = getColor(R.color.text_dim)
        val white = getColor(R.color.text)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(36), dp(20), dp(28)) }

        column.addView(label(getString(R.string.notes_title), 24f, white))

        // ---- things to remember ----
        column.addView(label(getString(R.string.notes_memory), 13f, accent, 22))
        column.addView(label(getString(R.string.notes_memory_hint), 12f, dim, 4))
        val note = EditText(this).apply {
            hint = getString(R.string.notes_memory_input); setHintTextColor(dim); setTextColor(white)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
        }
        column.addView(note)
        column.addView(Button(this).apply {
            text = getString(R.string.notes_save)
            setOnClickListener {
                val id = MemoryStore.get(context).addFact(note.text.toString(), false)
                if (id >= 0) { note.setText(""); refreshNotes() } else Toast.makeText(context, R.string.notes_too_short, Toast.LENGTH_LONG).show()
            }
        })
        notesList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(notesList)

        // ---- workout log ----
        column.addView(label(getString(R.string.notes_workout), 13f, accent, 28))
        column.addView(label(getString(R.string.notes_workout_hint), 12f, dim, 4))
        val sentence = EditText(this).apply {
            hint = getString(R.string.notes_workout_sentence); setHintTextColor(dim); setTextColor(white); inputType = InputType.TYPE_CLASS_TEXT
        }
        column.addView(sentence)
        column.addView(Button(this).apply {
            text = getString(R.string.notes_workout_add)
            setOnClickListener {
                val entries = WorkoutLog.parse(sentence.text.toString())
                if (entries.isEmpty()) Toast.makeText(context, R.string.notes_workout_unclear, Toast.LENGTH_LONG).show()
                else { WorkoutLog(applicationContext).add(entries); sentence.setText(""); refreshWorkouts() }
            }
        })
        workoutList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(workoutList)

        column.addView(Button(this).apply {
            text = getString(R.string.sched_open)
            setOnClickListener { startActivity(android.content.Intent(context, ScheduleActivity::class.java)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })

        setContentView(ScrollView(this).apply { setBackgroundResource(R.drawable.bg_screen); isFillViewport = true; addView(column) })
        refreshNotes()
        refreshWorkouts()
    }

    private fun card(vararg views: android.view.View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = GradientDrawable().apply { setColor(Color.parseColor("#1AFFFFFF")); cornerRadius = dp(16).toFloat(); setStroke(dp(1), Color.parseColor("#33FFFFFF")) }
        views.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
    }

    private fun refreshNotes() {
        notesList.removeAllViews()
        val store = MemoryStore.get(this)
        val facts = store.all().filter { it.kind == MemoryStore.Kind.FACT }
        if (facts.isEmpty()) { notesList.addView(label(getString(R.string.notes_none), 14f, getColor(R.color.text_dim), 6)); return }
        for (f in facts.take(40)) {
            notesList.addView(card(
                label(f.title, 15f, getColor(R.color.text)),
                Button(this).apply { text = getString(R.string.sched_delete); setOnClickListener { store.delete(MemoryStore.Kind.FACT, f.id); refreshNotes() } },
            ))
        }
    }

    private fun refreshWorkouts() {
        workoutList.removeAllViews()
        val log = WorkoutLog(this)
        val entries = log.all().sortedByDescending { it.date }.take(20)
        if (entries.isEmpty()) { workoutList.addView(label(getString(R.string.notes_none), 14f, getColor(R.color.text_dim), 6)); return }
        val fmt = SimpleDateFormat("d MMM", Locale.getDefault())
        for (e in entries) {
            val kg = if (e.kg % 1.0 == 0.0) e.kg.toInt().toString() else e.kg.toString()
            workoutList.addView(card(
                label("${fmt.format(Date(e.date))}: ${e.exercise} $kg kg${e.reps?.let { " x $it" } ?: ""}", 15f, getColor(R.color.text)),
                Button(this).apply { text = getString(R.string.sched_delete); setOnClickListener { log.remove(e); refreshWorkouts() } },
            ))
        }
    }
}
