package it.dogior.hadEnough.settings

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import it.dogior.hadEnough.mihon.MihonCatalog
import it.dogior.hadEnough.mihon.MihonCatalogEntry
import it.dogior.hadEnough.mihon.MihonExtensions
import it.dogior.hadEnough.mihon.MihonRepoClient
import it.dogior.hadEnough.mihon.MihonSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The extensions of one Mihon catalog, modelled on the Keiyoushi website: search by name, id or
 * address, any set of languages, content kind, order, and the list grouped by language.
 */
class StreamCenterMihonCatalogFragment : StreamCenterBaseSettingsFragment() {

    private val repoUrl: String get() = arguments?.getString(ARG_REPO_URL).orEmpty()

    override val screenTitle: String
        get() = MihonSettings.repos().firstOrNull { it.indexUrl == repoUrl }?.name ?: "Catalogo Mihon"

    override val screenAccent: String get() = COLOR_MIHON

    private var catalog: MihonCatalog? = null
    private var languages: Set<String> = MihonSettings.catalogLanguages()
    private var content: Int = MihonSettings.catalogContent()
    private var descending = false
    private var onlyInstalled = false
    private var query = ""
    private var limit = PAGE_SIZE
    private var installingPkg: String? = null

    private var languageRow: LinearLayout? = null
    private var optionRow: LinearLayout? = null
    private var listContainer: LinearLayout? = null
    private var countView: TextView? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = rootContainer().apply {
            setPadding(paddingLeft, 0, paddingRight, paddingBottom)
            minimumHeight = standardSubmenuMinimumHeight()
        }
        root.addView(input("").apply {
            hint = "Cerca per nome, ID o indirizzo"
            inputType = InputType.TYPE_CLASS_TEXT
            layoutParams = verticalParams(top = 4)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty().trim().lowercase(Locale.ROOT)
                    limit = PAGE_SIZE
                    renderList()
                }
            })
        })
        languageRow = chipRow().also { root.addView(scrollable(it)) }
        optionRow = chipRow().also { root.addView(scrollable(it)) }
        countView = counterText("", 12).apply {
            layoutParams = verticalParams(top = 12)
            setPadding(dp(4), 0, dp(4), 0)
        }.also(root::addView)
        listContainer = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }.also(root::addView)

        renderChips()
        catalog = MihonRepoClient.cached(repoUrl)
        if (catalog == null) load() else renderList()
        return scroll(root, fixedSubmenuHeight = true)
    }

    override fun onDestroyView() {
        languageRow = null
        optionRow = null
        listContainer = null
        countView = null
        super.onDestroyView()
    }

    private fun load() {
        countView?.text = "Caricamento del catalogo…"
        val repo = MihonSettings.repos().firstOrNull { it.indexUrl == repoUrl }
        CoroutineScope(Dispatchers.IO).launch {
            val result = runCatching { MihonRepoClient.fetch(repoUrl, repo) }
            withContext(Dispatchers.Main) {
                if (!isAdded) return@withContext
                result.onSuccess {
                    catalog = it
                    renderChips()
                    renderList()
                }.onFailure { countView?.text = it.message ?: "Impossibile leggere il catalogo" }
            }
        }
    }

    // ---- Filters ----

    private fun chipRow() = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun scrollable(row: LinearLayout) = HorizontalScrollView(requireContext()).apply {
        isHorizontalScrollBarEnabled = false
        layoutParams = verticalParams(top = 10)
        addView(row)
    }

    private fun filterChip(label: String, selected: Boolean, onClick: () -> Unit): TextView =
        chip(label, COLOR_MIHON).apply {
            textSize = 13f
            maxLines = 1
            setPadding(dp(14), dp(7), dp(14), dp(7))
            isClickable = true
            isFocusable = true
            background = if (selected) {
                outlined(COLOR_MIHON, tint(COLOR_MIHON, "40"), 999)
            } else {
                outlined(tint(COLOR_MIHON, "4D"), tint(COLOR_MIHON, "0D"), 999)
            }
            setTextColor(Color.parseColor(if (selected) COLOR_TEXT else COLOR_MUTED))
            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(8) }
            setOnClickListener { onClick() }
        }

    private fun renderChips() {
        languageRow?.apply {
            removeAllViews()
            addView(filterChip("Tutte le lingue", languages.isEmpty()) { setLanguages(emptySet()) })
            QUICK_LANGUAGES.forEach { code ->
                addView(filterChip(languageName(code), code in languages) {
                    setLanguages(if (code in languages) languages - code else languages + code)
                })
            }
            val others = languages - QUICK_LANGUAGES.toSet()
            addView(filterChip(if (others.isEmpty()) "Altre lingue…" else "Altre lingue (${others.size})", others.isNotEmpty()) {
                showLanguagePicker()
            })
        }
        optionRow?.apply {
            removeAllViews()
            val contents = listOfNotNull(
                -1 to "Tutti",
                MihonSettings.CONTENT_SAFE to "Sicuri",
                MihonSettings.CONTENT_MIXED to "Misti",
                (MihonSettings.CONTENT_NSFW to "+18").takeIf { MihonSettings.allowAdult() },
            )
            contents.forEach { (value, label) ->
                addView(filterChip(label, content == value) {
                    content = value
                    MihonSettings.setCatalogContent(value)
                    limit = PAGE_SIZE
                    renderChips()
                    renderList()
                })
            }
            addView(filterChip(if (descending) "Z → A" else "A → Z", false) {
                descending = !descending
                renderChips()
                renderList()
            })
            addView(filterChip("Installate", onlyInstalled) {
                onlyInstalled = !onlyInstalled
                limit = PAGE_SIZE
                renderChips()
                renderList()
            })
        }
    }

    private fun setLanguages(value: Set<String>) {
        languages = value
        MihonSettings.setCatalogLanguages(value)
        limit = PAGE_SIZE
        renderChips()
        renderList()
    }

    private fun showLanguagePicker() {
        val current = catalog ?: return saveToast("Catalogo non ancora caricato")
        val counts = current.extensions.flatMap { it.languages.map { language -> language.lowercase(Locale.ROOT) } }
            .groupingBy { it }.eachCount()
        val codes = counts.keys.sortedWith(
            compareBy<String> { if (it in QUICK_LANGUAGES) QUICK_LANGUAGES.indexOf(it) else QUICK_LANGUAGES.size }
                .thenBy { languageName(it).lowercase() },
        )
        val checked = BooleanArray(codes.size) { codes[it] in languages }
        val dialog = AlertDialog.Builder(requireContext())
            .setCustomTitle(dialogTitle("Lingue"))
            .setMultiChoiceItems(codes.map { "${languageName(it)} (${counts[it]})" }.toTypedArray(), checked) { _, index, isChecked ->
                checked[index] = isChecked
            }
            .setPositiveButton("Applica") { _, _ -> setLanguages(codes.filterIndexed { i, _ -> checked[i] }.toSet()) }
            .setNeutralButton("Tutte") { _, _ -> setLanguages(emptySet()) }
            .setNegativeButton("Annulla", null)
            .create()
        applyDialogBackdrop(dialog)
        dialog.show()
    }

    // ---- List ----

    private fun matches(entry: MihonCatalogEntry, installed: Map<String, Long>): Boolean {
        if (!MihonSettings.allowAdult() && entry.contentWarning == MihonSettings.CONTENT_NSFW) return false
        if (content != -1 && entry.contentWarning != content) return false
        if (onlyInstalled && entry.pkg !in installed) return false
        if (languages.isNotEmpty() && entry.languages.none { it.lowercase(Locale.ROOT) in languages }) return false
        if (query.isEmpty()) return true
        return entry.name.lowercase(Locale.ROOT).contains(query) ||
            entry.shortId.lowercase(Locale.ROOT).contains(query) ||
            entry.homeUrls.any { it.lowercase(Locale.ROOT).contains(query) }
    }

    private fun renderList() {
        val container = listContainer ?: return
        val current = catalog ?: return
        container.removeAllViews()
        val installed = MihonSettings.installed().associate { it.pkg to it.versionCode }
        val byName = compareBy<MihonCatalogEntry> { it.name.lowercase(Locale.ROOT) }
        val found = current.extensions.filter { matches(it, installed) }
            .sortedWith(if (descending) byName.reversed() else byName)
        val sources = found.sumOf { it.sourceCount }
        countView?.text = if (found.isEmpty()) "Nessuna estensione trovata" else "$sources fonti · ${found.size} estensioni"
        if (found.isEmpty()) {
            container.addView(emptyStateCard("Prova a cambiare lingue o filtri", COLOR_MIHON))
            return
        }
        // Grouped by language like the Keiyoushi site; multi-language extensions first, then by name.
        val groups = found.groupBy { it.group }.toList().sortedWith(
            compareBy<Pair<String, List<MihonCatalogEntry>>> { if (it.first in MULTI_LANGUAGE) 0 else 1 }
                .thenBy { languageName(it.first).lowercase() },
        )
        var shown = 0
        for ((group, entries) in groups) {
            if (shown >= limit) break
            container.addView(sectionHeading("${languageName(group)} · ${entries.size}", COLOR_MIHON))
            entries.take(limit - shown).forEach { container.addView(entryRow(it, installed[it.pkg])) }
            shown += minOf(entries.size, limit - shown)
        }
        if (found.size > shown) {
            container.addView(LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = verticalParams(top = 12)
                addView(actionButton("Mostra altre ${minOf(PAGE_SIZE, found.size - shown)}", COLOR_MIHON) {
                    limit += PAGE_SIZE
                    renderList()
                })
            })
        }
    }

    private fun entryRow(entry: MihonCatalogEntry, installedVersion: Long?): View {
        val state = when {
            installingPkg == entry.pkg -> "Installo…" to COLOR_MIHON
            !entry.isSupported -> "Non compatibile" to COLOR_MUTED
            installedVersion == null -> "Installa" to COLOR_MIHON
            installedVersion < entry.versionCode -> "Aggiorna" to COLOR_MIHON
            else -> "Installata" to COLOR_SUCCESS
        }
        val contentLabel = when (entry.contentWarning) {
            MihonSettings.CONTENT_NSFW -> "+18"
            MihonSettings.CONTENT_MIXED -> "Misto"
            else -> null
        }
        val summary = listOfNotNull(entry.shortId, contentLabel, "v${entry.versionName}").joinToString(" · ")
        return settingsRow(
            title = entry.name,
            summary = summary,
            leadingView = siteIconBadge(
                fallback = "\uD83D\uDCD6",
                accent = COLOR_MIHON,
                contentDescription = "Icona di ${entry.name}",
                iconUrl = entry.iconUrl,
            ),
            accent = COLOR_MIHON,
            trailingViews = listOf(chip(state.first, state.second).apply { maxLines = 1 }),
            enabledAppearance = entry.isSupported,
            logAction = false,
        ) { onEntryClicked(entry, installedVersion) }.view
    }

    private fun onEntryClicked(entry: MihonCatalogEntry, installedVersion: Long?) {
        when {
            installingPkg != null -> saveToast("Attendi la fine dell'installazione")
            !entry.isSupported -> saveToast("Fatta per un'altra versione di Mihon (lib ${entry.libVersion ?: "?"})")
            installedVersion != null && installedVersion >= entry.versionCode -> saveToast("${entry.name} è già installata")
            else -> install(entry)
        }
    }

    private fun install(entry: MihonCatalogEntry) {
        val repo = MihonSettings.repos().firstOrNull { it.indexUrl == entry.repoUrl } ?: catalog?.repo ?: return
        installingPkg = entry.pkg
        renderList()
        CoroutineScope(Dispatchers.IO).launch {
            val result = runCatching {
                MihonExtensions.install(entry, repo).also { MihonExtensions.sourcesOf(it) }
            }
            withContext(Dispatchers.Main) {
                installingPkg = null
                if (!isAdded) return@withContext
                result.onSuccess { installed ->
                    val error = MihonExtensions.loadError(installed.pkg)
                    saveToast(if (error == null) "${installed.name} installata" else "${installed.name} installata, ma non si avvia")
                }.onFailure { saveToast(it.message ?: "Installazione non riuscita") }
                renderList()
            }
        }
    }

    companion object {
        private const val ARG_REPO_URL = "repoUrl"
        private const val PAGE_SIZE = 40
        private val QUICK_LANGUAGES = listOf("it", "en")
        private val MULTI_LANGUAGE = setOf("all", "mul", "multi")

        /** Language name in Italian ("it" -> "Italiano", "pt-BR" -> "Portoghese (Brasile)"). */
        private fun languageName(code: String): String = when (code.lowercase(Locale.ROOT)) {
            in MULTI_LANGUAGE -> "Multilingua"
            "other", "und", "" -> "Altro"
            else -> Locale.forLanguageTag(code).getDisplayName(Locale.ITALIAN)
                .takeIf { it.isNotBlank() && !it.equals(code, ignoreCase = true) }
                ?.replaceFirstChar { it.titlecase(Locale.ITALIAN) }
                ?: code.uppercase(Locale.ROOT)
        }

        fun newInstance(repoUrl: String) = StreamCenterMihonCatalogFragment().apply {
            arguments = Bundle().apply { putString(ARG_REPO_URL, repoUrl) }
        }
    }
}
