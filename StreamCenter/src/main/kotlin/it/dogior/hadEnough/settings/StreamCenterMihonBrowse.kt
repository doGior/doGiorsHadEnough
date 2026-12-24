package it.dogior.hadEnough.settings

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.utils.ImageLoader
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import it.dogior.hadEnough.catalog.StreamCenterHomeImports
import it.dogior.hadEnough.mihon.MihonExtensions
import it.dogior.hadEnough.mihon.MihonFilters
import it.dogior.hadEnough.mihon.MihonLoadedSource
import it.dogior.hadEnough.mihon.MihonSavedSection
import it.dogior.hadEnough.mihon.MihonSections
import it.dogior.hadEnough.mihon.MihonSettings
import it.dogior.hadEnough.mihon.StreamCenterMihon
import it.dogior.hadEnough.mihon.mihonCall
import it.dogior.hadEnough.util.StreamCenterVpnGuard
import it.dogior.hadEnough.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Browses the titles of a Mihon extension like the Mihon app: popular, latest updates, and search with
 * the filters of the source. A search can be saved as a Home row or used in CloudStream's search.
 */
class StreamCenterMihonBrowseFragment : StreamCenterBaseSettingsFragment() {
    /** What is being shown; kept while the app is open, so coming back finds the same list. */
    private data class Request(val section: String, val query: String = "", val filters: String = MihonFilters.NONE)

    private val pkg: String get() = arguments?.getString(ARG_PKG).orEmpty()

    override val screenTitle: String
        get() = MihonSettings.installed().firstOrNull { it.pkg == pkg }?.name ?: "Mihon"

    override val screenAccent: String get() = COLOR_MIHON

    private var sources: List<MihonLoadedSource> = emptyList()
    private var loaded: MihonLoadedSource? = null
    private var request = Request(MihonSections.POPULAR)
    private var page = 0
    private var loadJob: Job? = null
    private val shown = mutableSetOf<String>()

