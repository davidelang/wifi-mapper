package com.davidlang.wifimapper

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.ContextCompat

object UiColors {
    const val PRIMARY = 0xFF1A73E8.toInt()
    const val PRIMARY_CONTAINER = 0xFFD2E3FC.toInt()
    const val ON_PRIMARY_CONTAINER = 0xFF174EA6.toInt()
    const val TEXT_PRIMARY = 0xFF0F172A.toInt()
    const val TEXT_SECONDARY = 0xFF475569.toInt()
    const val TEXT_MUTED = 0xFF64748B.toInt()
    const val BORDER = 0xFFCBD5E1.toInt()
    const val BORDER_LIGHT = 0xFFE2E8F0.toInt()
    const val SURFACE = 0xFFFFFFFF.toInt()
    const val BACKGROUND = 0xFFF4F6F9.toInt()
    const val TONAL_BG = 0xFFE8EEF5.toInt()
    const val DANGER = 0xFFDC2626.toInt()
    const val WARNING = 0xFFD97706.toInt()
    const val DARK_HUD = 0xCC111827.toInt()
    const val DARK_GLASS = 0xD91E293B.toInt()
}

private fun makePillDrawable(
    fillColor: Int,
    radiusDp: Float,
    density: Float,
    strokeWidthPx: Int = 0,
    strokeColor: Int = Color.TRANSPARENT,
): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fillColor)
        cornerRadius = radiusDp * density
        if (strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }
}

private fun makeRipplePill(
    contentColor: Int,
    rippleColor: Int,
    radiusDp: Float,
    density: Float,
    strokeWidthPx: Int = 0,
    strokeColor: Int = Color.TRANSPARENT,
): RippleDrawable {
    val content = makePillDrawable(contentColor, radiusDp, density, strokeWidthPx, strokeColor)
    val mask = makePillDrawable(Color.WHITE, radiusDp, density)
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
}

fun Button.stylePrimary() {
    stateListAnimator = null
    isAllCaps = false
    setTextColor(Color.WHITE)
    setTypeface(typeface, Typeface.BOLD)
    val density = resources.displayMetrics.density
    background = makeRipplePill(UiColors.PRIMARY, 0x33FFFFFF.toInt(), 12f, density)
    val padH = (16 * density).toInt()
    val padV = (8 * density).toInt()
    setPadding(padH, padV, padH, padV)
    minimumHeight = (44 * density).toInt()
}

fun Button.styleDanger() {
    stateListAnimator = null
    isAllCaps = false
    setTextColor(Color.WHITE)
    setTypeface(typeface, Typeface.BOLD)
    val density = resources.displayMetrics.density
    background = makeRipplePill(UiColors.DANGER, 0x33FFFFFF.toInt(), 12f, density)
    val padH = (16 * density).toInt()
    val padV = (8 * density).toInt()
    setPadding(padH, padV, padH, padV)
    minimumHeight = (44 * density).toInt()
}

fun Button.styleWarning() {
    stateListAnimator = null
    isAllCaps = false
    setTextColor(Color.WHITE)
    setTypeface(typeface, Typeface.BOLD)
    val density = resources.displayMetrics.density
    background = makeRipplePill(UiColors.WARNING, 0x33FFFFFF.toInt(), 12f, density)
    val padH = (16 * density).toInt()
    val padV = (8 * density).toInt()
    setPadding(padH, padV, padH, padV)
    minimumHeight = (44 * density).toInt()
}

fun Button.styleTonal(active: Boolean = false) {
    stateListAnimator = null
    isAllCaps = false
    val density = resources.displayMetrics.density
    val strokeWidth = if (active) (1.5f * density).toInt().coerceAtLeast(1) else 0
    val strokeColor = if (active) UiColors.PRIMARY else Color.TRANSPARENT
    val fillColor = if (active) UiColors.PRIMARY_CONTAINER else UiColors.TONAL_BG
    val rippleColor = 0x1F000000
    background = makeRipplePill(fillColor, rippleColor, 12f, density, strokeWidth, strokeColor)
    setTextColor(if (active) UiColors.ON_PRIMARY_CONTAINER else UiColors.TEXT_PRIMARY)
    setTypeface(typeface, if (active) Typeface.BOLD else Typeface.NORMAL)
    val padH = (14 * density).toInt()
    val padV = (8 * density).toInt()
    setPadding(padH, padV, padH, padV)
    minimumHeight = (40 * density).toInt()
}

