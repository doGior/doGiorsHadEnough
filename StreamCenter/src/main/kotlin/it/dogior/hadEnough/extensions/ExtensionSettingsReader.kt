package it.dogior.hadEnough.extensions

import android.graphics.drawable.Drawable
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView

internal sealed class ExtensionSettingsItem {
    class Heading(val text: String) : ExtensionSettingsItem()

    class Note(val icon: String?, val title: String?, val text: String, val card: Boolean) : ExtensionSettingsItem()

    /** [state] is an on/off setting, [selected] one choice of a list; both null for a plain action. */
    class Row(
        val icon: String?,
        val title: String,
        val summary: String?,
        val state: Boolean?,
        val selected: Boolean?,
        val controls: List<Control>,
        val enabled: Boolean,
        val target: View?,
    ) : ExtensionSettingsItem()

    class Actions(val actions: List<Row>) : ExtensionSettingsItem()

    class Field(val title: String, val example: String?, val secret: Boolean, val source: EditText) : ExtensionSettingsItem()

    class Slider(val title: String, val summary: String?, val source: SeekBar) : ExtensionSettingsItem()

    class Picture(val drawable: Drawable) : ExtensionSettingsItem()

    /** Something StreamCenter cannot draw: it stays available in the extension's own window. */
    object Unsupported : ExtensionSettingsItem()

    /** A small button of a row ([target] not null, or disabled) or the value shown between two of them. */
    class Control(val label: String, val isValue: Boolean, val target: View?)
}

/**
 * Turns the settings drawn by an extension into items for StreamCenter's own rows. It only looks at the
 * standard Android widgets on screen, never at the extension's classes, so new sections and options show up
 * by themselves when the extension is updated.
 */
internal object ExtensionSettingsReader {
    private const val HEADING_SP = 17f
    private const val LABEL_LENGTH = 60
    private const val VARIATION_SELECTOR = '\uFE0F'
    private val blanks = Regex("[\\t \\u00A0]+")
    private val onWords = setOf("on", "sì", "si", "attivo", "attiva", "attivato", "attivata", "abilitato")
    private val offWords = setOf("off", "no", "disattivo", "disattivato", "disattivata", "disabilitato")
    private val buttonSymbols = setOf("▲", "▼", "△", "▽", "↑", "↓", "⬆", "⬇", "−", "-", "+", "–")
    private val selectedMarks = setOf("●", "◉", "☑")
    private val unselectedMarks = setOf("○", "◯", "☐")
    private val ownListClasses = setOf("RecyclerView", "WebView", "ComposeView", "AbstractComposeView", "SurfaceView", "TextureView")

    fun read(page: View, skip: View? = null): List<ExtensionSettingsItem> {
        val items = mutableListOf<ExtensionSettingsItem>()
        collect(page, skip, items)
        return joinLabels(items)
    }

    fun visibleChildren(group: ViewGroup): List<View> =
        (0 until group.childCount).map(group::getChildAt).filter { it.visibility == View.VISIBLE }

    fun descendants(view: View): Sequence<View> = sequence {
        if (view !is ViewGroup) return@sequence
        visibleChildren(view).forEach { child ->
            yield(child)
            yieldAll(descendants(child))
        }
    }

    fun label(view: View): String? = (view as? TextView)?.text?.toString()?.replace(blanks, " ")?.trim()
        ?.takeIf(String::isNotEmpty) ?: view.contentDescription?.toString()?.trim()?.takeIf(String::isNotEmpty)

    private fun collect(view: View, skip: View?, items: MutableList<ExtensionSettingsItem>) {
        if (view === skip || view.visibility != View.VISIBLE) return
        when {
            view is EditText -> items += field(view)
            view is SeekBar -> items += ExtensionSettingsItem.Slider("", null, view)
            isOpaque(view) -> if (items.lastOrNull() !== ExtensionSettingsItem.Unsupported) items += ExtensionSettingsItem.Unsupported
            view is TextView -> text(view)?.let(items::add)
            view is ImageView -> image(view)?.let(items::add)
            view is ViewGroup -> collectGroup(view, skip, items)
        }
    }

    private fun collectGroup(group: ViewGroup, skip: View?, items: MutableList<ExtensionSettingsItem>) {
        val inner = descendants(group).toList()
        val children = visibleChildren(group)
        val sliders = inner.filterIsInstance<SeekBar>()
        val complex = skip != null && skip in inner || inner.any { it is EditText || it is SeekBar || isOpaque(it) }
        val interactive = inner.filter(::isInteractive)
        when {
            sliders.size == 1 && interactive.isEmpty() && inner.none { it is EditText || isOpaque(it) } -> {
                val texts = inner.filter(::isPlainText).mapNotNull(::label)
                if (texts.size > 2) children.forEach { collect(it, skip, items) }
                else items += ExtensionSettingsItem.Slider(texts.firstOrNull().orEmpty(), texts.getOrNull(1), sliders.single())
            }
            complex -> children.forEach { collect(it, skip, items) }
            isInteractive(group) -> items += clickableRow(group, inner) ?: return
            isSwitchRow(inner, interactive) -> items += clickableRow(group, inner) ?: return
            isHorizontal(group) -> collectLine(children, interactive, items)
            else -> children.forEach { collect(it, skip, items) }
        }
    }

