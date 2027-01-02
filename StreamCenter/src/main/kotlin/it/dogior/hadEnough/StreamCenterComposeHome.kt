package it.dogior.hadEnough

import android.content.Context
import android.content.ContextWrapper
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelStore
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import it.dogior.hadEnough.util.DataClassCopy
import it.dogior.hadEnough.util.Reflect
import it.dogior.hadEnough.util.StreamCenterLogger
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlin.random.nextULong
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal fun Context.findAppCompatActivity(): AppCompatActivity? {
    var current: Context? = this
    while (current != null) {
        if (current is AppCompatActivity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return CommonActivity.activity as? AppCompatActivity
}

internal class StreamCenterComposeHome private constructor(private val viewModel: Any, private val apiName: String) {
    enum class Fill { DONE, NOT_READY, GONE }

    private fun state(): Any? = Reflect.call(viewModel, "getState")?.let { Reflect.call(it, "getValue") }

    private fun isShowingApi(state: Any) = Reflect.call(state, "getActiveApi") == apiName

    fun requestedRows(): Set<String>? =
        (runCatching { state()?.let { Reflect.call(it, "getRowsRequested") } }.getOrNull() as? Set<*>)
            ?.filterIsInstance<String>()?.toSet()?.takeIf { it.isNotEmpty() }

    fun isSameAs(other: StreamCenterComposeHome?) = other != null && other.viewModel === viewModel

    fun fillRow(title: String, lists: List<HomePageList>, hasNext: Boolean): Fill {
        val loaded = lists.map { list -> list to list.list.map(::immutableCard) }
        var result = Fill.GONE
        updateState { state ->
            result = Fill.GONE
            if (!isShowingApi(state)) return@updateState state
            if (Reflect.call(state, "isLoading") == true) {
                result = Fill.NOT_READY
                return@updateState state
            }
            val rows = Reflect.require(state, "getRows")
            val known = Reflect.require(rows, "getData") as Map<*, *>
            val waiting = known[title] ?: return@updateState state
            if ((Reflect.require(waiting, "getItems") as Collection<*>).isNotEmpty()) return@updateState state
            val updated = LinkedHashMap<Any?, Any?>(known)
            updated.remove(title)
            loaded.forEach { (list, cards) ->
                var row: Any = waiting
                row = DataClassCopy.with(row, "getName", list.name)
                row = DataClassCopy.with(row, "getItems", persistentList(cards))
                row = DataClassCopy.with(row, "getHasNext", hasNext)
                row = DataClassCopy.with(row, "isHorizontalImages", list.isHorizontalImages)
                updated[list.name] = row
            }
            result = Fill.DONE
            val filled = DataClassCopy.with(state, "getRows", withData(rows, updated))
            runCatching { extendHero(filled, loaded.flatMap { it.second }) }.getOrDefault(filled)
        }
        return result
    }

    fun applyScores(scoreOf: (String) -> Score?) = updateState { state ->
        if (!isShowingApi(state)) return@updateState state
        val rows = Reflect.require(state, "getRows")
        var changed = false
        val updated = (Reflect.require(rows, "getData") as Map<*, *>).mapValues { (_, row) ->
            val items = Reflect.require(row!!, "getItems") as Collection<*>
            val scored = items.map { withScore(it!!, scoreOf) }
            if (items.withIndex().all { (index, item) -> scored[index] === item }) row
            else DataClassCopy.with(row, "getItems", persistentList(scored)).also { changed = true }
        }
        if (changed) DataClassCopy.with(state, "getRows", withData(rows, updated)) else state
    }

    private fun withScore(card: Any, scoreOf: (String) -> Score?): Any {
        if (Reflect.call(card, "getScore") != null || Reflect.call(card, "getApiName") != apiName) return card
        val score = scoreOf(Reflect.require(card, "getUrl") as String) ?: return card
        return DataClassCopy.with(card, "getScore", score)
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun extendHero(state: Any, cards: List<Any>): Any {
        val hero = Reflect.require(state, "getHero")
        val known = Reflect.require(hero, "getData") as Map<*, *>
        val urls = known.values.mapTo(HashSet()) { Reflect.require(Reflect.require(it!!, "getResponse"), "getUrl") }
        val last = known.keys.maxOfOrNull { ByteBuffer.wrap((it as Uuid).toByteArray()).getLong().toULong() } ?: 0uL
        val room = (ULong.MAX_VALUE - last) / 2u
        val added = cards.filter { urls.add(Reflect.require(it, "getUrl")) }
        if (added.isEmpty() || room < added.size.toULong()) return state
        val updated = LinkedHashMap<Any?, Any?>(known)
        added.forEach { card ->
            val bytes = ByteBuffer.allocate(16)
                .putLong((last + 1u + Random.nextULong(room)).toLong()).putLong(Random.nextLong()).array()
            val uuid = Uuid.fromByteArray(bytes)
            updated[uuid] = newHero(card, uuid)
        }
        return DataClassCopy.with(state, "getHero", withData(hero, updated))
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun newHero(card: Any, uuid: Uuid): Any {
        val constructor = heroConstructor ?: error("ImmutableHero non disponibile")
        val hero = constructor.newInstance(
            *constructor.parameterTypes.map { type ->
                when {
                    type == Boolean::class.javaPrimitiveType -> false
                    type.isInstance(card) -> card
                    type.isInstance(uuid) -> uuid
                    else -> null
                }
            }.toTypedArray(),
        )
        return DataClassCopy.with(hero, "isLoading", true)
    }

    private fun withData(searchable: Any, data: Map<*, *>): Any {
        val setTo = searchable.javaClass.methods.first { it.name == "setTo" && it.parameterTypes.size == 3 }
        return setTo.invoke(
            searchable,
            toPersistentMap.invoke(null, data),
            Reflect.call(searchable, "getSortedBy"),
            Reflect.call(searchable, "getFilteredBy"),
        )!!
    }

    private fun updateState(reducer: (Any) -> Any) {
        val guarded: (Any) -> Any = { state ->
            runCatching { reducer(state) }.getOrElse { error ->
                reportOnce(error)
                state
            }
        }
        runCatching {
            viewModel.javaClass.methods.first { it.name == "updateState" && it.parameterTypes.size == 1 }
                .invoke(viewModel, guarded)
        }.onFailure(::reportOnce)
    }

    companion object {
        private const val VIEW_MODEL = "com.lagradost.cloudstream4.viewmodels.HomeViewModel"
        private const val HERO = "com.lagradost.cloudstream4.viewmodels.ImmutableHero"
        private const val CARD = "com.lagradost.cloudstream4.compose.ImmutableSearchResponse"
        private const val COLLECTIONS = "kotlinx.collections.immutable.ExtensionsKt"
        private const val STORE_KEY = "androidx.lifecycle.ViewModelProvider.DefaultKey:$VIEW_MODEL"

        private val reported = AtomicBoolean(false)

        private val viewModelClass: Class<*>? by lazy { Reflect.type(VIEW_MODEL) }

        val isInstalled: Boolean get() = viewModelClass != null

        private val heroConstructor by lazy {
            Reflect.type(HERO)?.constructors?.firstOrNull { constructor ->
                constructor.parameterTypes.none { it.simpleName == "DefaultConstructorMarker" }
            }
        }

        private val cardFactory: Pair<Any, Method> by lazy {
            val companion = Reflect.type(CARD)!!.getField("Companion").get(null)!!
            companion to companion.javaClass.methods.first { method ->
                method.name == "from" && method.parameterTypes.firstOrNull() == SearchResponse::class.java &&
                    method.parameterTypes.size == 2
            }
        }

        private val toPersistentList by lazy { collectionsMethod("toPersistentList", Iterable::class.java) }
        private val toPersistentMap by lazy { collectionsMethod("toPersistentMap", Map::class.java) }

        private fun collectionsMethod(name: String, parameter: Class<*>): Method =
            Reflect.type(COLLECTIONS)!!.methods.first {
                it.name == name && Modifier.isStatic(it.modifiers) && it.parameterTypes.contentEquals(arrayOf(parameter))
            }

        private fun persistentList(items: List<Any>): Any = toPersistentList.invoke(null, items)!!

        private fun immutableCard(card: SearchResponse): Any {
            val (companion, from) = cardFactory
            return from.invoke(companion, card, null)!!
        }

        fun find(apiName: String): StreamCenterComposeHome? = runCatching {
            if (!isInstalled) return null
            val activity = CommonActivity.activity as? FragmentActivity ?: return null
            val stores = sequenceOf(activity.viewModelStore) +
                allFragments(activity.supportFragmentManager.fragments).asSequence()
                    .mapNotNull { runCatching { it.viewModelStore }.getOrNull() }
            stores.mapNotNull(::viewModelIn).map { StreamCenterComposeHome(it, apiName) }
                .firstOrNull { home -> home.isUsable && home.state()?.let(home::isShowingApi) == true }
        }.onFailure(::reportOnce).getOrNull()

        private fun viewModelIn(store: ViewModelStore): Any? = store[STORE_KEY]?.takeIf { viewModelClass!!.isInstance(it) }

        private fun allFragments(fragments: List<Fragment>): List<Fragment> = fragments.flatMap { fragment ->
            listOf(fragment) +
                allFragments(runCatching { fragment.childFragmentManager.fragments }.getOrDefault(emptyList()))
        }

        private fun reportOnce(error: Throwable) {
            if (!reported.compareAndSet(false, true)) return
            StreamCenterLogger.logMenuError(
                action = "Nuova Home di CloudStream non compatibile con il caricamento progressivo",
                throwable = error,
                metadata = emptyMap(),
            )
        }
    }

    private val isUsable: Boolean
        get() {
            cardFactory
            toPersistentList
            toPersistentMap
            val state = state() ?: return false
            return Reflect.call(state, "getRows")?.let { Reflect.call(it, "getData") } is Map<*, *>
        }
}
