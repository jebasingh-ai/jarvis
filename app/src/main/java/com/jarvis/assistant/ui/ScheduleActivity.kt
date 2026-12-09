package com.jarvis.assistant.ui

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jarvis.assistant.R
import com.jarvis.assistant.routines.ScheduledCalls
import com.jarvis.assistant.service.JarvisService
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Schedule things for Jarvis to do: pick a date and time, type what to do ("call customer care", "turn on Wi-Fi", "take my tablet"),
 * and choose whether Jarvis should remind you or do it. At that time Jarvis wakes and unlocks the phone, does it (or reminds you with a
 * sound and a pop-up), and locks the phone again. It works without internet.
 */
class ScheduleActivity : Activity() {
    private val picked = Calendar.getInstance().apply { add(Calendar.MINUTE, 5); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
    private lateinit var dateButton: Button
    private lateinit var timeButton: Button
    private lateinit var list: LinearLayout
    private lateinit var customList: LinearLayout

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

        column.addView(label(getString(R.string.sched_title), 24f, white))
        column.addView(label(getString(R.string.sched_hint), 13f, dim, 6))

        val kind = RadioGroup(this).apply { orientation = LinearLayout.VERTICAL }
        val reminder = RadioButton(this).apply { text = getString(R.string.sched_reminder); setTextColor(white); id = 1001; isChecked = true }
        val task = RadioButton(this).apply { text = getString(R.string.sched_task); setTextColor(white); id = 1002 }
        kind.addView(reminder); kind.addView(task)
        column.addView(label(getString(R.string.sched_what_to_do), 13f, accent, 20))
        column.addView(kind)

        val input = EditText(this).apply {
            hint = getString(R.string.sched_text_hint)
            setHintTextColor(dim); setTextColor(white)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
        }
        column.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        column.addView(label(getString(R.string.sched_when), 13f, accent, 18))
        dateButton = Button(this).apply {
            setOnClickListener {
                DatePickerDialog(this@ScheduleActivity, { _, y, m, d -> picked.set(y, m, d); refreshButtons() },
                    picked.get(Calendar.YEAR), picked.get(Calendar.MONTH), picked.get(Calendar.DAY_OF_MONTH)).show()
            }
        }
        timeButton = Button(this).apply {
            setOnClickListener {
                TimePickerDialog(this@ScheduleActivity, { _, h, min -> picked.set(Calendar.HOUR_OF_DAY, h); picked.set(Calendar.MINUTE, min); refreshButtons() },
                    picked.get(Calendar.HOUR_OF_DAY), picked.get(Calendar.MINUTE), false).show()
            }
        }
        column.addView(dateButton); column.addView(timeButton)
        val daily = CheckBox(this).apply { text = getString(R.string.sched_daily); setTextColor(white) }
        column.addView(daily)

        column.addView(Button(this).apply {
            this.text = getString(R.string.sched_add)
            setOnClickListener {
                val what = input.text.toString().trim()
                when {
                    what.isEmpty() -> Toast.makeText(context, R.string.sched_need_text, Toast.LENGTH_LONG).show()
                    picked.timeInMillis <= System.currentTimeMillis() - 30_000 -> Toast.makeText(context, R.string.sched_in_past, Toast.LENGTH_LONG).show()
                    else -> {
                        val isTask = kind.checkedRadioButtonId == 1002
                        val exact = ScheduledCalls.add(applicationContext, if (isTask) "task" else "reminder", picked.timeInMillis, what, if (isTask) "task" else "reminder", daily.isChecked)
                        Toast.makeText(context, if (exact) getString(R.string.sched_added) else getString(R.string.sched_added_approx), Toast.LENGTH_LONG).show()
                        input.setText("")
                        refreshList()
                    }
                }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(14) })

        column.addView(label(getString(R.string.custom_title), 13f, accent, 28))
        column.addView(label(getString(R.string.custom_hint), 12f, dim, 4))
        val phrase = EditText(this).apply { hint = getString(R.string.custom_phrase_hint); setHintTextColor(dim); setTextColor(white); inputType = InputType.TYPE_CLASS_TEXT }
        val link = EditText(this).apply { hint = getString(R.string.custom_url_hint); setHintTextColor(dim); setTextColor(white); inputType = InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_CLASS_TEXT }
        column.addView(phrase); column.addView(link)
        customList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(Button(this).apply {
            text = getString(R.string.custom_add)
            setOnClickListener {
                if (com.jarvis.assistant.routines.CustomCommands.add(applicationContext, phrase.text.toString(), link.text.toString())) {
                    phrase.setText(""); link.setText(""); refreshCustom()
                } else Toast.makeText(context, R.string.custom_invalid, Toast.LENGTH_LONG).show()
            }
        })
        column.addView(customList)

        column.addView(label(getString(R.string.sched_upcoming), 13f, accent, 28))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list)

        setContentView(ScrollView(this).apply { setBackgroundResource(R.drawable.bg_screen); isFillViewport = true; addView(column) })
        refreshButtons()
        refreshList()
        refreshCustom()
    }

    private fun refreshCustom() {
        customList.removeAllViews()
        for (c in com.jarvis.assistant.routines.CustomCommands.all(this)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(label("“${c.phrase}”", 15f, getColor(R.color.text)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Button(this).apply { text = getString(R.string.sched_delete); setOnClickListener { com.jarvis.assistant.routines.CustomCommands.remove(applicationContext, c.phrase); refreshCustom() } })
            customList.addView(row)
        }
    }

    override fun onResume() { super.onResume(); if (::list.isInitialized) refreshList() }

    private fun refreshButtons() {
        dateButton.text = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(picked.time)
        timeButton.text = SimpleDateFormat("h:mm a", Locale.getDefault()).format(picked.time)
    }

    private fun refreshList() {
        list.removeAllViews()
        val items = ScheduledCalls.upcoming(this)
        if (items.isEmpty()) { list.addView(label(getString(R.string.sched_none), 14f, getColor(R.color.text_dim), 6)); return }
        val fmt = SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault())
        for (item in items) {
            val kindText = when (item.kind) { "reminder" -> getString(R.string.sched_reminder_short); "task" -> getString(R.string.sched_task_short); else -> getString(R.string.sched_call_short) }
            val what = if (item.kind == "call") "${item.name}${if (item.message.isNotBlank()) ": " + item.message else ""}" else item.message
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = GradientDrawable().apply { setColor(Color.parseColor("#1AFFFFFF")); cornerRadius = dp(16).toFloat(); setStroke(dp(1), Color.parseColor("#33FFFFFF")) }
            }
            row.addView(label("$kindText · ${fmt.format(Date(item.at))}${if (item.repeatDaily) " · " + getString(R.string.sched_every_day) else ""}", 12f, getColor(R.color.accent)))
            row.addView(label(what, 16f, getColor(R.color.text), 2))
            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            buttons.addView(Button(this).apply {
                text = getString(R.string.sched_test_now)
                setOnClickListener { JarvisService.start(applicationContext, JarvisService.ACTION_RUN_SCHEDULED_CALL, item.id.toString()); refreshList() }
            })
            buttons.addView(Button(this).apply {
                text = getString(R.string.sched_delete)
                setOnClickListener { ScheduledCalls.remove(applicationContext, item.id); refreshList() }
            })
            row.addView(buttons)
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
    }
}
