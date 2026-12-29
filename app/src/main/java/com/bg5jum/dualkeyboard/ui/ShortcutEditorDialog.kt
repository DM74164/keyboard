package com.bg5jum.dualkeyboard.ui

import android.content.Context
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.bg5jum.dualkeyboard.hid.Modifier as M
import com.bg5jum.dualkeyboard.settings.Shortcut
import com.bg5jum.dualkeyboard.settings.ShortcutStore
import java.util.UUID

/** 复用快捷键新增/编辑对话框，供工具栏和设置页调用。 */
object ShortcutEditorDialog {

    fun show(
        context: Context,
        existing: Shortcut? = null,
        onSaved: (List<Shortcut>) -> Unit,
        onDeleted: ((List<Shortcut>) -> Unit)? = null,
    ) {
        val density = context.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        val labelInput = EditText(context).apply {
            hint = "显示名称（留空则自动使用组合键名）"
            setSingleLine(true)
            setText(existing?.label ?: "")
        }
        root.addView(labelInput)

        val modRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8 * density).toInt(), 0, (8 * density).toInt())
        }
        val mods = existing?.modifiers ?: M.LEFT_CTRL
        val cbCtrl = CheckBox(context).apply { text = "Ctrl"; isChecked = mods and (M.LEFT_CTRL or M.RIGHT_CTRL) != 0 }
        val cbShift = CheckBox(context).apply { text = "Shift"; isChecked = mods and (M.LEFT_SHIFT or M.RIGHT_SHIFT) != 0 }
        val cbAlt = CheckBox(context).apply { text = "Alt"; isChecked = mods and (M.LEFT_ALT or M.RIGHT_ALT) != 0 }
        val cbGui = CheckBox(context).apply { text = "Win⌘"; isChecked = mods and (M.LEFT_GUI or M.RIGHT_GUI) != 0 }
        listOf(cbCtrl, cbShift, cbAlt, cbGui).forEach {
            modRow.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(modRow)

        val keyPrompt = TextView(context).apply { text = "主键：" }
        root.addView(keyPrompt)

        val catalog = ShortcutStore.keyCatalog
        val spinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, catalog.map { it.name })
            val initIdx = existing?.let { sc -> catalog.indexOfFirst { it.usage == sc.usage } } ?: 0
            setSelection(if (initIdx >= 0) initIdx else 0)
        }
        root.addView(spinner)

        val scroll = ScrollView(context).apply { addView(root) }
        val builder = AlertDialog.Builder(context)
            .setTitle(if (existing == null) "新增快捷键" else "编辑快捷键")
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                var selectedMods = 0
                if (cbCtrl.isChecked) selectedMods = selectedMods or M.LEFT_CTRL
                if (cbShift.isChecked) selectedMods = selectedMods or M.LEFT_SHIFT
                if (cbAlt.isChecked) selectedMods = selectedMods or M.LEFT_ALT
                if (cbGui.isChecked) selectedMods = selectedMods or M.LEFT_GUI
                val chosenKey = catalog[spinner.selectedItemPosition]
                val label = labelInput.text.toString().trim()
                    .ifEmpty { ShortcutStore.formatCombo(selectedMods, chosenKey.usage) }
                val updated = ShortcutStore.upsert(
                    context,
                    Shortcut(existing?.id ?: UUID.randomUUID().toString(), label, selectedMods, chosenKey.usage),
                )
                onSaved(updated)
            }
            .setNegativeButton("取消", null)

        if (existing != null && onDeleted != null) {
            builder.setNeutralButton("删除") { _, _ ->
                val updated = ShortcutStore.remove(context, existing.id)
                Toast.makeText(context, "已删除 ${existing.label}", Toast.LENGTH_SHORT).show()
                onDeleted(updated)
            }
        }
        builder.show()
    }
}