    /** One line of widgets: a row followed by its small buttons, a few buttons side by side, or plain text. */
    private fun collectLine(children: List<View>, interactive: List<View>, items: MutableList<ExtensionSettingsItem>) {
        if (interactive.isEmpty() && children.none { symbol(it) in buttonSymbols }) {
            if (children.none { it is ImageView }) {
                children.flatMap { child -> listOf(child) + descendants(child) }.filter(::isPlainText).mapNotNull(::label)
                    .takeIf { it.isNotEmpty() }
                    ?.let { items += ExtensionSettingsItem.Note(null, null, it.joinToString(" "), card = false) }
            } else children.forEach { collect(it, null, items) }
            return
        }
        val symbols = children.filter { symbol(it) != null && (isInteractive(it) || symbol(it) in buttonSymbols) }
        val main = children.filterNot { it in symbols }
        val targets = main.filter { child -> isInteractive(child) || descendants(child).any(::isInteractive) }
        if (symbols.isNotEmpty() && targets.size <= 1) {
            val target = targets.singleOrNull()
            val row = target?.let { rowOf(it) }
            if (target == null || row != null) {
                val firstSymbol = children.indexOf(symbols.first())
                val before = children.take(firstSymbol).filterNot { it === target }
                val texts = before.flatMap { listOf(it) + descendants(it) }.filter(::isPlainText).mapNotNull(::label)
                val title = row?.title ?: texts.firstOrNull()
                if (title != null) {
                    items += (row ?: titled(title, texts.drop(1), null, null)).withControls(
                        children.drop(firstSymbol).mapNotNull(::control),
                    )
                    return
                }
            }
        }
        val rows = children.map(::rowOf)
        if (rows.size > 1 && rows.all { it != null && it.summary == null && it.state == null && it.controls.isEmpty() }) {
            items += ExtensionSettingsItem.Actions(rows.filterNotNull())
            return
        }
        children.forEach { collect(it, null, items) }
    }

    private fun rowOf(view: View): ExtensionSettingsItem.Row? {
        val items = mutableListOf<ExtensionSettingsItem>()
        collect(view, null, items)
        return items.singleOrNull() as? ExtensionSettingsItem.Row
    }

    private fun control(view: View): ExtensionSettingsItem.Control? {
        val symbol = symbol(view)
        if (symbol != null) return ExtensionSettingsItem.Control(symbol, isValue = false, target = view.takeIf(::isUsable))
        return label(view)?.let { ExtensionSettingsItem.Control(it, isValue = true, target = null) }
    }

    private fun clickableRow(group: ViewGroup, inner: List<View>): ExtensionSettingsItem.Row? {
        val toggle = inner.filterIsInstance<CompoundButton>().singleOrNull()
        val controls = inner.filter { it !== toggle && isInteractive(it) }.mapNotNull(::control).filterNot { it.isValue }
        val texts = inner.filter { isPlainText(it) && symbol(it) == null }.mapNotNull(::label).toMutableList()
        toggle?.let(::label)?.let { if (it !in texts) texts.add(0, it) }
        val state = toggle?.isChecked ?: texts.lastOrNull()?.takeIf { texts.size > 1 }?.let(::stateOf)
            ?.also { texts.removeAt(texts.lastIndex) }
        val title = texts.firstOrNull() ?: label(group) ?: return null
        return titled(title, texts.drop(1), state, if (isInteractive(group)) group else toggle).withControls(controls)
    }

    private fun titled(raw: String, more: List<String>, state: Boolean?, target: View?): ExtensionSettingsItem.Row {
        val lines = raw.lines().map(String::trim).filter(String::isNotEmpty) + more
        val (mark, title) = splitMark(lines.first())
        val selected = when (mark) {
            in selectedMarks -> true
            in unselectedMarks -> false
            else -> null
        }
        return ExtensionSettingsItem.Row(
            icon = mark.takeIf { selected == null }, title = title,
            summary = lines.drop(1).joinToString(" · ").takeIf(String::isNotEmpty),
            state = state, selected = selected, controls = emptyList(),
            enabled = target?.isEnabled != false, target = target,
        )
    }

    private fun ExtensionSettingsItem.Row.withControls(controls: List<ExtensionSettingsItem.Control>) =
        if (controls.isEmpty()) this
        else ExtensionSettingsItem.Row(icon, title, summary, state, selected, controls, enabled, target)

