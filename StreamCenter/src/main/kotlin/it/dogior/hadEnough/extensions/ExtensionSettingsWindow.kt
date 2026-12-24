package it.dogior.hadEnough.extensions

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import com.lagradost.cloudstream3.plugins.Plugin
import it.dogior.hadEnough.util.StreamCenterLogger
import java.util.Collections
import java.util.WeakHashMap

/** The windows of the app that are open now, from the oldest to the newest. */
internal object AppWindows {
    fun roots(): List<View> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return@runCatching WindowInspector.getGlobalWindowViews().toList()
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<*>
        views.toList().filterIsInstance<View>()
    }.getOrDefault(emptyList())

    inline fun openedBy(block: () -> Unit): List<View> {
        val before = roots()
        block()
        return roots().filter { root -> before.none { it === root } }
    }
}

/**
 * The settings window of an extension, opened through CloudStream's own [Plugin.openSettings] and kept
 * hidden: StreamCenter reads it with [ExtensionSettingsReader] and passes the taps on to it. This is the
 * only contact with the extension, so its updates do not need an update of StreamCenter.
 */
internal class ExtensionSettingsWindow private constructor(private val activity: Activity, private val root: ViewGroup) {
    val isOpen: Boolean get() = AppWindows.roots().any { it === root }

    private fun tabBar(): ViewGroup? = ExtensionSettingsReader.descendants(root)
        .filterIsInstance<HorizontalScrollView>().firstOrNull { tabsOf(it).size > 1 }

    private fun tabsOf(bar: ViewGroup): List<Pair<String, View>> = ExtensionSettingsReader.descendants(bar)
        .filter(View::hasOnClickListeners)
        .mapNotNull { tab ->
            val name = ExtensionSettingsReader.label(tab)
                ?: ExtensionSettingsReader.descendants(tab).firstNotNullOfOrNull(ExtensionSettingsReader::label)
            name?.let { it to tab }
        }.toList()

    /** Names of the sections, empty when the extension has a single page. */
    fun sections(): List<String> = tabBar()?.let(::tabsOf).orEmpty().map { it.first }.distinct()

    fun openSection(name: String): Boolean {
        val tab = tabBar()?.let(::tabsOf)?.firstOrNull { it.first == name }?.second ?: return false
        tab.performClick()
        return true
    }

    fun read(): List<ExtensionSettingsItem> {
        val bar = tabBar()
        val page = ExtensionSettingsReader.descendants(root).firstOrNull { view ->
            (view is ScrollView || view is NestedScrollView) && bar?.let { isInside(it, view) } != true
        }
        return ExtensionSettingsReader.read(page ?: root, skip = bar)
    }

    private fun isInside(view: View, ancestor: View): Boolean =
        generateSequence(view.parent) { it.parent }.any { it === ancestor }

    /** An extension may show its window again on its own, for example when the app comes back to the front. */
    fun keepHidden() {
        if (root.visibility != View.GONE) root.visibility = View.GONE
    }

    fun close() {
        if (!isOpen) return
        val fragment = runCatching { ownerFragment() }.getOrNull()
        runCatching {
            if (fragment != null) fragment.dismissAllowingStateLoss()
            else activity.windowManager.removeViewImmediate(root)
        }
    }

    private fun ownerFragment(): DialogFragment? = (activity as? FragmentActivity)?.supportFragmentManager?.fragments
        ?.filterIsInstance<DialogFragment>()?.firstOrNull { it.dialog?.window?.peekDecorView() === root }

    private fun hide() {
        root.visibility = View.GONE
        // The extension moves the focus while it draws itself, and a focused tab would change section.
        root.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        runCatching {
            val params = root.layoutParams as WindowManager.LayoutParams
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            activity.windowManager.updateViewLayout(root, params)
        }
    }

    companion object {
        /** Extensions whose settings do not open in a window: asking again would only pop them up on screen. */
        private val unreadable: MutableSet<Plugin> = Collections.newSetFromMap(WeakHashMap())

        /** Shows the settings as the extension draws them. */
        fun show(plugin: Plugin, activity: Activity): List<View> {
            val before = AppWindows.roots()
            fun opened() = AppWindows.roots().filter { root -> before.none { it === root } }
            plugin.openSettings?.invoke(activity)
            opened().takeIf { it.isNotEmpty() }?.let { return it }
            // Settings made with a fragment appear only after its transaction.
            (activity as? FragmentActivity)?.supportFragmentManager?.let { manager ->
                if (!manager.isStateSaved) runCatching { manager.executePendingTransactions() }
            }
            return opened()
        }

        /** Null when the extension has no settings, or does not show them in a window that can be read. */
        fun open(plugin: Plugin, activity: Activity): ExtensionSettingsWindow? = runCatching {
            if (plugin.openSettings == null || plugin in unreadable) return null
            val root = show(plugin, activity).lastOrNull() as? ViewGroup
            if (root == null) unreadable += plugin
            root?.let { ExtensionSettingsWindow(activity, it).apply { hide() } }
        }.onFailure { error ->
            StreamCenterLogger.logMenuError(
                action = "Lettura delle impostazioni di un'estensione non riuscita",
                throwable = error,
                metadata = mapOf("estensione" to plugin.javaClass.name),
            )
        }.getOrNull()
    }
}
