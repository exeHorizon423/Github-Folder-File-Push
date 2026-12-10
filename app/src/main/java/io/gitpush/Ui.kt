package io.gitpush

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Dark developer palette. */
object C {
    val BG = Color.parseColor("#0B0F14")
    val SURFACE = Color.parseColor("#141A22")
    val SURFACE2 = Color.parseColor("#1B232E")
    val BORDER = Color.parseColor("#2A3441")
    val TEXT = Color.parseColor("#E6EDF3")
    val MUTED = Color.parseColor("#8B98A8")
    val GREEN = Color.parseColor("#3FB950")
    val BLUE = Color.parseColor("#58A6FF")
    val RED = Color.parseColor("#F85149")
    val AMBER = Color.parseColor("#D29922")
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

fun Context.box(fill: Int, radius: Int = 12, stroke: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

fun Context.text(s: CharSequence, size: Float = 14f, color: Int = C.TEXT, bold: Boolean = false, mono: Boolean = false): TextView =
    TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        typeface = if (mono) Typeface.MONOSPACE else Typeface.DEFAULT
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

fun Context.vbox(pad: Int = 0): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
}

fun Context.hbox(pad: Int = 0): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
}

fun Context.lp(w: Int = MATCH, h: Int = WRAP, top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0, weight: Float = 0f): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(w, h, weight).apply { setMargins(dp(start), dp(top), dp(end), dp(bottom)) }

fun Context.button(label: String, fill: Int = C.GREEN, fg: Int = Color.WHITE, onClick: () -> Unit): Button =
    Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(fg)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, Typeface.BOLD)
        background = box(fill, 10)
        stateListAnimator = null
        minHeight = dp(44)
        minimumHeight = dp(44)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setOnClickListener { onClick() }
    }

fun Context.ghostButton(label: String, onClick: () -> Unit): Button =
    button(label, C.SURFACE2, C.TEXT, onClick).apply { background = box(C.SURFACE2, 10, C.BORDER) }

fun Context.input(hint: String, password: Boolean = false, mono: Boolean = false): EditText =
    EditText(this).apply {
        this.hint = hint
        setHintTextColor(C.MUTED)
        setTextColor(C.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        if (mono) typeface = Typeface.MONOSPACE
        background = box(C.SURFACE2, 10, C.BORDER)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        setSingleLine(true)
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

fun Context.card(): LinearLayout = vbox(16).apply { background = box(C.SURFACE, 14, C.BORDER) }

fun Context.spacer(h: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(MATCH, dp(h)) }