fun Button.styleMapFloating() {
    stateListAnimator = null
    isAllCaps = false
    val density = resources.displayMetrics.density
    val strokeWidth = (1f * density).toInt().coerceAtLeast(1)
    val strokeColor = 0xFF475569.toInt()
    background = makeRipplePill(UiColors.DARK_GLASS, 0x33FFFFFF.toInt(), 18f, density, strokeWidth, strokeColor)
    setTextColor(0xFFF8FAFC.toInt())
    setTypeface(typeface, Typeface.BOLD)
    val padH = (12 * density).toInt()
    val padV = (6 * density).toInt()
    setPadding(padH, padV, padH, padV)
    minimumHeight = (36 * density).toInt()
}

fun Button.styleIconButton(iconRes: Int, tint: Int = 0xFF1E293B.toInt()) {
    stateListAnimator = null
    isAllCaps = false
    text = ""
    minWidth = 0
    minimumWidth = 0
    minHeight = 0
    minimumHeight = 0
    val density = resources.displayMetrics.density
    val size = (44 * density).toInt()
    val pad = (10 * density).toInt()
    layoutParams?.let {
        it.width = size
        it.height = size
    }
    setPadding(pad, pad, pad, pad)
    val icon = ContextCompat.getDrawable(context, iconRes)?.mutate()?.apply {
        setTint(tint)
    }
    setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
    background = makeRipplePill(Color.TRANSPARENT, 0x1F000000, 22f, density)
}

fun Button.styleNavItem(active: Boolean) {
    stateListAnimator = null
    isAllCaps = false
    val density = resources.displayMetrics.density
    gravity = Gravity.START or Gravity.CENTER_VERTICAL
    val fillColor = if (active) 0xFFDCEAFE.toInt() else Color.TRANSPARENT
    val rippleColor = 0x1F000000
    background = makeRipplePill(fillColor, rippleColor, 24f, density)
    setTextColor(if (active) UiColors.ON_PRIMARY_CONTAINER else UiColors.TEXT_PRIMARY)
    setTypeface(typeface, if (active) Typeface.BOLD else Typeface.NORMAL)
    val padH = (16 * density).toInt()
    val padV = (10 * density).toInt()
    setPadding(padH, padV, padH, padV)
    val heightPx = (48 * density).toInt()
    minHeight = heightPx
    minimumHeight = heightPx
    layoutParams?.let {
        it.height = heightPx
    }
}

fun EditText.styleInputBox() {
    val density = resources.displayMetrics.density
    val strokeWidth = (1f * density).toInt().coerceAtLeast(1)
    val bg = makePillDrawable(UiColors.SURFACE, 10f, density, strokeWidth, UiColors.BORDER)
    background = bg
    setTextColor(UiColors.TEXT_PRIMARY)
    setHintTextColor(UiColors.TEXT_MUTED)
    val padH = (12 * density).toInt()
    val padV = (10 * density).toInt()
    setPadding(padH, padV, padH, padV)
}

fun Spinner.styleSpinnerBox() {
    val density = resources.displayMetrics.density
    val strokeWidth = (1f * density).toInt().coerceAtLeast(1)
    val bg = makePillDrawable(0xFFF8FAFC.toInt(), 10f, density, strokeWidth, UiColors.BORDER)
    background = bg
    val padH = (8 * density).toInt()
    val padV = (6 * density).toInt()
    setPadding(padH, padV, padH, padV)
    minimumHeight = (44 * density).toInt()
}

fun TextView.styleSectionTitle() {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
    setTypeface(typeface, Typeface.BOLD)
    setTextColor(UiColors.TEXT_PRIMARY)
    val density = resources.displayMetrics.density
    val padTop = (12 * density).toInt()
    val padBottom = (4 * density).toInt()
    setPadding(paddingLeft, padTop, paddingRight, padBottom)
}

fun TextView.styleCaption() {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    setTypeface(typeface, Typeface.NORMAL)
    setTextColor(UiColors.TEXT_SECONDARY)
    val density = resources.displayMetrics.density
    val padTop = (8 * density).toInt()
    setPadding(paddingLeft, padTop, paddingRight, paddingBottom)
}

fun Context.makeCardLayout(): LinearLayout {
    val density = resources.displayMetrics.density
    val layout = LinearLayout(this)
    layout.orientation = LinearLayout.VERTICAL
    val pad = (16 * density).toInt()
    layout.setPadding(pad, pad, pad, pad)
    layout.background = ContextCompat.getDrawable(this, R.drawable.bg_card)
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    lp.bottomMargin = (12 * density).toInt()
    layout.layoutParams = lp
    return layout
}
