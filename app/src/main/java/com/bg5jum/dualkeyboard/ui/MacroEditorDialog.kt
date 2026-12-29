package com.bg5jum.dualkeyboard.ui

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.bg5jum.dualkeyboard.settings.Macro
import com.bg5jum.dualkeyboard.settings.MacroStore
import java.util.UUID

/** 自定义宏序列编辑器：支持快速插入模板行与保存前语法校验。 */
object MacroEditorDialog {

    fun show(
        context: Context,
        existing: Macro? = null,
        onSaved: (List<Macro>) -> Unit,
        onDeleted: ((List<Macro>) -> Unit)? = null,
    ) {
        val density = context.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        val nameInput = EditText(context).apply {
            hint = "宏名称（例如：打开终端）"
            setSingleLine(true)
            setText(existing?.label ?: "")
        }
        root.addView(nameInput)

        val scriptInput = EditText(context).apply {
            hint = "每行一步：\nkey Win+R\nwait 300\ntext wt\nkey Enter"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
            setText(existing?.let { MacroStore.formatScript(it.steps) } ?: "")
        }

        // 快速插入按钮条，手机端编辑更省力
        val helperBar = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val helperRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "+ 组合键" to "key Ctrl+C",
            "+ 文本" to "text hello",
            "+ 等待" to "wait 250",
            "+ Enter" to "key Enter",
            "+ 媒体键" to "media play",
        ).forEach { (title, snippet) ->
            val btn = Button(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = title
                isAllCaps = false
                setOnClickListener {
                    val cur = scriptInput.text.toString()
                    val next = if (cur.isBlank()) snippet else "$cur\n$snippet"
                    scriptInput.setText(next)
                    scriptInput.setSelection(next.length)
                }
            }
            helperRow.addView(btn)
        }
        helperBar.addView(helperRow)
        root.addView(helperBar)
        root.addView(scriptInput)

        val tip = TextView(context).apply {
            text = "语法：key 组合键(支持 Win / Ctrl++) / text ASCII文本 / wait 毫秒 / media play|next|prev|mute|vol+|vol-"
            textSize = 11f
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        root.addView(tip)

        val scroll = ScrollView(context).apply { addView(root) }
        val builder = AlertDialog.Builder(context)
            .setTitle(if (existing == null) "新增宏序列" else "编辑宏序列")
            .setView(scroll)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)

        if (existing != null && onDeleted != null) {
            builder.setNeutralButton("删除") { _, _ ->
                val updated = MacroStore.remove(context, existing.id)
                Toast.makeText(context, "已删除宏 ${existing.label}", Toast.LENGTH_SHORT).show()
                onDeleted(updated)
            }
        }

        val dlg = builder.show()
        // 自定义正向按钮点击，语法有误时不关闭对话框
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val label = nameInput.text.toString().trim()
            if (label.isEmpty()) {
                Toast.makeText(context, "请输入宏名称", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val parsed = MacroStore.parseScript(scriptInput.text.toString())
            if (parsed.error != null) {
                Toast.makeText(context, parsed.error, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val updated = MacroStore.upsert(
                context,
                Macro(existing?.id ?: UUID.randomUUID().toString(), label, parsed.steps),
            )
            onSaved(updated)
            dlg.dismiss()
        }
    }
}
