package com.jarvis.assistant.ui

import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.jarvis.assistant.R

/** "Back up and restore": move everything Jarvis knows to a new phone. */
object BackupCard {
    private fun dp(context: Context, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    fun addTo(parent: LinearLayout, context: Context, onBackup: () -> Unit, onRestore: () -> Unit) {
        parent.addView(TextView(context).apply {
            text = context.getString(R.string.backup_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(context.getColor(R.color.accent))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 24) }
        })
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
            setBackgroundResource(R.drawable.bg_unlock_card)
        }
        parent.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 8) })
        box.addView(TextView(context).apply {
            text = context.getString(R.string.backup_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(context.getColor(R.color.text_dim))
        })
        box.addView(Button(context).apply { text = context.getString(R.string.backup_make); setOnClickListener { onBackup() } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 8) })
        box.addView(Button(context).apply { text = context.getString(R.string.backup_restore); setOnClickListener { onRestore() } })
    }

    /** Asks for the backup password, then calls [onPassword]. */
    fun askPassword(context: Context, title: Int, onPassword: (CharArray) -> Unit) {
        val field = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = context.getString(R.string.backup_password_hint)
            setPadding(dp(context, 20), dp(context, 14), dp(context, 20), dp(context, 14))
        }
        AlertDialog.Builder(context).setTitle(title).setMessage(R.string.backup_password_explain).setView(field)
            .setPositiveButton(android.R.string.ok) { _, _ -> field.text.toString().takeIf { it.length >= 4 }?.let { onPassword(it.toCharArray()) } }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
}
