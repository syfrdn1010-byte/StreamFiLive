package com.streamfi.live.ui.dialogs

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial
import com.streamfi.live.R

internal object DialogUiHelper {

    fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    fun createSheetContainer(context: Context, title: String, subtitle: String? = null): Pair<ScrollView, LinearLayout> {
        val scroll = ScrollView(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.studio_surface))
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(18)
            setPadding(pad, context.dp(14), pad, context.dp(28))
        }
        // Drag handle pill
        val handle = View(context).apply {
            background = GradientDrawable().apply {
                setColor(ContextCompat.getColor(context, R.color.studio_card_stroke))
                cornerRadius = context.dp(4).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(context.dp(42), context.dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = context.dp(14)
            }
        }
        root.addView(handle)

        root.addView(TextView(context).apply {
            text = title
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })

        if (!subtitle.isNullOrBlank()) {
            root.addView(TextView(context).apply {
                text = subtitle
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, context.dp(3), 0, context.dp(10))
            })
        } else {
            root.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(1, context.dp(10))
            })
        }

        scroll.addView(root)
        return scroll to root
    }

    fun sectionHeader(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text.uppercase()
        textSize = 11f
        letterSpacing = 0.08f
        setTypeface(null, Typeface.BOLD)
        setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
        setPadding(0, context.dp(14), 0, context.dp(6))
    }

    fun cardBox(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(context, R.drawable.bg_studio_card)
        val p = context.dp(12)
        setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = context.dp(10)
        }
    }

    fun switchRow(
        context: Context,
        label: String,
        checked: Boolean,
        subtitle: String? = null,
        onToggle: (Boolean) -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(4), 0, context.dp(4))
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(context).apply {
            text = label
            textSize = 14f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        if (!subtitle.isNullOrBlank()) {
            textCol.addView(TextView(context).apply {
                text = subtitle
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            })
        }
        val sw = SwitchMaterial(context).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        }
        row.addView(textCol)
        row.addView(sw)
        return row
    }

    fun sliderRow(
        context: Context,
        label: String,
        value: Float,
        min: Float,
        max: Float,
        step: Float = 1f,
        valueFormatter: (Float) -> String = { "${it.toInt()}%" },
        onChanged: (Float) -> Unit
    ): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dp(4), 0, context.dp(4))
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvLabel = TextView(context).apply {
            text = label
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvVal = TextView(context).apply {
            text = valueFormatter(value)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
        }
        header.addView(tvLabel)
        header.addView(tvVal)
        box.addView(header)

        val effectiveStep = if (step > 0f) step else 1f
        val totalSteps = kotlin.math.round((max - min) / effectiveStep).toInt().coerceAtLeast(1)
        val clamped = value.coerceIn(min, max)
        val initialProgress = kotlin.math.round((clamped - min) / effectiveStep).toInt().coerceIn(0, totalSteps)
        val snapped = (min + initialProgress * effectiveStep).coerceIn(min, max)
        tvVal.text = valueFormatter(snapped)

        val accent = ContextCompat.getColor(context, R.color.accent_usb)
        val seekBar = android.widget.SeekBar(context).apply {
            this.max = totalSteps
            this.progress = initialProgress
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setPadding(context.dp(4), context.dp(6), context.dp(4), context.dp(6))
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = (min + progress * effectiveStep).coerceIn(min, max)
                    tvVal.text = valueFormatter(v)
                    if (fromUser) onChanged(v)
                }

                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) = Unit
            })
        }
        box.addView(seekBar)
        return box
    }
}