    private var controls: LinearLayout? = null
    private var grid: LinearLayout? = null
    private var footer: LinearLayout? = null
    private var queryField: EditText? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = rootContainer().apply {
            setPadding(paddingLeft, 0, paddingRight, paddingBottom)
            minimumHeight = standardSubmenuMinimumHeight()
        }
        root.addView(input("").apply {
            hint = "Cerca un titolo"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            layoutParams = verticalParams(top = 4)
            setOnEditorActionListener { _, action, event ->
                if (action != EditorInfo.IME_ACTION_SEARCH && event == null) return@setOnEditorActionListener false
                if (event == null || event.action == android.view.KeyEvent.ACTION_DOWN) submitQuery()
                true
            }
        }.also { queryField = it })
        controls = column().also(root::addView)
        grid = column().also(root::addView)
        footer = column().also(root::addView)
        return scroll(root, fixedSubmenuHeight = true)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        showMessage("Avvio dell'estensione…")
        viewLifecycleOwner.lifecycleScope.launch {
            sources = withContext(Dispatchers.IO) {
                MihonExtensions.usable().firstOrNull { it.pkg == pkg }?.let(MihonExtensions::sourcesOf).orEmpty()
            }
            val wanted = arguments?.getString(ARG_SOURCE)?.toLongOrNull() ?: lastSource[pkg]
            val source = sources.firstOrNull { it.id == wanted }
                ?: sources.firstOrNull { it.source.language == "it" }
                ?: sources.firstOrNull()
            if (source == null) {
                showMessage(MihonExtensions.loadError(pkg)?.let { "L'estensione non si avvia: $it" } ?: "Estensione disattivata")
                return@launch
            }
            val saved = arguments?.getString(ARG_SECTION)?.let { key -> MihonSections.saved().firstOrNull { it.sectionKey == key } }
            arguments?.apply { remove(ARG_SECTION); remove(ARG_SOURCE) }
            selectSource(source, saved?.let { Request(SEARCH, it.query, it.filters) })
        }
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        controls = null
        grid = null
        footer = null
        queryField = null
        super.onDestroyView()
    }

    private fun selectSource(source: MihonLoadedSource, initial: Request? = null) {
        loaded = source
        lastSource[pkg] = source.id
        open(initial ?: lastRequest[source.id] ?: Request(MihonSections.POPULAR))
    }

    private fun open(next: Request) {
        val source = loaded ?: return
        request = next
        lastRequest[source.id] = next
        queryField?.apply { if (text.toString() != next.query) setText(next.query) }
        renderControls()
        reload()
    }

    private fun submitQuery() {
        val field = queryField ?: return
        (field.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
        search(field.text.toString().trim(), request.filters)
    }

    /** With neither text nor filters there is nothing to search: back to the popular titles. */
    private fun search(query: String, filters: String) = open(
        if (query.isBlank() && MihonFilters.count(filters) == 0) Request(MihonSections.POPULAR) else Request(SEARCH, query, filters),
    )

    // ---- Controls ----

    private fun column() = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = verticalParams()
    }

    private fun renderControls() {
        val container = controls ?: return
        val source = loaded ?: return
        container.removeAllViews()
        val filterCount = MihonFilters.count(request.filters)
        container.addView(chipRow(buildList {
            add(optionChip("Popolari", request.section == MihonSections.POPULAR) { open(Request(MihonSections.POPULAR)) })
            if (source.supportsLatest) {
                add(optionChip("Ultimi", request.section == MihonSections.LATEST) { open(Request(MihonSections.LATEST)) })
            }
            add(optionChip(if (filterCount == 0) "Filtri" else "Filtri ($filterCount)", filterCount > 0) { showFilters() })
            if (sources.size > 1) add(optionChip("Lingua: ${languageOf(source)}", false) { chooseSource() })
        }))
        val saved = MihonSections.saved().filter { it.sourceId == source.id }
        if (saved.isNotEmpty()) {
            container.addView(chipRow(saved.map { section ->
                val selected = request.section == SEARCH && request.query == section.query && request.filters == section.filters
                optionChip(section.name, selected) { open(Request(SEARCH, section.query, section.filters)) }
            }))
        }
        if (request.section != SEARCH) return
        val description = MihonFilters.describe(request.filters)
        if (description.isNotBlank()) {
            container.addView(bodyText(description, 13).apply { setPadding(dp(4), dp(12), dp(4), 0) })
        }
        if (saved.none { it.query == request.query && it.filters == request.filters }) {
            container.addView(actionButton("Salva come sezione", COLOR_MIHON) { showSaveDialog() }.apply {
                layoutParams = verticalParams(top = 12)
            })
        }
        if (filterCount > 0 || MihonFilters.count(MihonSections.searchFilters(source.id)) > 0) {
            container.addView(switchRow(
                title = "Filtri nella ricerca",
                summary = "Usa questi filtri quando cerchi in CloudStream",
                checked = filterCount > 0 && MihonSections.searchFilters(source.id) == request.filters,
                accent = COLOR_MIHON,
                dimWhenOff = false,
            ) { enabled ->
                MihonSections.setSearchFilters(source, if (enabled) request.filters else MihonFilters.NONE)
                saveToast(if (enabled) "La ricerca userà questi filtri" else "Ricerca senza filtri")
            })
        }
    }

    private fun chipRow(chips: List<View>) = HorizontalScrollView(requireContext()).apply {
        isHorizontalScrollBarEnabled = false
        layoutParams = verticalParams(top = 10)
        addView(LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            chips.forEach { chip ->
                addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                })
            }
        })
    }

    private fun optionChip(label: String, selected: Boolean, accent: String = COLOR_MIHON, onClick: (TextView) -> Unit): TextView =
        chip(label, accent).apply {
            textSize = 13f
            maxLines = 1
            minHeight = dp(38)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            isClickable = true
            isFocusable = true
            styleChip(this, selected, accent)
            setOnClickListener { onClick(this) }
        }

    private fun styleChip(view: TextView, selected: Boolean, accent: String) {
        view.background = interactiveBackground(
            fill = tint(accent, if (selected) "40" else "0D"),
            accent = accent,
            radius = 999,
            strokeColor = if (selected) accent else tint(accent, "4D"),
        )
        view.setTextColor(Color.parseColor(if (selected) COLOR_TEXT else COLOR_MUTED))
        view.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        view.isSelected = selected
    }

    private fun languageOf(source: MihonLoadedSource): String = source.source.language.uppercase()

    private fun chooseSource() {
        val current = loaded ?: return
        singleChoice("Lingua", sources.map { it.label }, sources.indexOf(current)) { index ->
            if (sources[index].id != current.id) selectSource(sources[index])
        }
    }

    private fun singleChoice(title: String, labels: List<String>, selected: Int, onSelected: (Int) -> Unit) {
        val dialog = AlertDialog.Builder(requireContext())
            .setCustomTitle(dialogTitle(title))
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                dialog.dismiss()
                onSelected(index)
            }
            .setNegativeButton("Annulla", null)
            .create()
        applyDialogBackdrop(dialog)
        dialog.show()
    }

    // ---- Results ----

    private fun showMessage(message: String, retry: Boolean = false) {
        val container = footer ?: return
        container.removeAllViews()
        container.addView(bodyText(message, 14).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(28), dp(12), dp(16))
        })
        if (retry) container.addView(actionButton("Riprova", COLOR_MIHON) { loadPage(page + 1) })
    }

    private fun reload() {
        grid?.removeAllViews()
        shown.clear()
        page = 0
        loadPage(1)
    }

    private fun loadPage(number: Int) {
        val source = loaded ?: return
        val current = request
        loadJob?.cancel()
        showMessage("Caricamento…")
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatchingCancellable {
                StreamCenterVpnGuard.requireInternetAccess(sharedPref)
                val titles = if (current.section == SEARCH) {
                    MihonSections.search(source, current.query, current.filters, number)
                } else {
                    MihonSections.page(source, current.section, number)
                }
                StreamCenterMihon.shared.cards(source, titles.mangas) to titles.hasNextPage
            }
            val (cards, hasNext) = result.getOrElse { error ->
                showMessage(error.message?.takeIf(String::isNotBlank) ?: "Il sito non risponde", retry = true)
                return@launch
            }
            page = number
            appendCards(cards.filter { shown.add(it.url) })
            footer?.removeAllViews()
            when {
                shown.isEmpty() -> showMessage("Nessun titolo trovato: prova a cambiare testo o filtri")
                hasNext -> footer?.addView(actionButton("Mostra altri", COLOR_MIHON) { loadPage(page + 1) }.apply {
                    layoutParams = verticalParams(top = 16)
                })
            }
        }
    }

    private fun appendCards(cards: List<SearchResponse>) {
        val container = grid ?: return
        val columns = (resources.configuration.screenWidthDp / 130).coerceIn(3, 7)
        cards.chunked(columns).forEach { group ->
            container.addView(LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
                layoutParams = verticalParams(top = 14)
                repeat(columns) { index ->
                    val cell = group.getOrNull(index)?.let(::posterCell) ?: View(requireContext())
                    addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index > 0) marginStart = dp(10)
                    })
                }
            })
        }
    }

    private fun posterCell(card: SearchResponse): View {
        val poster = PosterFrame(requireContext()).apply {
            background = solid(COLOR_CARD, 10)
            clipToOutline = true
            addView(ImageView(requireContext()).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                card.posterUrl?.let { url -> runCatching { ImageLoader.run { loadImage(url, card.posterHeaders) } } }
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = interactiveBackground(COLOR_TRANSPARENT, COLOR_MIHON, 12, COLOR_TRANSPARENT)
            isClickable = true
            isFocusable = true
            contentDescription = card.name
            addView(poster)
            addView(titleText(card.name, 12, false).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(2), dp(6), dp(2), dp(2))
            })
            setOnClickListener { openSearchResult(card) }
        }
    }

    /** Cover with the usual proportions of a manga volume. */
    private class PosterFrame(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val height = MeasureSpec.getSize(widthMeasureSpec) * 143 / 100
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }

    // ---- Filters ----

    private fun showFilters() {
        val source = loaded ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    mihonCall { source.source.getFilterList() } to mihonCall { source.source.getFilterList() }.also { MihonFilters.apply(it, request.filters) }
                }
            }
            val (defaults, filters) = result.getOrElse { return@launch saveToast("Filtri non disponibili") }
            if (filters.isEmpty()) saveToast("Questa fonte non ha filtri") else showFilterDialog(source, defaults, filters)
        }
    }

    private fun showFilterDialog(source: MihonLoadedSource, initialDefaults: FilterList, initialFilters: FilterList) {
        var defaults = initialDefaults
        var filters = initialFilters
        val content = groupColumn().apply { setPadding(dp(20), dp(8), dp(20), dp(16)) }
        fun render() {
            content.removeAllViews()
            filters.forEach { content.addFilter(it) }
        }
        render()
        val dialog = AlertDialog.Builder(requireContext())
            .setCustomTitle(dialogTitle("Filtri"))
            .setView(scrollableDialogView(content))
            .setPositiveButton("Applica") { _, _ ->
                search(queryField?.text?.toString()?.trim().orEmpty(), MihonFilters.encode(filters, defaults))
            }
            .setNeutralButton("Azzera", null)
            .setNegativeButton("Annulla", null)
            .create()
        applyDialogBackdrop(dialog)
        dialog.show()
        // The list is asked again on purpose: many extensions have the genres ready only from the second time.
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                runCatchingCancellable {
                    withContext(Dispatchers.IO) { mihonCall { source.source.getFilterList() } to mihonCall { source.source.getFilterList() } }
                }.onSuccess { (freshDefaults, freshFilters) ->
                    defaults = freshDefaults
                    filters = freshFilters
                    render()
                }
            }
        }
    }

    private fun LinearLayout.addFilter(filter: Filter<*>) {
        when (filter) {
            is Filter.Header -> addView(bodyText(filter.name, 13).apply { setPadding(dp(4), dp(12), dp(4), 0) })
            is Filter.Separator -> addView(View(requireContext()).apply { setBackgroundColor(Color.parseColor(COLOR_STROKE)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(14) })
            is Filter.Select<*> -> addView(selectRow(filter))
            is Filter.Text -> {
                addView(filterLabel(filter.name))
                addView(input(filter.state).apply {
                    layoutParams = verticalParams(top = 6)
                    doAfterTextChanged { filter.state = it?.toString().orEmpty() }
                })
            }
            is Filter.CheckBox, is Filter.TriState -> addView(StreamCenterFlowLayout(requireContext(), dp(8)).apply {
                layoutParams = verticalParams(top = 10)
                addView(stateChip(filter) {})
            })
            is Filter.Sort -> addSort(filter)
            is Filter.Group<*> -> addGroup(filter)
        }
    }

    private fun filterLabel(name: String) = titleText(name, 14, true).apply { setPadding(dp(4), dp(16), dp(4), 0) }

    private fun selectRow(filter: Filter.Select<*>): View {
        val labels = MihonFilters.labels(filter)
        val value = bodyText(labels.getOrNull(filter.state).orEmpty(), 13)
        return settingsRow(
            title = filter.name,
            summaryView = value,
            accent = COLOR_MIHON,
            fillColor = COLOR_CARD_ALT,
            trailingViews = listOf(chevron(COLOR_MIHON)),
        ) {
            singleChoice(filter.name, labels, filter.state) { index ->
                filter.state = index
                value.text = labels[index]
            }
        }.view
    }

    /** One tap includes, on the filters that allow it a second one excludes. */
    private fun stateChip(filter: Filter<*>, onChanged: () -> Unit): TextView {
        fun refresh(view: TextView) {
            val excluded = filter is Filter.TriState && filter.isExcluded()
            val included = (filter is Filter.TriState && filter.isIncluded()) || (filter is Filter.CheckBox && filter.state)
            view.text = if (excluded) "Senza ${filter.name}" else filter.name
            styleChip(view, excluded || included, if (excluded) COLOR_DANGER else COLOR_MIHON)
        }
        return optionChip(filter.name, false) { view ->
            when (filter) {
                is Filter.CheckBox -> filter.state = !filter.state
                is Filter.TriState -> filter.state = (filter.state + 1) % 3
                else -> Unit
            }
            refresh(view)
            onChanged()
        }.also(::refresh)
    }

    private fun LinearLayout.addSort(filter: Filter.Sort) {
        addView(filterLabel(filter.name))
        val chips = StreamCenterFlowLayout(requireContext(), dp(8)).apply { layoutParams = verticalParams(top = 8) }
        fun render() {
            chips.removeAllViews()
            filter.values.forEachIndexed { index, label ->
                val selection = filter.state?.takeIf { it.index == index }
                val arrow = selection?.let { if (it.ascending) " ↑" else " ↓" }.orEmpty()
                chips.addView(optionChip(label + arrow, selection != null) {
                    filter.state = Filter.Sort.Selection(index, selection?.ascending?.not() ?: false)
                    render()
                    chips.getChildAt(index)?.requestFocus()
                })
            }
        }
        render()
        addView(chips)
    }

    private fun LinearLayout.addGroup(group: Filter.Group<*>) {
        val children = group.state.filterIsInstance<Filter<*>>()
        val onlyChips = children.all { it is Filter.CheckBox || it is Filter.TriState }
        fun active() = children.count { (it is Filter.CheckBox && it.state) || (it is Filter.TriState && !it.isIgnored()) }
        fun summary() = if (!onlyChips) "${children.size} opzioni" else active().let { count ->
            if (count == 0) "${children.size} opzioni" else if (count == 1) "1 scelta" else "$count scelte"
        }
        val status = bodyText(summary(), 13)
        val content: ViewGroup = if (onlyChips) {
            StreamCenterFlowLayout(requireContext(), dp(8)).apply {
                children.forEach { child -> addView(stateChip(child) { status.text = summary() }) }
            }
        } else {
            column().apply { children.forEach { addFilter(it) } }
        }
        content.layoutParams = verticalParams(top = 10)
        content.visibility = if (active() > 0 || children.size <= 8) View.VISIBLE else View.GONE
        addView(settingsRow(
            title = group.name,
            summaryView = status,
            accent = COLOR_MIHON,
            fillColor = COLOR_CARD_ALT,
            trailingViews = listOf(chevron(COLOR_MIHON)),
            logAction = false,
        ) { content.visibility = if (content.visibility == View.VISIBLE) View.GONE else View.VISIBLE }.view)
        addView(content)
    }

    // ---- Saving ----

    private fun showSaveDialog() {
        val source = loaded ?: return
        val current = request
        val suggested = MihonFilters.describe(current.filters).ifBlank { current.query }.take(40).trim().trimEnd(',')
        val name = input(suggested).apply { layoutParams = verticalParams(top = 4) }
        var inHome = true
        var inProvider = true
        val content = groupColumn().apply {
            setPadding(dp(20), dp(12), dp(20), dp(12))
            addView(bodyText("Nome della sezione", 13))
            addView(name)
            addView(switchRow("Home di StreamCenter", checked = true, accent = COLOR_MIHON, dimWhenOff = false) { inHome = it })
            addView(switchRow("Home di StreamCenter [Mihon]", checked = true, accent = COLOR_MIHON, dimWhenOff = false) { inProvider = it })
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setCustomTitle(dialogTitle("Salva come sezione"))
            .setView(content)
            .setPositiveButton("Salva") { _, _ ->
                val section = MihonSavedSection(
                    pkg = source.pkg,
                    sourceId = source.id,
                    sourceLabel = source.label,
                    name = name.text.toString().trim().ifBlank { suggested.ifBlank { "Filtri" } },
                    query = current.query,
                    filters = current.filters,
                    inProvider = inProvider,
                )
                MihonSections.save(section)
                if (inHome) {
                    StreamCenterHomeImports.add(sharedPref, listOf(MihonSections.homeImport(source, section.sectionKey, section.name)))
                }
                renderControls()
                saveToast("Sezione salvata")
            }
            .setNegativeButton("Annulla", null)
            .create()
        applyDialogBackdrop(dialog)
        dialog.show()
    }

    companion object {
        private const val ARG_PKG = "pkg"
        private const val ARG_SOURCE = "source"
        private const val ARG_SECTION = "section"
        private const val SEARCH = "search"
        private val lastSource = mutableMapOf<String, Long>()
        private val lastRequest = mutableMapOf<Long, Request>()

        /** [section] opens one of the saved sections; otherwise the last list seen, or the popular titles. */
        internal fun newInstance(pkg: String, sourceId: Long? = null, section: String? = null) = StreamCenterMihonBrowseFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_PKG, pkg)
                sourceId?.let { putString(ARG_SOURCE, it.toString()) }
                section?.let { putString(ARG_SECTION, it) }
            }
        }
    }
}
