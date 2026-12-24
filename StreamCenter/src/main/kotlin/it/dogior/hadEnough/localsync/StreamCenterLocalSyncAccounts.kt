package it.dogior.hadEnough.localsync

import android.content.Context
import com.lagradost.cloudstream3.syncproviders.AccountManager
import it.dogior.hadEnough.settings.StreamCenterConfigurationStore
import it.dogior.hadEnough.tmdb.StreamCenterTmdbCredential

internal object StreamCenterLocalSyncAccounts {
    private const val TMDB_KEY = "tmdb"
    private val AUTH_FOLDERS = setOf(AccountManager.ACCOUNT_TOKEN, AccountManager.ACCOUNT_IDS)
    private val PROVIDER_PREFIX = Regex("^[A-Za-z0-9_.-]{1,64}$")

    fun values(context: Context): Map<String, Any> {
        val result = linkedMapOf<String, Any>()
        StreamCenterTmdbCredential.read(StreamCenterConfigurationStore.preferences(context))
            ?.let { credential -> result[TMDB_KEY] = credential.value }
        val account = StreamCenterLocalSyncStorage.currentAccount(context)
        StreamCenterLocalSyncStorage.datastore(context).all.forEach { (key, value) ->
            if (value == null) return@forEach
            val parts = key.split('/')
            if (parts.size == 3 && parts[2] == account && isValidKey("${parts[0]}/${parts[1]}")) {
                result["${parts[0]}/${parts[1]}"] = value
            }
        }
        return result
    }

    fun isValidKey(relative: String): Boolean {
        if (relative == TMDB_KEY) return true
        val folder = relative.substringBefore('/', "")
        return folder in AUTH_FOLDERS && PROVIDER_PREFIX.matches(relative.substringAfter('/'))
    }

    fun write(context: Context, relative: String, value: Any?) {
        if (relative == TMDB_KEY) {
            writeTmdb(context, value as? String)
            return
        }
        val target = "$relative/${StreamCenterLocalSyncStorage.currentAccount(context)}"
        val editor = StreamCenterLocalSyncStorage.datastore(context).edit()
        if (value == null) editor.remove(target) else StreamCenterLocalSyncStorage.put(editor, target, value)
        check(editor.commit()) { "Non è stato possibile salvare un account sincronizzato." }
    }

    fun applyRemote(context: Context, values: Map<String, Any>) {
        values.forEach { (relative, value) -> if (isValidKey(relative)) write(context, relative, value) }
        refreshCloudStreamAccounts()
    }

    fun refreshCloudStreamAccounts() {
        runCatching {
            val refreshed = AccountManager.allApis.associate { api -> api.idPrefix to AccountManager.accounts(api.idPrefix) }
            synchronized(AccountManager.cachedAccounts) { AccountManager.cachedAccounts.putAll(refreshed) }
            AccountManager.updateAccountIds()
        }
    }

    private fun writeTmdb(context: Context, raw: String?) {
        val preferences = StreamCenterConfigurationStore.preferences(context)
        if (raw == null) {
            StreamCenterTmdbCredential.clear(preferences)
            return
        }
        val credential = StreamCenterTmdbCredential.parse(raw) ?: return
        if (credential != StreamCenterTmdbCredential.read(preferences)) {
            StreamCenterTmdbCredential.save(preferences, credential)
        }
    }
}
