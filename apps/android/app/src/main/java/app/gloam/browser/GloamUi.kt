package app.gloam.browser

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * Shared design tokens and view factories for the Gloam Android UI system.
 *
 * Every screen (browser chrome, tab switcher, bottom sheets, lists, forms)
 * builds its controls through these helpers so the app keeps one coherent
 * Blue Hour look: Sora display type, Inter body type, JetBrains Mono for
 * micro-labels, soft accent bubbles and rounded elevated cards.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object GloamUi {

    // ------------------------------------------------------------- palette
    const val BG = "#070A0F"
    const val SURFACE = "#0F1620"
    const val ELEVATED = "#151F2C"
    const val ELEVATED_HIGH = "#1B2838"
    const val BORDER = "#243041"
    const val BORDER_STRONG = "#33465E"
    const val TEXT = "#E8EDF3"
    const val TEXT_SECONDARY = "#A9B6C5"
    const val TEXT_MUTED = "#7D8A99"
    const val VIOLET = "#7C5CFF"
    const val DUSK = "#FF5C7A"
    const val SIGNAL = "#3DDC97"
    const val BLUEPRINT = "#5BA8FF"
    const val PRIVATE = "#9CA3FF"
    const val WARNING = "#FFB454"
    const val DANGER = "#FF4D6D"

    // Private window palette
    const val PRIVATE_BG = "#0A0C1A"
    const val PRIVATE_SURFACE = "#141830"
    const val PRIVATE_ELEVATED = "#1B2040"
    const val PRIVATE_BORDER = "#333B6B"
    const val PRIVATE_TEXT = "#EEF0FF"
    const val PRIVATE_MUTED = "#B4B9E0"
    const val PRIVATE_DIM = "#8E95C4"

    const val DISPLAY_FAMILY = "sora"
    const val MONO_FAMILY = "jetbrains_mono"
    const val BODY_FAMILY = "inter"

    private const val MONO = MONO_FAMILY
    private const val DISPLAY = DISPLAY_FAMILY
    private const val BODY = BODY_FAMILY

    // --------------------------------------------------------------- fonts
    private val fontCache = HashMap<String, Typeface>()

    fun typeface(context: Context, family: String): Typeface {
        val resId = when (family) {
            DISPLAY -> R.font.sora
            MONO -> R.font.jetbrains_mono
            else -> R.font.inter
        }
        return fontCache.getOrPut(family) {
            ResourcesCompat.getFont(context, resId)
                ?: Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
    }

    /** Weighted instance of a bundled variable font (API 28+). */
    fun typeface(context: Context, family: String, weight: Int): Typeface {
        val base = typeface(context, family)
        return runCatching { Typeface.create(base, weight, false) }
            .getOrDefault(base)
    }

    // ---------------------------------------------------------- primitives
    fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    fun color(hex: String): Int = Color.parseColor(hex)

    fun text(
        context: Context,
        value: String,
        size: Float,
        colorHex: String = TEXT,
        family: String = BODY,
        weight: Int = Typeface.NORMAL,
        maxLines: Int = 1,
        gravity: Int = Gravity.START or Gravity.CENTER_VERTICAL
    ): TextView = TextView(context).apply {
        text = value
        // Variable-font weight is carried by the Typeface itself (API 28+).
        setTypeface(typeface(context, family, weight), Typeface.NORMAL)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(Color.parseColor(colorHex))
        maxLinesCompat(maxLines)
        includeFontPadding = false
        this.gravity = gravity
    }

    private fun TextView.maxLinesCompat(lines: Int) {
        if (lines == 1) {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        } else {
            maxLines = lines
        }
    }

    /** Uppercase JetBrains Mono micro-label (eyebrow / section title). */
    fun eyebrow(context: Context, value: String, colorHex: String = BLUEPRINT): TextView =
        text(context, value.uppercase(), 10.5f, colorHex, MONO, 700)

    /** Small rounded bubble behind an accent icon. */
    fun iconBubble(
        context: Context,
        iconRes: Int,
        accentHex: String,
        sizeDp: Int = 38,
        iconDp: Int = 18,
        cornerDp: Int = 13
    ): FrameLayout {
        val bubble = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(context, sizeDp), dp(context, sizeDp)
            )
            background = GradientDrawable().apply {
                cornerRadius = dp(context, cornerDp).toFloat()
                setColor(withAlpha(accentHex, 0x24))
                setStroke(dp(context, 1), withAlpha(accentHex, 0x3D))
            }
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            setColorFilter(Color.parseColor(accentHex))
            layoutParams = FrameLayout.LayoutParams(
                dp(context, iconDp), dp(context, iconDp), Gravity.CENTER
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        bubble.addView(icon)
        return bubble
    }

    fun withAlpha(hex: String, alpha: Int): Int {
        val base = Color.parseColor(hex)
        return Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base))
    }

    /** Tinted section divider. */
    fun divider(context: Context, colorHex: String = BORDER): View =
        View(context).apply {
            setBackgroundColor(Color.parseColor(colorHex))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1)
            ).apply {
                topMargin = dp(context, 12)
                bottomMargin = dp(context, 12)
            }
        }

    /** Soft info note with an optional leading icon. */
    fun note(
        context: Context,
        value: String,
        accentHex: String? = null,
        iconRes: Int = 0
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setBackgroundResource(R.drawable.gloam_empty)
            setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10) }
        }
        if (iconRes != 0) {
            row.addView(iconBubble(context, iconRes, accentHex ?: BLUEPRINT, 32, 16, 11).apply {
                layoutParams = LinearLayout.LayoutParams(
                    dp(context, 32), dp(context, 32)
                ).apply { marginEnd = dp(context, 12) }
            })
        }
        row.addView(text(context, value, 12.5f, TEXT_SECONDARY, BODY, Typeface.NORMAL, 40).apply {
            setLineSpacing(0f, 1.35f)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        return row
    }

    /** Primary gradient pill button. */
    fun primaryButton(
        context: Context,
        label: String,
        privateStyle: Boolean = false,
        iconRes: Int = 0,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        isAllCaps = false
        gravity = Gravity.CENTER
        includeFontPadding = false
        minHeight = dp(context, 50)
        setTypeface(typeface(context, DISPLAY, 700), Typeface.BOLD)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTextColor(Color.parseColor(if (privateStyle) PRIVATE_BG else "#FFFFFF"))
        setBackgroundResource(
            if (privateStyle) R.drawable.gloam_button_primary_private
            else R.drawable.gloam_button_primary
        )
        if (iconRes != 0) {
            setCompoundDrawablesRelativeWithTinted(
                iconRes,
                if (privateStyle) Color.parseColor(PRIVATE_BG) else Color.parseColor("#FFFFFF")
            )
            compoundDrawablePadding = dp(context, 8)
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(context, 4) }
    }

    /** Outlined secondary pill button. */
    fun outlineButton(
        context: Context,
        label: String,
        privateStyle: Boolean = false,
        iconRes: Int = 0,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        isAllCaps = false
        gravity = Gravity.CENTER
        includeFontPadding = false
        minHeight = dp(context, 48)
        setTypeface(typeface(context, DISPLAY, 600), Typeface.NORMAL)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(
            Color.parseColor(
                if (privateStyle) PRIVATE_MUTED else TEXT_SECONDARY
            )
        )
        setBackgroundResource(R.drawable.gloam_button_outline)
        if (iconRes != 0) {
            setCompoundDrawablesRelativeWithTinted(
                iconRes,
                if (privateStyle) Color.parseColor(PRIVATE) else Color.parseColor(BLUEPRINT)
            )
            compoundDrawablePadding = dp(context, 8)
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(context, 8) }
    }

    /** Destructive pill button. */
    fun dangerButton(context: Context, label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            isAllCaps = false
            gravity = Gravity.CENTER
            includeFontPadding = false
            minHeight = dp(context, 48)
            setTypeface(typeface(context, DISPLAY, 600), Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor(DANGER))
            setBackgroundResource(R.drawable.gloam_button_danger)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 8) }
        }

    private fun TextView.setCompoundDrawablesRelativeWithTinted(
        iconRes: Int,
        tintColor: Int
    ) {
        val drawable = ContextCompat.getDrawable(context, iconRes)?.mutate()
        drawable?.setTint(tintColor)
        setCompoundDrawablesRelative(drawable, null, null, null)
    }

    /** Icon + title + subtitle + chevron action row card. */
    fun rowCard(
        context: Context,
        iconRes: Int,
        title: String,
        subtitle: String? = null,
        accentHex: String = BLUEPRINT,
        chevron: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setBackgroundResource(R.drawable.gloam_row)
            setPadding(dp(context, 14), dp(context, 12), dp(context, 12), dp(context, 12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8) }
            setOnClickListener { onClick() }
        }
        row.addView(iconBubble(context, iconRes, accentHex, 40, 19, 14).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(context, 40), dp(context, 40)
            ).apply { marginEnd = dp(context, 13) }
        })
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        body.addView(text(context, title, 14f, TEXT, BODY, 600))
        if (!subtitle.isNullOrBlank()) {
            body.addView(text(context, subtitle, 11.5f, TEXT_MUTED, BODY, 500).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 2) }
            })
        }
        row.addView(body)
        if (chevron) {
            val arrow = ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron)
                setColorFilter(Color.parseColor(TEXT_MUTED))
                layoutParams = FrameLayout.LayoutParams(
                    dp(context, 18), dp(context, 18)
                ).apply { marginStart = dp(context, 8) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(arrow)
        }
        return row
    }

    /**
     * Content row for lists (bookmarks, history, logins, …): icon bubble,
     * title, subtitle and an optional trailing icon action (e.g. remove).
     */
    fun listRow(
        context: Context,
        iconRes: Int,
        title: String,
        subtitle: String? = null,
        accentHex: String = BLUEPRINT,
        trailingIconRes: Int? = null,
        trailingTintHex: String = DANGER,
        onTrailingClick: (() -> Unit)? = null,
        onRowClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setBackgroundResource(R.drawable.gloam_row)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 8), dp(context, 10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8) }
            setOnClickListener { onRowClick() }
        }
        row.addView(iconBubble(context, iconRes, accentHex, 40, 19, 14).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(context, 40), dp(context, 40)
            ).apply { marginEnd = dp(context, 12) }
        })
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        body.addView(text(context, title, 13.5f, TEXT, BODY, 600, 2))
        if (!subtitle.isNullOrBlank()) {
            body.addView(text(context, subtitle, 11f, TEXT_MUTED, BODY, 500).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 2) }
            })
        }
        row.addView(body)
        val trailingIcon = trailingIconRes
        if (trailingIcon != null && trailingIcon != 0 && onTrailingClick != null) {
            val action = ImageView(context).apply {
                setImageResource(trailingIcon)
                setColorFilter(Color.parseColor(trailingTintHex))
                setBackgroundResource(R.drawable.gloam_icon_button)
                layoutParams = LinearLayout.LayoutParams(
                    dp(context, 38), dp(context, 38)
                ).apply {
                    marginStart = dp(context, 6)
                    gravity = Gravity.CENTER_VERTICAL
                }
                setPadding(dp(context, 9), dp(context, 9), dp(context, 9), dp(context, 9))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                isClickable = true
                isFocusable = true
                contentDescription = null
                setOnClickListener { onTrailingClick() }
            }
            row.addView(action)
        }
        return row
    }

    /** Modern text field with a floating-style label above it. */
    fun labeledField(
        context: Context,
        labelText: String,
        hint: String,
        value: String = "",
        inputType: Int = android.text.InputType.TYPE_CLASS_TEXT,
        privateStyle: Boolean = false,
        mono: Boolean = false
    ): Pair<LinearLayout, android.widget.EditText> {
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 12) }
        }
        wrap.addView(eyebrow(context, labelText, if (privateStyle) PRIVATE else BLUEPRINT).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 6) }
        })
        val field = android.widget.EditText(context).apply {
            this.hint = hint
            setText(value)
            this.inputType = inputType
            isSingleLine = true
            setTextColor(
                Color.parseColor(if (privateStyle) PRIVATE_TEXT else TEXT)
            )
            setHintTextColor(
                Color.parseColor(if (privateStyle) PRIVATE_DIM else TEXT_MUTED)
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(
                typeface(context, if (mono) MONO else BODY, 500),
                Typeface.NORMAL
            )
            setBackgroundResource(
                if (privateStyle) R.drawable.gloam_field_private else R.drawable.gloam_field
            )
            setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
            minHeight = dp(context, 48)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        wrap.addView(field)
        return wrap to field
    }

    /** Modern switch row: title + optional description + custom switch. */
    fun switchRow(
        context: Context,
        title: String,
        description: String? = null,
        checked: Boolean,
        privateStyle: Boolean = false,
        onCheckedChange: (Boolean) -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setBackgroundResource(R.drawable.gloam_row)
            setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8) }
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        body.addView(text(context, title, 14f, if (privateStyle) PRIVATE_TEXT else TEXT, BODY, 600))
        if (!description.isNullOrBlank()) {
            body.addView(text(context, description, 11.5f, TEXT_MUTED, BODY, 500).apply {
                setLineSpacing(0f, 1.3f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 3) }
            })
        }
        row.addView(body)
        val toggle = GloamToggle(context).apply {
            setOn(checked)
            setOnToggleListener { onCheckedChange(it) }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(context, 12) }
        }
        row.addView(toggle)
        row.setOnClickListener { toggle.toggle() }
        return row
    }
}
