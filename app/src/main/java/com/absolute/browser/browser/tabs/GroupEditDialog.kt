package com.absolute.browser.browser.tabs

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.TextView
import com.absolute.browser.R

/**
 * The small editor used both when creating a group and when recoloring an existing one. The name
 * is optional: an empty name falls back to the default "N tabs" title. Colors come from the shared
 * [TabsDrawerAdapter.GROUP_COLORS] palette and are painted on the group card.
 */
object GroupEditDialog {

    fun show(
        context: Context,
        dialogTitle: CharSequence,
        initialName: String,
        initialColorIndex: Int,
        onDone: (name: String, colorIndex: Int) -> Unit
    ) {
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val content = LayoutInflater.from(context)
            .inflate(R.layout.dialog_group_edit, null, false)
        dialog.setContentView(content)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        content.findViewById<TextView>(R.id.group_edit_title).text = dialogTitle
        val name = content.findViewById<EditText>(R.id.group_edit_name).apply {
            setText(initialName)
            setSelection(initialName.length)
        }

        val colors = TabsDrawerAdapter.GROUP_COLORS
        var selected = initialColorIndex.coerceIn(0, colors.lastIndex)
        val grid = content.findViewById<GridLayout>(R.id.group_color_grid)
        val density = context.resources.displayMetrics.density
        val cellSize = (44f * density).toInt()
        val dotSize = (30f * density).toInt()
        val stroke = (2f * density).toInt()
        val margin = (4f * density).toInt()
        val cells = mutableListOf<View>()
        val selectionStroke = themeColor(context, R.attr.tabTextPrimary)

        fun updateSelection() {
            cells.forEachIndexed { index, cell ->
                (cell.background as? GradientDrawable)?.setStroke(
                    stroke,
                    if (index == selected) selectionStroke else Color.TRANSPARENT
                )
            }
        }

        colors.forEachIndexed { index, color ->
            val cell = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(stroke, Color.TRANSPARENT)
                }
            }
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                }
            }
            cell.addView(dot, FrameLayout.LayoutParams(dotSize, dotSize, Gravity.CENTER))
            cell.setOnClickListener {
                selected = index
                updateSelection()
            }
            val params = GridLayout.LayoutParams().apply {
                width = cellSize
                height = cellSize
                setMargins(margin, margin, margin, margin)
            }
            grid.addView(cell, params)
            cells.add(cell)
        }
        updateSelection()

        content.findViewById<View>(R.id.group_edit_done).setOnClickListener {
            onDone(name.text.toString().trim(), selected)
            dialog.dismiss()
        }

        dialog.show()
        dialog.window?.apply {
            setLayout(
                (context.resources.displayMetrics.widthPixels * 0.9f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setGravity(Gravity.CENTER)
        }
    }

    private fun themeColor(context: Context, attr: Int): Int {
        val value = android.util.TypedValue()
        context.theme.resolveAttribute(attr, value, true)
        return if (value.resourceId != 0) {
            androidx.core.content.ContextCompat.getColor(context, value.resourceId)
        } else {
            value.data
        }
    }
}
