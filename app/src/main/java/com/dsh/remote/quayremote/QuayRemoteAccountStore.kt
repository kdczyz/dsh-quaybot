package com.dsh.remote.quayremote

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * QuayRemote 账号会话的加密持久化。
 * 会话令牌属于敏感凭据，与网关注册表一样用 Android Keystore 主密钥加密落盘。
 */
class QuayRemoteAccountStore(context: Context) {

    private val prefs = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    @Serializable
    data class Session(
        val baseUrl: String = QuayRemoteModels.DEFAULT_BASE_URL,
        val email: String = "",
        val sessionCookie: String = "",
        val loggedInAt: Long = 0L,
    ) {
        val isLoggedIn: Boolean get() = email.isNotBlank() && sessionCookie.isNotBlank()
    }

    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun load(): Session = runCatching {
        prefs.getString(KEY_SESSION, null)?.let { json.decodeFromString<Session>(it) } ?: Session()
    }.getOrDefault(Session())

    @Synchronized
    fun save(session: Session) {
        prefs.edit().putString(KEY_SESSION, json.encodeToString(session)).apply()
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_SESSION).apply()
    }

    companion object {
        private const val PREFS_NAME = "dsh_quayremote_account"
        private const val KEY_SESSION = "session"
    }
}
