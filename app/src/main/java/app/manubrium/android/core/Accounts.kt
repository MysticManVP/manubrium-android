package app.manubrium.android.core

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * Someone signed in on a server. Several can be signed in at once, each with its own Jellyfin
 * device id, so signing one in never revokes another's session.
 */
@Serializable
data class Account(
    val server: String,
    val serverName: String,
    val userId: String,
    val userName: String,
    val userImageTag: String? = null,
    val deviceId: String,
    val token: String,
) {
    val key: String get() = "$server|$userId"

    override fun toString() = "Account($userName on $serverName)" // never the token
}

/** Signed-in accounts. Tokens are stored encrypted with a key from the Android Keystore. */
interface Accounts {
    val all: StateFlow<List<Account>>
    val active: StateFlow<Account?>

    /** Adds or refreshes an account and makes it the active one. */
    fun signIn(account: Account)
    fun switchTo(key: String)

    /** Changes the active account's details without switching. */
    fun updateActive(change: (Account) -> Account)

    /** Forgets an account here only. The server-side sign out is JellyfinApi.signOut. */
    fun forget(key: String)

    /** The device id for the next sign-in: the first account gets this device's own, later ones a new one. */
    fun deviceIdForSignIn(): String
}
