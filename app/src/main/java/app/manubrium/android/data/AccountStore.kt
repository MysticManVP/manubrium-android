package app.manubrium.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import app.manubrium.android.core.Account
import app.manubrium.android.core.Accounts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Locks tokens away. Null means it couldn't be done: the key is gone, or the device's keystore is broken. */
interface TokenVault {
    fun seal(token: String, account: String): String?
    fun open(sealed: String, account: String): String?
}

/** AES-GCM with a key that never leaves the Android Keystore. */
object KeystoreVault : TokenVault {
    private const val ALIAS = "tokens"
    private const val CIPHER = "AES/GCM/NoPadding"
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun key(): SecretKey = store.getKey(ALIAS, null) as? SecretKey
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }

    private fun encrypt(token: String, account: String): String = Cipher.getInstance(CIPHER).run {
        init(Cipher.ENCRYPT_MODE, key())
        updateAAD(account.toByteArray())
        val locked = doFinal(token.toByteArray())
        Base64.encodeToString(byteArrayOf(iv.size.toByte()) + iv + locked, Base64.NO_WRAP)
    }

    @Synchronized
    override fun seal(token: String, account: String): String? =
        runCatching { encrypt(token, account) }
            // a key that no longer works is replaced once
            .recoverCatching { store.deleteEntry(ALIAS); encrypt(token, account) }
            .getOrNull()

    @Synchronized
    override fun open(sealed: String, account: String): String? = runCatching {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val iv = bytes[0].toInt()
        Cipher.getInstance(CIPHER).run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 1, iv))
            updateAAD(account.toByteArray())
            String(doFinal(bytes, 1 + iv, bytes.size - 1 - iv))
        }
    }.getOrNull()
}

class AccountStore(context: Context, private val vault: TokenVault = KeystoreVault) : Accounts {
    // not in the backup rules, so neither names nor locked tokens leave the device
    private val prefs = context.getSharedPreferences("accounts", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /** Account key to its token as stored, so an unchanged one isn't locked again. */
    private val sealed = HashMap<String, Pair<String, String>>()

    override val all = MutableStateFlow(read())
    override val active = MutableStateFlow(all.value.find { it.key == prefs.getString("active", null) } ?: all.value.firstOrNull())

    /** This device's own id. It outlives accounts and lost keys, so the server keeps seeing one device. */
    private val device: String = prefs.getString("device", null) ?: newId().also { prefs.edit { putString("device", it) } }

    private fun newId() = UUID.randomUUID().toString().replace("-", "")

    private fun read(): List<Account> {
        val saved = prefs.getString("accounts", null)?.let { runCatching { json.decodeFromString<List<Account>>(it) }.getOrNull() } ?: return emptyList()
        // an account whose token can't be unlocked has to sign in again; the others stay
        return saved.mapNotNull { account ->
            val stored = account.token
            val token = vault.open(stored, account.key) ?: return@mapNotNull null
            sealed[account.key] = token to stored
            account.copy(token = token)
        }
    }

    private fun save() {
        val stored = all.value.mapNotNull { account ->
            val kept = sealed[account.key]?.takeIf { it.first == account.token }
                ?: vault.seal(account.token, account.key)?.let { account.token to it }
                ?: return@mapNotNull null // never written in the clear: signed in until the app is closed
            sealed[account.key] = kept
            account.copy(token = kept.second)
        }
        sealed.keys.retainAll(stored.map { it.key }.toSet())
        prefs.edit {
            putString("accounts", json.encodeToString(stored))
            putString("active", active.value?.key)
        }
    }

    @Synchronized
    override fun signIn(account: Account) {
        val list = all.value
        all.value = if (list.any { it.key == account.key }) list.map { if (it.key == account.key) account else it } else list + account
        active.value = account
        save()
    }

    @Synchronized
    override fun switchTo(key: String) {
        active.value = all.value.find { it.key == key } ?: return
        save()
    }

    @Synchronized
    override fun updateActive(change: (Account) -> Account) {
        val old = active.value ?: return
        val new = change(old)
        all.value = all.value.map { if (it.key == old.key) new else it }
        active.value = new
        save()
    }

    @Synchronized
    override fun forget(key: String) {
        all.value = all.value.filter { it.key != key }
        if (active.value?.key == key) active.value = all.value.firstOrNull()
        save()
    }

    override fun deviceIdForSignIn(): String = if (all.value.isEmpty()) device else newId()
}
