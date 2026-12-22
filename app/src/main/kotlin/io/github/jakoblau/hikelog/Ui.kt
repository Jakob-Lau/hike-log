package io.github.jakoblau.hikelog

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** Small helpers that build the interface without extra libraries. */
class Ui(private val context: Context) {
    val text = context.getColor(R.color.text)
    val muted = context.getColor(R.color.muted)
    val accent = context.getColor(R.color.accent)
    val onAccent = context.getColor(R.color.on_accent)
    val surfaceColor = context.getColor(R.color.surface)
    val warning = context.getColor(R.color.warning)

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    fun column(padding: Int = 0) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }

    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun label(content: CharSequence, size: Float = 16f, color: Int = text, bold: Boolean = false) = TextView(context).apply {
        text = content
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun button(content: String, filled: Boolean = true, height: Int = 52, size: Float = 16f, onClick: () -> Unit) =
        label(content, size, if (filled) onAccent else accent, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(height)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = surface(if (filled) accent else surfaceColor, 14)
            isClickable = true
            isFocusable = true
            accessibilityDelegate = AS_BUTTON
            setOnClickListener { onClick() }
        }

    fun card(onClick: (() -> Unit)? = null) = column(14).apply {
        background = surface(surfaceColor, 14)
        if (onClick != null) setOnClickListener { onClick() }
    }

    fun field(type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, suggestions: List<String> = emptyList()) =
        AutoCompleteTextView(context).apply {
            inputType = type
            textSize = 17f
            threshold = 1
            minHeight = dp(52)
            setTextColor(this@Ui.text)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = surface(surfaceColor, 12)
            if (suggestions.isNotEmpty()) {
                setAdapter(ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, suggestions))
            }
        }

    /** Buttons that add common words to the title of a waypoint. */
    fun quickWords(name: AutoCompleteTextView): View {
        val words = row()
        QUICK_WORDS.forEachIndexed { i, word ->
            words.put(button(word, filled = false, height = 48, size = 15f) {
                val current = name.text.toString().trim()
                name.setText(if (current.isEmpty()) word else "$current $word")
                name.dismissDropDown()
                name.setSelection(name.text.length)
            }, if (i == 0) 0 else 6)
        }
        return HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(words) }
    }

    private fun surface(color: Int, radius: Int): RippleDrawable {
        fun shape(fill: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat() }
        return RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.ripple)), shape(color), shape(-1))
    }

    fun <V : View> LinearLayout.put(view: V, before: Int = 0, weight: Float = 0f): V {
        val horizontal = orientation == LinearLayout.HORIZONTAL
        val width = if (horizontal) (if (weight > 0) 0 else WRAP_CONTENT) else MATCH_PARENT
        addView(view, LinearLayout.LayoutParams(width, WRAP_CONTENT, weight).apply {
            if (horizontal) marginStart = dp(before) else topMargin = dp(before)
        })
        return view
    }

    private companion object {
        // German, because these words end up in a German spreadsheet.
        val QUICK_WORDS = listOf("los", "an", "ab", "Abzweig", "Gipfel", "Hütte", "Pause", "Parkplatz", "Auto an")

        val AS_BUTTON = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        }
    }
}
