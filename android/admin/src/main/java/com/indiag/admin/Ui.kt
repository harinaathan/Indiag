package com.indiag.admin

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/** Small view helpers shared by the admin screens, which are built in code. */
object Ui {
    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun text(c: Context, content: String, size: Float = 15f, bold: Boolean = false) = TextView(c).apply {
        text = content; textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(c, 6), 0, dp(c, 6))
    }

    fun button(c: Context, label: String, action: () -> Unit) = Button(c).apply {
        text = label; isAllCaps = false
        setOnClickListener { action() }
    }

    /** Keeps content clear of the bars Android draws over apps. */
    fun fitSystemBars(root: View) {
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    fun ask(c: Context, title: String, initial: String = "", ok: (String) -> Unit) {
        val box = EditText(c).apply { setText(initial); setSelection(initial.length) }
        AlertDialog.Builder(c).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> ok(box.text.toString().trim()) }
            .setNegativeButton("Cancel", null).show()
    }

    fun choose(c: Context, title: String, options: List<String>, picked: (Int) -> Unit) {
        AlertDialog.Builder(c).setTitle(title).setItems(options.toTypedArray()) { _, i -> picked(i) }
            .setNegativeButton("Cancel", null).show()
    }
}
