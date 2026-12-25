package com.soham.pixelweather.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.soham.pixelweather.R

object PixelUi {

    fun silk(context: Context, bold: Boolean = false): Typeface {
        val id = if (bold) R.font.silkscreen_bold else R.font.silkscreen_regular
        return ResourcesCompat.getFont(context, id)
            ?: Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    fun apply(view: TextView, bold: Boolean = false, mono: Boolean = false) {
        view.typeface = if (mono) Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
        else silk(view.context, bold)
        view.includeFontPadding = false
    }

    fun applyTree(root: View) {
        if (root is TextView) {
            val mono = root.typeface == Typeface.MONOSPACE ||
                root.fontFeatureSettings != null && root.typeface?.isBold == true && root is CheckBox
            apply(root, bold = root.typeface?.isBold == true, mono = false)
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) applyTree(root.getChildAt(i))
        }
    }

    fun spinnerAdapter(context: Context, items: List<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(context, R.layout.item_spinner, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                apply(v)
                return v
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = (convertView as? TextView) ?: TextView(context).also {
                    it.layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    it.setBackgroundResource(R.drawable.pixel_list_item)
                    it.setPadding(24, 20, 24, 20)
                    it.setTextColor(context.getColor(R.color.text_primary))
                    it.textSize = 12f
                }
                v.text = getItem(position)
                apply(v)
                return v
            }
        }.also { it.setDropDownViewResource(R.layout.item_spinner_dropdown) }
    }

    fun cityAdapter(context: Context, items: List<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(context, R.layout.item_city_result, R.id.tv_city_result, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent)
                val tv = v.findViewById<TextView>(R.id.tv_city_result) ?: v as TextView
                apply(tv)
                return v
            }
        }
    }

    fun showPanel(context: Context, content: View): Dialog {
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(content)
        dialog.window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels * 0.92f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        applyTree(content)
        return dialog
    }

    fun showConfirm(
        context: Context,
        title: String,
        body: String,
        okLabel: String = "Remove",
        onOk: () -> Unit
    ) {
        val view = View.inflate(context, R.layout.dialog_confirm, null)
        view.findViewById<TextView>(R.id.tv_confirm_title).text = title
        view.findViewById<TextView>(R.id.tv_confirm_body).text = body
        view.findViewById<TextView>(R.id.btn_confirm_ok).text = okLabel
        val dialog = showPanel(context, view)
        view.findViewById<View>(R.id.btn_confirm_cancel).setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(R.id.btn_confirm_ok).setOnClickListener {
            onOk()
            dialog.dismiss()
        }
        dialog.show()
    }
}
