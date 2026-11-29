package io.obtainmond.data.repo

import android.content.Context
import android.util.Base64
import com.google.crypto.tink.Aead
import com.google.crypto.tink.CleartextKeysetHandle
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.KeysetReader
import com.google.crypto.tink.KeysetWriter
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeystoreKmsClient
import com.google.crypto.tink.integration.android.SharedPrefKeysetReader
import com.google.crypto.tink.integration.android.SharedPrefKeysetWriter
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException

@Serializable
data class StoredSecrets(
    val githubTokens: List<String> = emptyList(),
    val gitlabToken: String = "",
    val virusTotalApiKey: String = ""
) {
    fun primaryGitHubToken(): String = githubTokens.firstOrNull { it.isNotBlank() }.orEmpty()
}

interface SecretStore {
    fun load(): StoredSecrets
    fun save(secrets: StoredSecrets)
    fun clear()
}

class InMemorySecretStore(initial: StoredSecrets = StoredSecrets()) : SecretStore {
    private var current = initial

    @Synchronized
    override fun load(): StoredSecrets = current

    @Synchronized
    override fun save(secrets: StoredSecrets) {
        current = normalizeSecrets(secrets)
    }

    @Synchronized
    override fun clear() {
        current = StoredSecrets()
    }
}

class TinkEncryptedSecretStore(context: Context) : SecretStore {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(SECRETS_PREF_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cachedAead: Aead? = null

    private fun getOrCreateAead(): Aead {
        cachedAead?.let { return it }
        synchronized(lock) {
            cachedAead?.let { return it }
            ensureAeadRegistered()
            val keysetPrefs = appContext.getSharedPreferences(KEYSET_PREF_NAME, Context.MODE_PRIVATE)
            val exists = keysetPrefs.contains(KEYSET_NAME)
            val masterKey = AndroidKeystoreKmsClient.getOrGenerateNewAeadKey(MASTER_KEY_URI)
            val handle = loadProtectedKeyset(
                reader = { SharedPrefKeysetReader(appContext, KEYSET_NAME, KEYSET_PREF_NAME) },
                writer = SharedPrefKeysetWriter(appContext, KEYSET_NAME, KEYSET_PREF_NAME),
                masterKey = masterKey,
                exists = exists
            )
            return handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java).also {
                cachedAead = it
            }
        }
    }

    override fun load(): StoredSecrets = synchronized(lock) {
        val encoded = prefs.getString(KEY_PAYLOAD, null)?.takeIf { it.isNotBlank() } ?: return StoredSecrets()
        return try {
            val cipher = Base64.decode(encoded, Base64.NO_WRAP)
            val plaintext = getOrCreateAead().decrypt(cipher, AAD)
            normalizeSecrets(json.decodeFromString<StoredSecrets>(String(plaintext, StandardCharsets.UTF_8)))
        } catch (_: GeneralSecurityException) {
            StoredSecrets()
        } catch (_: Exception) {
            StoredSecrets()
        }
    }

    override fun save(secrets: StoredSecrets) = synchronized(lock) {
        val normalized = normalizeSecrets(secrets)
        if (normalized.githubTokens.isEmpty() && normalized.gitlabToken.isEmpty() && normalized.virusTotalApiKey.isEmpty()) {
            check(prefs.edit().remove(KEY_PAYLOAD).commit()) { "Unable to clear the stored credentials." }
        } else {
            val plaintext = json.encodeToString(normalized).toByteArray(StandardCharsets.UTF_8)
            val cipher = getOrCreateAead().encrypt(plaintext, AAD)
            val encoded = Base64.encodeToString(cipher, Base64.NO_WRAP)
            check(prefs.edit().putString(KEY_PAYLOAD, encoded).commit()) { "Unable to write the stored credentials." }
        }
    }

    override fun clear() = synchronized(lock) {
        check(prefs.edit().remove(KEY_PAYLOAD).commit()) { "Unable to clear the stored credentials." }
    }

    companion object {
        private const val KEYSET_NAME = "obtainmond_secrets_keyset"
        private const val KEYSET_PREF_NAME = "obtainmond_master_keyset_prefs"
        private const val SECRETS_PREF_NAME = "obtainmond_secrets_enc"
        private const val MASTER_KEY_URI = "android-keystore://obtainmond_master_key"
        private const val KEY_PAYLOAD = "secrets_ciphertext_v1"
        private val AAD = "io.obtainmond.secrets.v1".toByteArray(StandardCharsets.UTF_8)

        @Volatile
        private var initialized = false

        private fun ensureAeadRegistered() {
            if (!initialized) {
                synchronized(this) {
                    if (!initialized) {
                        AeadConfig.register()
                        initialized = true
                    }
                }
            }
        }
    }
}

internal fun loadProtectedKeyset(
    reader: () -> KeysetReader,
    writer: KeysetWriter,
    masterKey: Aead,
    exists: Boolean
): KeysetHandle {
    if (!exists) {
        return KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM")).also { it.write(writer, masterKey) }
    }

    try {
        return KeysetHandle.read(reader(), masterKey)
    } catch (encryptedReadFailure: Exception) {
        // Older versions of Tink may have created an unwrapped keyset if Keystore failed.
        val legacy = runCatching { reader().read() }.getOrNull() ?: throw encryptedReadFailure
        if (legacy.primaryKeyId == 0 || legacy.keyList.none { it.keyId == legacy.primaryKeyId }) {
            throw encryptedReadFailure
        }
        return CleartextKeysetHandle.read(reader()).also { it.write(writer, masterKey) }
    }
}

private fun normalizeSecrets(secrets: StoredSecrets): StoredSecrets {
    return secrets.copy(
        githubTokens = secrets.githubTokens.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        gitlabToken = secrets.gitlabToken.trim(),
        virusTotalApiKey = secrets.virusTotalApiKey.trim()
    )
}

fun parseTokenPoolInput(raw: String): List<String> {
    return raw.split('\n', '\r', ',', ';')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
}
