package app.skyplan.ui

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Helpers mínimos para construir vistas por código (sin XML ni AppCompat). */
internal fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

internal fun Context.label(text: String, sizeSp: Float = 13f, bold: Boolean = false) = TextView(this).apply {
    this.text = text; textSize = sizeSp; if (bold) setTypeface(typeface, Typeface.BOLD); setPadding(dp(4), dp(2), dp(4), dp(2))
}

internal fun Context.button(text: String, onClick: () -> Unit) = Button(this).apply {
    this.text = text; isAllCaps = false; textSize = 13f; minHeight = 0; minimumHeight = dp(40); setPadding(dp(10), 0, dp(10), 0)
    setOnClickListener { onClick() }
}

internal fun Context.field(hint: String, value: String, decimal: Boolean = true, signed: Boolean = false) = EditText(this).apply {
    this.hint = hint; setText(value); textSize = 14f; setSingleLine()
    inputType = if (decimal) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0) else InputType.TYPE_CLASS_TEXT
    minEms = 3
}

internal fun Context.spinner(items: List<String>, onSelect: (Int) -> Unit = {}) = Spinner(this).apply {
    adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, items)
    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onSelect(pos)
        override fun onNothingSelected(p: AdapterView<*>?) = Unit
    }
}

internal fun Context.row(vararg views: View) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    views.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
}

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

internal fun EditText.num(default: Double): Double = text.toString().replace(',', '.').toDoubleOrNull() ?: default
