package it.dogior.hadEnough.settings

import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import it.dogior.hadEnough.extensions.AppWindows
import it.dogior.hadEnough.extensions.ExtensionSettingsItem
import it.dogior.hadEnough.extensions.ExtensionSettingsReader
import it.dogior.hadEnough.extensions.ExtensionSettingsWindow
import it.dogior.hadEnough.extensions.StreamCenterOptionalExtensions

/** Icon of a section found in an extension; the names not listed here simply get the generic one. */
internal fun extensionSectionIcon(name: String): String {
    val key = name.lowercase()
    return listOf(
        "🔌" to listOf("provider", "fonti", "sorgenti"),
        "🏠" to listOf("home"),
        "🏆" to listOf("topx", "top ", "classific"),
        "🌸" to listOf("anime"),
        "🎬" to listOf("kiss", "drama", "film", "serie"),
        "📺" to listOf("rai", "mediaset", "discovery", "tv", "canali"),
        "🔑" to listOf("debrid", "account", "chiav"),
        "🧲" to listOf("torrent"),
        "💬" to listOf("sottotitol"),
        "🔄" to listOf("sync", "sincron", "backup"),
        "⚙️" to listOf("altro", "avanzat", "general"),
    ).firstOrNull { (_, words) -> words.any { it in key } }?.first ?: "🧩"
}

/**
 * One section of an extension's settings, drawn with StreamCenter's rows. What it shows is read from the
 * extension itself (see [ExtensionSettingsWindow]): nothing here depends on which options it has.
 */
