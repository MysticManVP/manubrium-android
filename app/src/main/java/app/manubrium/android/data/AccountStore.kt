package app.manubrium.android.data

import android.content.Context
import app.manubrium.android.core.Account
import app.manubrium.android.core.Accounts
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/** STUB: memory only. */
class AccountStore(context: Context) : Accounts {
    override val all = MutableStateFlow<List<Account>>(emptyList())
    override val active = MutableStateFlow<Account?>(null)
    override fun signIn(account: Account) {
        all.value = all.value.filter { it.key != account.key } + account
        active.value = account
    }
    override fun switchTo(key: String) {
        active.value = all.value.find { it.key == key } ?: return
    }
    override fun updateActive(change: (Account) -> Account) {
        active.value?.let { signIn(change(it)) }
    }
    override fun forget(key: String) {
        all.value = all.value.filter { it.key != key }
        if (active.value?.key == key) active.value = all.value.firstOrNull()
    }
    private val first = UUID.randomUUID().toString().replace("-", "")
    override fun deviceIdForSignIn() = first
}