    private fun text(view: TextView): ExtensionSettingsItem? {
        val value = label(view) ?: return null
        if (view is CompoundButton) return titled(value, emptyList(), view.isChecked, view)
        if (isInteractive(view)) return titled(value, emptyList(), null, view)
        val card = view.background != null
        if (!card && isHeading(view, value)) return ExtensionSettingsItem.Heading(value)
        val (mark, rest) = splitMark(value)
        val lines = rest.lines()
        val title = if (card && lines.size > 1) lines.first() else null
        return ExtensionSettingsItem.Note(
            icon = mark, title = title, card = card,
            text = if (title == null) rest else lines.drop(1).joinToString("\n").trim(),
        )
    }

    private fun isHeading(view: TextView, value: String): Boolean {
        if (value.length > LABEL_LENGTH || '\n' in value) return false
        val headingSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, HEADING_SP, view.resources.displayMetrics)
        return view.typeface?.isBold == true || view.textSize >= headingSize
    }

    private fun image(view: ImageView): ExtensionSettingsItem? = when {
        isInteractive(view) -> label(view)?.let { titled(it, emptyList(), null, view) } ?: ExtensionSettingsItem.Unsupported
        else -> view.drawable?.let { ExtensionSettingsItem.Picture(it) }
    }

    private fun field(view: EditText): ExtensionSettingsItem.Field {
        val hint = view.hint?.toString()?.trim().orEmpty()
        val variation = view.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        return ExtensionSettingsItem.Field(
            title = hint.substringBefore(" (").trim(), example = hint.takeIf(String::isNotEmpty),
            secret = variation in setOf(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            ),
            source = view,
        )
    }

    /** A short text right above a field or a slider is its name. */
    private fun joinLabels(items: List<ExtensionSettingsItem>): List<ExtensionSettingsItem> {
        val joined = mutableListOf<ExtensionSettingsItem>()
        items.forEach { item ->
            val name = (joined.lastOrNull() as? ExtensionSettingsItem.Note)
                ?.takeIf { !it.card && it.icon == null && it.text.length <= LABEL_LENGTH && '\n' !in it.text }?.text
            joined += when {
                item is ExtensionSettingsItem.Field && name != null -> {
                    joined.removeAt(joined.lastIndex)
                    ExtensionSettingsItem.Field(name, item.example, item.secret, item.source)
                }
                item is ExtensionSettingsItem.Slider && item.title.isEmpty() && name != null -> {
                    joined.removeAt(joined.lastIndex)
                    ExtensionSettingsItem.Slider(name, item.summary, item.source)
                }
                else -> item
            }
        }
        return joined
    }

    private fun splitMark(value: String): Pair<String?, String> {
        val mark = value.substringBefore(' ').trimEnd(VARIATION_SELECTOR)
        val rest = value.substringAfter(' ', "").trim()
        if (rest.isEmpty() || mark.isEmpty()) return null to value
        if (mark == "ℹ") return "ⓘ" to rest
        return if (mark.any { it.isLetterOrDigit() || it.code < 0x2100 }) null to value else mark to rest
    }

    private fun stateOf(value: String): Boolean? = when (value.lowercase()) {
        in onWords -> true
        in offWords -> false
        else -> null
    }

    private fun symbol(view: View): String? {
        if (view is EditText || view is CompoundButton) return null
        if (view is TextView) {
            val value = view.text?.toString()?.trim()?.trimEnd(VARIATION_SELECTOR).orEmpty()
            return value.takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) <= 2 && it.none(Char::isLetterOrDigit) }
        }
        if (view !is ImageView || !isInteractive(view)) return null
        val description = view.contentDescription?.toString()?.lowercase().orEmpty()
        return when {
            listOf("alto", " su", "up").any { it in description } -> "↑"
            listOf("basso", "giù", "down").any { it in description } -> "↓"
            listOf("elimina", "rimuovi", "delete", "remove").any { it in description } -> "🗑"
            else -> "⋮"
        }
    }

    private fun isSwitchRow(inner: List<View>, interactive: List<View>): Boolean =
        interactive.size == 1 && interactive.single() is CompoundButton && inner.count(::isPlainText) in 1..3

    private fun isPlainText(view: View): Boolean =
        view is TextView && view !is EditText && view !is CompoundButton && label(view) != null

    private fun isInteractive(view: View): Boolean = view.hasOnClickListeners() || view is CompoundButton

    private fun isUsable(view: View): Boolean = isInteractive(view) && view.isEnabled

    private fun isHorizontal(group: ViewGroup): Boolean =
        group is LinearLayout && group.orientation == LinearLayout.HORIZONTAL

    private fun isOpaque(view: View): Boolean {
        if (view is AdapterView<*>) return true
        if (view is ProgressBar || view is TextView || view is ImageView) return false
        return generateSequence<Class<*>>(view.javaClass) { it.superclass }.any { it.simpleName in ownListClasses }
    }
}
