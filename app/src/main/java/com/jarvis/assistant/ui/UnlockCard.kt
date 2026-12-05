package com.jarvis.assistant.ui

import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.jarvis.assistant.R
import com.jarvis.assistant.SecretStore
import com.jarvis.assistant.Settings

/** The "Phone unlock" part of Settings: whether Jarvis may unlock the phone for you, and the PIN it types if you save one. */
object UnlockCard {
    private fun dp(context: Context, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    fun addTo(parent: LinearLayout, context: Context, settings: Settings) {
        fun text(value: String, size: Float, color: Int, top: Int) = TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, top) }
        }

        val textColor = context.getColor(R.color.text)
        val dim = context.getColor(R.color.text_dim)
        parent.addView(text(context.getString(R.string.unlock_title), 13f, context.getColor(R.color.accent), 24))

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
            setBackgroundResource(R.drawable.bg_unlock_card)
        }
        parent.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 8) })

        val switch = Switch(context).apply {
            text = context.getString(R.string.unlock_switch)
            setTextColor(textColor)
            isChecked = settings.autoUnlock
            setOnCheckedChangeListener { _, checked -> settings.autoUnlock = checked }
        }
        box.addView(switch)
        box.addView(text(context.getString(R.string.unlock_hint), 12f, dim, 6))

        val status = text("", 13f, textColor, 12)
        fun refresh() {
            status.text = context.getString(if (SecretStore.hasPin(context)) R.string.unlock_pin_saved else R.string.unlock_pin_none)
        }
        refresh()
        box.addView(status)

        val set = Button(context).apply {
            text = context.getString(R.string.unlock_set_pin)
            setOnClickListener {
                val field = EditText(context).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                    hint = context.getString(R.string.unlock_pin_hint)
                    setPadding(dp(context, 20), dp(context, 14), dp(context, 20), dp(context, 14))
                }
                AlertDialog.Builder(context)
                    .setTitle(R.string.unlock_set_pin)
                    .setMessage(R.string.unlock_pin_explain)
                    .setView(field)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val pin = field.text.toString()
                        when {
                            pin.length !in 4..16 || !pin.all(Char::isDigit) -> Toast.makeText(context, R.string.unlock_pin_invalid, Toast.LENGTH_LONG).show()
                            SecretStore.savePin(context, pin) -> { Toast.makeText(context, R.string.unlock_pin_saved_toast, Toast.LENGTH_SHORT).show(); refresh() }
                            else -> Toast.makeText(context, R.string.unlock_pin_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        box.addView(set, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 8) })

        val clear = Button(context).apply {
            text = context.getString(R.string.unlock_clear_pin)
            setOnClickListener { SecretStore.clearPin(context); refresh() }
        }
        box.addView(clear)
    }
}
