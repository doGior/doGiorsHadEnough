package it.dogior.hadEnough.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import it.dogior.hadEnough.catalog.StreamCenterHomeImports
import it.dogior.hadEnough.mihon.MihonCatalogEntry
import it.dogior.hadEnough.mihon.MihonExtensions
import it.dogior.hadEnough.mihon.MihonInstalledExtension
import it.dogior.hadEnough.mihon.MihonRepo
import it.dogior.hadEnough.mihon.MihonRepoClient
import it.dogior.hadEnough.mihon.MihonSavedSection
import it.dogior.hadEnough.mihon.MihonSections
import it.dogior.hadEnough.mihon.MihonSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Mihon catalogs and extensions: add catalogs, browse them, install and manage extensions. */
class StreamCenterMihonSettingsFragment : StreamCenterBaseSettingsFragment() {
    override val screenTitle: String = "Mihon"

    private var content: LinearLayout? = null
    private var busy = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val root = rootContainer().apply {
            setPadding(paddingLeft, 0, paddingRight, paddingBottom)
            minimumHeight = standardSubmenuMinimumHeight()
        }
        content = root
        render()
        return scroll(root, fixedSubmenuHeight = true)
    }

    override fun onResume() {
        super.onResume()
        // Back from a catalog: show newly installed extensions.
        render()
    }

    override fun onDestroyView() {
        content = null
        super.onDestroyView()
    }

    private fun render() {
        val root = content ?: return
        root.removeAllViews()

        root.addView(sectionHeading("Cataloghi", COLOR_MIHON, topMargin = 0))
        val repos = MihonSettings.repos()
        if (repos.isEmpty()) root.addView(emptyStateCard("Nessun catalogo", COLOR_MIHON))
        repos.forEach { root.addView(repoRow(it)) }
        root.addView(LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = verticalParams(top = 8)
            addView(actionButton("Aggiungi catalogo", COLOR_MIHON) { showAddRepoDialog() })
        })

        root.addView(sectionHeading("Estensioni installate", COLOR_MIHON))
        val installed = MihonSettings.installed()
        if (installed.isEmpty()) root.addView(emptyStateCard("Nessuna estensione", COLOR_MIHON))
        installed.sortedBy { it.name.lowercase() }.forEach { root.addView(installedRow(it)) }

        if (installed.isNotEmpty()) {
            root.addView(bodyText("Tocca un'estensione per sfogliarla e usare i filtri", 12).apply { setPadding(dp(6), dp(8), dp(6), 0) })
        }

        val saved = MihonSections.saved()
        if (saved.isNotEmpty()) {
            root.addView(sectionHeading("Sezioni con filtri", COLOR_MIHON))
            saved.forEach { root.addView(savedSectionRow(it)) }
        }

        root.addView(sectionHeading("Opzioni", COLOR_MIHON))
        root.addView(switchRow(
            title = "Contenuti per adulti",
            summary = "Mostra le estensioni +18",
            checked = MihonSettings.allowAdult(),
            defaultChecked = false,
            accent = COLOR_MIHON,
        ) { enabled ->
            MihonSettings.setAllowAdult(enabled)
            saveToast(if (enabled) "Estensioni +18 visibili" else "Estensioni +18 nascoste")
        })
        root.addView(bodyText(
            "Le fonti delle estensioni attive si trovano nel provider \"StreamCenter [Mihon]\" di CloudStream: " +
                "home, ricerca e capitoli si aprono nel Player Manga. " +
                "Per averle nella Home principale vai in Home › Ordine delle sezioni.",
            12,
        ).apply { setPadding(dp(6), dp(12), dp(6), dp(4)) })
    }

    private fun repoRow(repo: MihonRepo): View {
        val count = MihonRepoClient.cached(repo.indexUrl)?.extensions?.size
        val summary = listOfNotNull(
            runCatching { java.net.URI(repo.indexUrl).host }.getOrNull(),
            count?.let { "$it estensioni" },
        ).joinToString(" · ")
        lateinit var overflow: TextView
        overflow = overflowButton("Altre azioni per ${repo.name}") {
            listOf(
                OverflowAction("Sfoglia estensioni") { browse(repo) },
                OverflowAction("Copia link") {
                    (requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                        ?.setPrimaryClip(ClipData.newPlainText("Catalogo Mihon", repo.indexUrl))
                    saveToast("Link copiato")
                },
                OverflowAction("Rimuovi") { confirmRepoRemoval(repo) },
            )
        }
        return settingsRow(
            title = repo.name,
            summary = summary,
            icon = "\uD83D\uDCDA",
            accent = COLOR_MIHON,
            trailingViews = listOf(overflow),
            touchTarget = overflow,
        ) { browse(repo) }.view
    }

    private fun installedRow(extension: MihonInstalledExtension): View {
        val enabled = MihonSettings.isEnabled(extension.pkg)
        val update = MihonRepoClient.cached(extension.repoUrl)?.extensions
            ?.firstOrNull { it.pkg == extension.pkg && it.versionCode > extension.versionCode && it.isSupported }
        val error = MihonExtensions.loadError(extension.pkg)
        val summary = listOfNotNull(
            "v${extension.versionName}",
            extension.languages.take(4).joinToString(", ") { it.uppercase() }.takeIf { it.isNotBlank() },
            "+18".takeIf { extension.contentWarning == MihonSettings.CONTENT_NSFW },
            update?.let { "aggiornamento v${it.versionName}" },
            error?.let { "errore: $it" },
        ).joinToString(" · ")
        lateinit var views: SettingsRowViews
        lateinit var overflow: TextView
        val toggle = styledSwitch(enabled, COLOR_MIHON, defaultChecked = true, resetTitle = extension.name) { isEnabled ->
            animateRowEnabledAppearance(views.view, isEnabled)
            MihonSettings.setEnabled(extension.pkg, isEnabled)
            saveToast(if (isEnabled) "Estensione attivata" else "Estensione disattivata")
        }.apply { contentDescription = "Attiva o disattiva ${extension.name}" }
        overflow = overflowButton("Altre azioni per ${extension.name}") {
            listOfNotNull(
                OverflowAction("Sfoglia e filtra") { browse(extension) },
                update?.let { entry -> OverflowAction("Aggiorna a v${entry.versionName}") { install(entry) } },
                OverflowAction("Rimuovi") { confirmUninstall(extension) },
            )
        }
        views = settingsRow(
            title = extension.name,
            summary = summary,
            leadingView = siteIconBadge(
                fallback = "\uD83D\uDCD6",
                accent = COLOR_MIHON,
                contentDescription = "Icona di ${extension.name}",
                iconUrl = extension.iconUrl,
            ),
            accent = COLOR_MIHON,
            trailingViews = listOf(toggle, overflow),
            touchTarget = overflow,
            enabledAppearance = enabled,
        ) { browse(extension) }
        return views.view
    }

    private fun savedSectionRow(section: MihonSavedSection): View {
        val home = StreamCenterHomeImports.read(sharedPref)
            .firstOrNull { it.kind == StreamCenterHomeImports.MIHON && it.sectionKey == section.sectionKey }
        val overflow = overflowButton("Altre azioni per ${section.name}") {
            listOf(
                if (home == null) OverflowAction("Aggiungi alla Home di StreamCenter") { addToHome(section) }
                else OverflowAction("Togli dalla Home di StreamCenter") {
                    StreamCenterHomeImports.remove(sharedPref, home.key)
                    render()
                    saveToast("Sezione tolta dalla Home")
                },
                OverflowAction(if (section.inProvider) "Togli da StreamCenter [Mihon]" else "Aggiungi a StreamCenter [Mihon]") {
                    MihonSections.save(section.copy(inProvider = !section.inProvider))
                    render()
                },
                OverflowAction("Elimina") {
                    MihonSections.remove(section)
                    render()
                    saveToast("Sezione eliminata")
                },
            )
        }
        return settingsRow(
            title = section.name,
            summary = listOf(section.sourceLabel, section.description).filter(String::isNotBlank).joinToString(": "),
            icon = "\uD83D\uDD16",
            accent = COLOR_MIHON,
            trailingViews = listOf(overflow),
            touchTarget = overflow,
        ) {
            if (MihonExtensions.isUsable(section.pkg)) {
                openScreen(
                    StreamCenterMihonBrowseFragment.newInstance(section.pkg, section.sourceId, section.sectionKey),
                    "StreamCenterMihonBrowse",
                )
            } else saveToast("Attiva prima l'estensione")
        }.apply { summary?.apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END } }.view
    }

    private fun addToHome(section: MihonSavedSection) {
        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { MihonExtensions.findSource(section.sourceId, section.pkg) }
                ?: return@launch saveToast("Attiva prima l'estensione")
            StreamCenterHomeImports.add(sharedPref, listOf(MihonSections.homeImport(loaded, section.sectionKey, section.name)))
            render()
            saveToast("Sezione aggiunta alla Home")
        }
    }

    private fun browse(extension: MihonInstalledExtension) {
        if (MihonExtensions.isUsable(extension.pkg)) {
            openScreen(StreamCenterMihonBrowseFragment.newInstance(extension.pkg), "StreamCenterMihonBrowse")
        } else saveToast(if (MihonSettings.isEnabled(extension.pkg)) "Estensione nascosta dalle opzioni" else "Attiva prima l'estensione")
    }

    private fun showAddRepoDialog() {
        if (busy) return
        val ctx = context ?: return
        val input = input("").apply {
            hint = "https://…/index.json"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            filters = arrayOf(InputFilter.LengthFilter(500))
            layoutParams = verticalParams()
        }
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(ctx)
            .setCustomTitle(dialogTitle("Aggiungi catalogo Mihon"))
            .setView(container)
            .setPositiveButton("Aggiungi", null)
            .setNegativeButton("Chiudi", null)
            .create()
        applyDialogBackdrop(dialog)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val url = input.text?.toString().orEmpty().trim()
            if (url.isBlank()) {
                input.error = "Inserisci il link del catalogo"
                return@setOnClickListener
            }
            busy = true
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
            CoroutineScope(Dispatchers.IO).launch {
                val result = runCatching { MihonRepoClient.fetch(url) }
                withContext(Dispatchers.Main) {
                    busy = false
                    if (!isAdded) return@withContext
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = true
                    val catalog = result.getOrElse {
                        input.error = it.message ?: "Impossibile leggere il catalogo"
                        return@withContext
                    }
                    MihonSettings.saveRepo(catalog.repo)
                    dialog.dismiss()
                    render()
                    saveToast("Catalogo aggiunto: ${catalog.extensions.size} estensioni")
                    browse(catalog.repo)
                }
            }
        }
    }

    private fun confirmRepoRemoval(repo: MihonRepo) {
        val dialog = AlertDialog.Builder(requireContext())
            .setCustomTitle(dialogTitle("Rimuovi catalogo"))
            .setMessage("${repo.name} non sarà più tra i cataloghi. Le estensioni già installate restano.")
            .setPositiveButton("Rimuovi") { _, _ ->
                MihonSettings.removeRepo(repo.indexUrl)
                render()
                saveToast("Catalogo rimosso")
            }
            .setNegativeButton("Annulla", null)
            .create()
        showCompactActionDialog(dialog)
    }

    private fun confirmUninstall(extension: MihonInstalledExtension) {
        val dialog = AlertDialog.Builder(requireContext())
            .setCustomTitle(dialogTitle("Rimuovi estensione"))
            .setMessage(
                "Vuoi rimuovere ${extension.name} da StreamCenter?" +
                    if (MihonSections.countOf(extension.pkg) > 0) " Saranno eliminate anche le sue sezioni nella Home." else "",
            )
            .setPositiveButton("Rimuovi") { _, _ ->
                MihonExtensions.uninstall(extension.pkg)
                render()
                saveToast("Estensione rimossa")
            }
            .setNegativeButton("Annulla", null)
            .create()
        showCompactActionDialog(dialog)
    }

    private fun browse(repo: MihonRepo) {
        openScreen(StreamCenterMihonCatalogFragment.newInstance(repo.indexUrl), "StreamCenterMihonCatalog")
    }

    private fun install(entry: MihonCatalogEntry) {
        if (busy) return
        val repo = MihonSettings.repos().firstOrNull { it.indexUrl == entry.repoUrl }
            ?: MihonRepoClient.cached(entry.repoUrl)?.repo
            ?: return saveToast("Catalogo non trovato")
        busy = true
        saveToast("Installazione di ${entry.name}…")
        CoroutineScope(Dispatchers.IO).launch {
            val result = runCatching {
                MihonExtensions.install(entry, repo).also { installed ->
                    // Load it now, so a broken extension shows its error right away.
                    MihonExtensions.sourcesOf(installed)
                }
            }
            withContext(Dispatchers.Main) {
                busy = false
                if (!isAdded) return@withContext
                result.onSuccess { installed ->
                    val error = MihonExtensions.loadError(installed.pkg)
                    saveToast(if (error == null) "${installed.name} installata" else "${installed.name} installata, ma non si avvia")
                }.onFailure { saveToast(it.message ?: "Installazione non riuscita") }
                render()
            }
        }
    }
}
