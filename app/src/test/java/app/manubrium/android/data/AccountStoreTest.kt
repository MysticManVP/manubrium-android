package app.manubrium.android.data

import android.content.Context
import app.manubrium.android.core.Account
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class AccountStoreTest {
    private class Vault : TokenVault {
        var broken = false
        override fun seal(token: String, account: String) = "$account#${token.reversed()}"
        override fun open(sealed: String, account: String) = if (broken) null else sealed.takeIf { it.startsWith("$account#") }?.substringAfter('#')?.reversed()
    }

    private val context: Context = RuntimeEnvironment.getApplication()
    private fun account(user: String, device: String, token: String = "token-$user") = Account("https://films.example", "Films", user, user, deviceId = device, token = token)

    @Test fun `keeps accounts, and never writes a token as it is`() {
        val vault = Vault()
        val store = AccountStore(context, vault)
        val device = store.deviceIdForSignIn()
        assertEquals(device, store.deviceIdForSignIn())
        store.signIn(account("ann", device))
        assertNotEquals(device, store.deviceIdForSignIn())
        store.signIn(account("ben", store.deviceIdForSignIn()))
        store.switchTo(store.all.value[0].key)
        store.updateActive { it.copy(userName = "Ann") }
        assertFalse(context.getSharedPreferences("accounts", 0).all.toString().contains("token-"))

        val again = AccountStore(context, vault)
        assertEquals(store.all.value, again.all.value)
        assertEquals("Ann", again.active.value?.userName)
        assertEquals("token-ann", again.active.value?.token)
        again.forget(again.active.value!!.key)
        assertEquals("ben", again.active.value?.userId)

        vault.broken = true // as after the key was lost
        val lost = AccountStore(context, vault)
        assertNull(lost.active.value)
        assertEquals(device, lost.deviceIdForSignIn())
    }
}