class StreamCenterExtensionSectionSettingsFragment : StreamCenterBaseSettingsFragment() {
    companion object {
        private const val ARG_KEY = "extension"
        private const val ARG_SECTION = "section"
        private const val POLL_MS = 400L
        private const val FAST_POLL_MS = 60L
        private const val SETTLE_MS = 1_500L
        private const val LIST_SHRINK_LIMIT = 2
        private val rank = Regex("^\\d{1,3}\\.\\s*")

        internal fun forSection(extensionKey: String, section: String?) = StreamCenterExtensionSectionSettingsFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_KEY, extensionKey)
                putString(ARG_SECTION, section)
            }
        }
    }

    /** A drawn item: while [shape] stays the same the view is only updated with [bind]. */
    private class DrawnItem(val shape: List<Any?>, val view: View, val bind: (ExtensionSettingsItem) -> Unit = {})

    private class FollowedRow(val title: String, val control: Int, val until: Long)

    private val entry get() = StreamCenterOptionalExtensions.entry(requireArguments().getString(ARG_KEY).orEmpty())
        ?: error("Estensione opzionale non disponibile")
    private val section get() = requireArguments().getString(ARG_SECTION)
    override val screenTitle get() = section ?: "Impostazioni ${entry.name}"
    override val screenIcon get() = section?.let(::extensionSectionIcon) ?: entry.icon

    private var content: LinearLayout? = null
    private var source: ExtensionSettingsWindow? = null
    private var ownWindow: View? = null
    private var knownWindows = emptyList<View>()
    private val drawn = mutableListOf<DrawnItem>()
    private var binding = false
    private var lastAction = 0L
    private var followed: FollowedRow? = null
    private var editor: AlertDialog? = null
    private val poll = Runnable { onPoll() }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = rootContainer()
        content = root
        return scroll(root, fixedSubmenuHeight = true)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (requireActivity().window.decorView.isAttachedToWindow) connect() else view.post { if (content != null) connect() }
    }

    override fun onStart() {
        super.onStart()
        schedulePoll()
    }

    override fun onStop() {
        content?.removeCallbacks(poll)
        super.onStop()
    }

    override fun onDestroyView() {
        content?.removeCallbacks(poll)
        editor?.dismiss()
        editor = null
        source?.close()
        source = null
        ownWindow = null
        content = null
        drawn.clear()
        super.onDestroyView()
    }

    private fun connect() {
        source?.close()
        source = null
        lastAction = SystemClock.uptimeMillis()
        val plugin = StreamCenterOptionalExtensions.loaded(entry)
        if (plugin == null) {
            draw(listOf(note("Riavvia CloudStream per caricare le impostazioni di ${entry.name}.")))
            return
        }
        val window = ExtensionSettingsWindow.open(plugin, requireActivity())
        knownWindows = AppWindows.roots()
        if (window == null) {
            draw(listOf(ExtensionSettingsItem.Unsupported))
            return
        }
        val name = section
        if (name != null && !window.openSection(name)) {
            window.close()
            draw(listOf(note("Questa sezione non c'è più nella versione installata di ${entry.name}."), ExtensionSettingsItem.Unsupported))
            return
        }
        source = window
        sync()
        schedulePoll()
    }

    private fun note(text: String) = ExtensionSettingsItem.Note(null, null, text, card = false)

    // ---------------------------------------------------------------- reading

    private fun schedulePoll() {
        val view = content ?: return
        view.removeCallbacks(poll)
        val settling = SystemClock.uptimeMillis() - lastAction < SETTLE_MS
        view.postDelayed(poll, if (settling) FAST_POLL_MS else POLL_MS)
    }

    private fun onPoll() {
        if (content == null || !isAdded) return
        val windows = AppWindows.roots()
        windows.filter { window -> knownWindows.none { it === window } }.forEach { styleExtensionDialog(it) }
        knownWindows = windows
        val own = ownWindow
        if (own != null && windows.none { it === own }) {
            // The same options may have been changed in the extension's own window.
            ownWindow = null
            connect()
        } else if (own == null) {
            val window = source
            if (window != null && !window.isOpen) connect() else sync()
        }
        schedulePoll()
    }

    private fun sync() {
        val window = source ?: return
        window.keepHidden()
        val items = arrange(window.read())
        // After a tap the extension may empty a list and fill it again: keep the rows until it is done.
        val settling = SystemClock.uptimeMillis() - lastAction < SETTLE_MS
        if (settling && items.size + LIST_SHRINK_LIMIT < drawn.size) return
        draw(items)
    }

    private fun arrange(items: List<ExtensionSettingsItem>): List<ExtensionSettingsItem> {
        val first = items.firstOrNull() as? ExtensionSettingsItem.Heading
        val body = if (first != null && first.text.equals(section, ignoreCase = true)) items.drop(1) else items
        val readable = body.filterNot { it === ExtensionSettingsItem.Unsupported }
        return if (readable.isEmpty() || readable.size < body.size) readable + ExtensionSettingsItem.Unsupported else readable
    }

    private fun act(target: View?) {
        target ?: return
        act { target.performClick() }
    }

    private fun act(change: () -> Unit) {
        AppWindows.openedBy {
            runCatching(change).onFailure { saveToast("${entry.name} non ha applicato la modifica. Riprova.") }
        }.forEach { styleExtensionDialog(it, blurBehind = true) }
        if (content == null) return
        knownWindows = AppWindows.roots()
        lastAction = SystemClock.uptimeMillis()
        sync()
        schedulePoll()
    }

    // ---------------------------------------------------------------- drawing

    private fun shapeOf(item: ExtensionSettingsItem, index: Int): List<Any?> = when (item) {
        is ExtensionSettingsItem.Heading -> listOf("heading", item.text, index == 0)
        is ExtensionSettingsItem.Note -> listOf("note", item.icon, item.title, item.text, item.card)
        is ExtensionSettingsItem.Row -> listOf(
            "row", item.icon, item.title, item.summary != null, item.state != null, item.selected != null, item.target != null,
            item.controls.map { if (it.isValue) null else it.label },
        )
        is ExtensionSettingsItem.Actions -> listOf("actions", item.actions.map { it.icon to it.title })
        is ExtensionSettingsItem.Field -> listOf("field", item.title)
        is ExtensionSettingsItem.Slider -> listOf("slider", item.summary != null, item.source.max)
        is ExtensionSettingsItem.Picture -> listOf("picture", item.drawable)
        ExtensionSettingsItem.Unsupported -> listOf("unsupported")
    }

    /** Replaces only the rows that really changed, so scroll, focus and animations are kept. */
    private fun draw(items: List<ExtensionSettingsItem>) {
        val root = content ?: return
        val shapes = items.mapIndexed { index, item -> shapeOf(item, index) }
        var head = 0
        while (head < minOf(items.size, drawn.size) && drawn[head].shape == shapes[head]) head++
        var tail = 0
        while (tail < minOf(items.size, drawn.size) - head &&
            drawn[drawn.lastIndex - tail].shape == shapes[shapes.lastIndex - tail]
        ) tail++
        val focus = focusPosition(root)
        val removed = drawn.size - head - tail
        val added = items.size - head - tail
        if (removed > 0) {
            root.removeViews(head, removed)
            repeat(removed) { drawn.removeAt(head) }
        }
        for (index in head until head + added) {
            val item = build(items[index], shapes[index], index)
            drawn.add(index, item)
            root.addView(item.view, index)
        }
        binding = true
        items.forEachIndexed { index, item -> drawn[index].bind(item) }
        binding = false
        if (removed > 0 || added > 0) restoreFocus(focus, head until head + removed)
        followMovedRow(items)
    }

    private fun build(item: ExtensionSettingsItem, shape: List<Any?>, index: Int): DrawnItem = when (item) {
        is ExtensionSettingsItem.Heading ->
            DrawnItem(shape, sectionHeading(item.text, topMargin = if (index == 0) 0 else 16))
        is ExtensionSettingsItem.Note -> DrawnItem(shape, noteView(item))
        is ExtensionSettingsItem.Row -> rowItem(item, shape)
        is ExtensionSettingsItem.Actions -> actionsItem(item, shape)
        is ExtensionSettingsItem.Field -> fieldItem(item, shape)
        is ExtensionSettingsItem.Slider -> sliderItem(item, shape)
        is ExtensionSettingsItem.Picture -> DrawnItem(shape, ImageView(requireContext()).apply {
            setImageDrawable(item.drawable.constantState?.newDrawable(resources) ?: item.drawable)
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(dp(180), dp(180)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(10)
            }
        })
        ExtensionSettingsItem.Unsupported -> DrawnItem(shape, navigationRow(
            title = if (drawn.isEmpty()) "Apri le impostazioni di ${entry.name}" else "Altre opzioni",
            summary = "Nella finestra di ${entry.name}", icon = "↗",
        ) { openExtensionWindow() })
    }

    private fun noteView(item: ExtensionSettingsItem.Note): View {
        if (!item.card) {
            return bodyText(listOfNotNull(item.icon, item.text).joinToString(" ")).apply {
                setPadding(dp(6), 0, dp(6), dp(4))
            }
        }
        val accent = if (item.icon == "⚠") COLOR_EXPERIMENTAL else COLOR_ACCENT
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = cardBackground(tint(accent, "14"), tint(accent, "55"), 14)
            layoutParams = verticalParams(top = 8)
            item.icon?.let { addView(iconBadge(it, accent, size = 32, marginEnd = 12)) }
            addView(LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                item.title?.let { addView(titleText(it, 14)) }
                addView(bodyText(item.text, 12).apply { if (item.title != null) setPadding(0, dp(3), 0, 0) })
            })
        }
    }

    private fun rowItem(first: ExtensionSettingsItem.Row, shape: List<Any?>): DrawnItem {
        var current = first
        lateinit var rowView: View
        val toggle = first.state?.let { state ->
            styledSwitch(state) { if (!binding) act(current.target) }.drivenByRow()
        }
        val check = first.selected?.let { iconBadge("✓", COLOR_ACCENT, size = 32, marginEnd = 6) }
        val controls = first.controls.mapIndexed { index, control ->
            if (control.isValue) titleText(control.label, 15).apply {
                gravity = Gravity.CENTER
                minWidth = dp(36)
                setPadding(dp(8), 0, 0, 0)
            } else {
                val symbol = iconFor(control.label)
                reorderIconButton(symbol, describe(symbol, first.title), COLOR_ACCENT, control.target != null) {
                    if (symbol == "↑" || symbol == "↓") {
                        followed = FollowedRow(current.title.replace(rank, ""), index, SystemClock.uptimeMillis() + SETTLE_MS)
                    }
                    act(current.controls.getOrNull(index)?.target)
                }
            }
        }
        val end = toggle ?: check ?: chevron(COLOR_ACCENT).takeIf { first.target != null && controls.isEmpty() }
        val views = settingsRow(
            title = first.title, summary = first.summary, icon = first.icon, accent = COLOR_ACCENT,
            trailingViews = controls + listOfNotNull(end),
            accessibilityState = first.selected?.let { { if (current.selected == true) "Selezionata" else "Non selezionata" } },
            onClick = first.target?.let { { if (toggle != null) toggle.toggle() else act(current.target) } },
        )
        rowView = views.view
        views.title.apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        views.summary?.oneLine()
        return DrawnItem(shape, rowView) { item ->
            current = item as ExtensionSettingsItem.Row
            views.summary?.update(current.summary.orEmpty())
            check?.visibility = if (current.selected == true) View.VISIBLE else View.INVISIBLE
            toggle?.let { if (it.isChecked != current.state) it.isChecked = current.state == true }
            if (rowView.isEnabled != current.enabled) rowView.isEnabled = current.enabled
            val shown = if (current.state != false && current.enabled) 1f else settingsRowDisabledAlpha
            if (rowView.tag != shown) {
                if (rowView.tag == null) rowView.alpha = shown else animateViewAlpha(rowView, shown)
                rowView.tag = shown
            }
            current.controls.forEachIndexed { index, control ->
                val view = controls[index]
                if (control.isValue) view.update(control.label)
                else if (view.isEnabled != (control.target != null)) {
                    view.isEnabled = control.target != null
                    view.alpha = if (view.isEnabled) 1f else 0.4f
                }
            }
        }
    }

    private fun actionsItem(first: ExtensionSettingsItem.Actions, shape: List<Any?>): DrawnItem {
        var current = first
        val row = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = verticalParams(top = 10)
            first.actions.forEachIndexed { index, action ->
                addView(actionButton(action.title, COLOR_ACCENT) { act(current.actions[index].target) }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (index > 0) marginStart = dp(10)
                    }
                })
            }
        }
        return DrawnItem(shape, row) { current = it as ExtensionSettingsItem.Actions }
    }

    private fun fieldItem(first: ExtensionSettingsItem.Field, shape: List<Any?>): DrawnItem {
        var current = first
        val title = first.title.ifEmpty { "Testo" }
        val summary = bodyText("").oneLine()
        val views = settingsRow(
            title = title, icon = "✎", summaryView = summary, trailingViews = listOf(chevron(COLOR_ACCENT)),
        ) { editField(title, current) }
        return DrawnItem(shape, views.view) { item ->
            current = item as ExtensionSettingsItem.Field
            val value = current.source.text?.toString().orEmpty()
            summary.update(when {
                value.isEmpty() -> "Non impostato"
                current.secret -> "••••••••"
                else -> value
            })
        }
    }

    private fun editField(title: String, field: ExtensionSettingsItem.Field) {
        val target = field.source
        val box = input(target.text?.toString().orEmpty()).apply {
            hint = field.example
            inputType = target.inputType
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setSelection(text.length)
        }
        editor?.dismiss()
        editor = AlertDialog.Builder(requireContext())
            .setCustomTitle(dialogTitle(title))
            .setView(FrameLayout(requireContext()).apply {
                setPadding(dp(20), dp(16), dp(20), dp(8))
                addView(box)
            })
            .setNegativeButton("Annulla", null)
            .setPositiveButton("Salva") { _, _ -> act { target.setText(box.text) } }
            .create().also { dialog ->
                applyDialogBackdrop(dialog)
                dialog.show()
            }
    }

    private fun sliderItem(first: ExtensionSettingsItem.Slider, shape: List<Any?>): DrawnItem {
        var current = first
        val title = titleText(first.title, 15)
        val summary = first.summary?.let { bodyText(it) }
        val bar = SeekBar(requireContext()).apply {
            max = first.source.max
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) min = first.source.min
            keyProgressIncrement = first.source.keyProgressIncrement
            val tint = ColorStateList.valueOf(Color.parseColor(COLOR_ACCENT))
            progressTintList = tint
            thumbTintList = tint
            layoutParams = verticalParams(top = 8)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser && !binding) act { moveSlider(current.source, progress) }
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        val card = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = cardBackground(COLOR_CARD, COLOR_CARD, 14)
            layoutParams = verticalParams(top = 10)
            addView(title)
            summary?.let(::addView)
            addView(bar)
        }
        return DrawnItem(shape, card) { item ->
            current = item as ExtensionSettingsItem.Slider
            title.update(current.title)
            summary?.update(current.summary.orEmpty())
            if (bar.progress != current.source.progress) bar.progress = current.source.progress
        }
    }

    /** Moved like a user would, because an extension may ignore the changes made by code. */
    private fun moveSlider(target: SeekBar, progress: Int) {
        val arguments = Bundle().apply {
            putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, progress.toFloat())
        }
        target.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, arguments)
        if (target.progress != progress) target.progress = progress
    }

    private fun iconFor(symbol: String): String = when (symbol) {
        "▲", "△", "⬆" -> "↑"
        "▼", "▽", "⬇" -> "↓"
        "-", "–" -> "−"
        else -> symbol
    }

    private fun describe(symbol: String, title: String): String = when (symbol) {
        "↑" -> "Sposta $title in alto"
        "↓" -> "Sposta $title in basso"
        "+" -> "Aumenta $title"
        "−" -> "Diminuisci $title"
        else -> title
    }

    private fun TextView.oneLine(): TextView = apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun TextView.update(value: String) {
        if (text.toString() != value) text = value
    }

    // ---------------------------------------------------------------- remote control focus

    private fun focusPosition(root: ViewGroup): Pair<Int, Int>? {
        val focused = root.findFocus()?.takeIf { it !== root && !it.isInTouchMode } ?: return null
        val index = drawn.indexOfFirst { item -> generateSequence<Any>(focused) { (it as? View)?.parent }.any { it === item.view } }
        return if (index < 0) null else index to focusables(drawn[index].view).indexOf(focused)
    }

    private fun focusables(view: View): List<View> = view.getFocusables(View.FOCUS_FORWARD)

    private fun restoreFocus(position: Pair<Int, Int>?, replaced: IntRange) {
        val (index, control) = position ?: return
        if (index !in replaced) return
        val row = drawn.getOrNull(index.coerceAtMost(drawn.lastIndex))?.view ?: return
        focusables(row).let { it.getOrNull(control) ?: it.firstOrNull() }?.requestFocus()
    }

    /** With the remote control the focus stays on the row being moved, so it can be moved again. */
    private fun followMovedRow(items: List<ExtensionSettingsItem>) {
        val target = followed ?: return
        if (SystemClock.uptimeMillis() > target.until || content?.isInTouchMode != false) {
            followed = null
            return
        }
        val index = items.indexOfFirst { it is ExtensionSettingsItem.Row && it.title.replace(rank, "") == target.title }
        val row = items.getOrNull(index) as? ExtensionSettingsItem.Row ?: return
        val controls = row.controls.withIndex().filter { it.value.target != null }
        val control = controls.firstOrNull { it.index == target.control } ?: controls.firstOrNull() ?: return
        val label = describe(iconFor(control.value.label), row.title)
        focusables(drawn[index].view).firstOrNull { it.contentDescription == label }?.requestFocus()
    }

    // ---------------------------------------------------------------- windows of the extension

    private fun openExtensionWindow() {
        val plugin = StreamCenterOptionalExtensions.loaded(entry)
        val opened = runCatching { plugin?.let { ExtensionSettingsWindow.show(it, requireActivity()) } }.getOrNull()
        ownWindow = opened?.lastOrNull()
        knownWindows = AppWindows.roots()
        if (plugin?.openSettings == null) saveToast("${entry.name} non ha impostazioni da aprire")
    }

    /** Gives the look of StreamCenter to the small dialogs of the extension (confirmations, keys, texts). */
    private fun styleExtensionDialog(root: View, blurBehind: Boolean = false) {
        val titleId = Resources.getSystem().getIdentifier("alertTitle", "id", "android")
        val title = (if (titleId != 0) root.findViewById<View>(titleId) else null) as? TextView
        // Only the plain Android dialogs: those of CloudStream and StreamCenter are AndroidX ones.
        if (title == null) return
        val (positive, neutral, negative) = listOf(android.R.id.button1, android.R.id.button3, android.R.id.button2)
            .map { root.findViewById<View>(it) as? Button }
        root.background = InsetDrawable(outlined(COLOR_STROKE, COLOR_GROUP, 22), dp(16), dp(24), dp(16), dp(24))
        styleDialogActionButtons(positive, neutral, negative)
        ExtensionSettingsReader.descendants(root).toList().forEach { view ->
            when {
                view === positive || view === neutral || view === negative -> Unit
                view === title -> dialogTitle("").let { model ->
                    title.typeface = model.typeface
                    title.textSize = 21f
                    title.gravity = Gravity.CENTER
                    title.setTextColor(Color.parseColor(COLOR_TEXT))
                }
                view is EditText -> {
                    view.setTextColor(Color.parseColor(COLOR_TEXT))
                    view.setHintTextColor(Color.parseColor(COLOR_MUTED))
                    view.background = input("").background
                    view.setPadding(dp(14), dp(10), dp(14), dp(10))
                }
                view is CompoundButton -> {
                    view.setTextColor(Color.parseColor(COLOR_TEXT))
                    view.buttonTintList = ColorStateList.valueOf(Color.parseColor(COLOR_ACCENT))
                }
                view is Button -> {
                    styleDialogActionButton(view, COLOR_ACCENT, filled = false)
                    (view.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart = 0
                }
                view is TextView && !view.hasOnClickListeners() -> view.setTextColor(Color.parseColor(when {
                    view.id == android.R.id.message -> COLOR_TEXT
                    view.textSize >= 24 * resources.displayMetrics.density -> COLOR_ACCENT
                    else -> COLOR_MUTED
                }))
            }
        }
        if (blurBehind) blurWhileOpen(root)
    }

    private fun blurWhileOpen(dialog: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !visualBlurEnabled) return
        val backdrop = settingsHost?.view ?: view ?: return
        val radius = dp(7).toFloat()
        backdrop.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        dialog.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = backdrop.setRenderEffect(null)
        })
    }
}
