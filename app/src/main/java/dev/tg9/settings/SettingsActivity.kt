package dev.tg9.settings

import android.content.Intent
import android.provider.Settings
import dev.tg9.Prefs
import dev.tg9.contacts.ContactImport
import dev.tg9.contacts.Person
import dev.tg9.contacts.PhoneContacts
import dev.tg9.notify.ConnectionService
import dev.tg9.notify.Notifications
import dev.tg9.tg.DataUsage
import dev.tg9.tg.Downloads
import dev.tg9.tg.Storage
import dev.tg9.tg.Tg
import dev.tg9.tg.TgStore
import life.furrer.nine.core.NineSurface
import life.furrer.nine.core.settings.NineSettingsActivity
import life.furrer.nine.core.settings.SettingsScreen
import java.util.concurrent.Executors
import org.drinkless.tdlib.TdApi

private const val MIN_FONT_SIZE = 12
private const val MAX_FONT_SIZE = 32
private const val REQUEST_CONTACTS = 1

/** TG9's Settings; Theme, Backup and About come from :core like in every Nine app. */
class SettingsActivity : NineSettingsActivity() {

    /** The cache's size, asked of TDLib each time the screen shows. */
    private var cacheLabel = ""
    private var clearing = false

    /** TDLib's count of the data used, per network and per kind, asked each time the screen
     *  shows. */
    private var usageLabel = ""
    private var usageByKind = ""

    /** "Add contacts to the phone": where it's at, shown as the row's value. */
    private var importLabel = ""
    private var importing = false
    private val worker = Executors.newSingleThreadExecutor()

    override fun onResume() {
        super.onResume()
        loadCacheSize()
        loadDataUsage()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdown()
    }

    private fun startImport() {
        if (importing) return
        if (!PhoneContacts.granted(this)) {
            requestPermissions(PhoneContacts.PERMISSIONS, REQUEST_CONTACTS)
            return
        }
        showImport("reading…", busy = true)
        ContactImport.fromTelegram { people ->
            if (isDestroyed) return@fromTelegram
            if (people == null) return@fromTelegram showImport("Telegram didn't answer")
            worker.execute {
                val plan = runCatching { ContactImport.plan(people, PhoneContacts.numbers(this)) }.getOrNull()
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    when {
                        plan == null -> showImport("couldn't read the phone's contacts")
                        plan.toAdd.isEmpty() -> showImport(ContactImport.nothingToAdd(plan))
                        else -> {
                            showImport("")
                            confirm(ContactImport.question(plan), yes = "Add ${plan.toAdd.size}") { addContacts(plan.toAdd) }
                        }
                    }
                }
            }
        }
    }

    private fun addContacts(people: List<Person>) {
        showImport("adding…", busy = true)
        worker.execute {
            val added = runCatching { PhoneContacts.add(this, people) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                showImport(added.map(ContactImport::added).getOrDefault("couldn't add them"))
            }
        }
    }

    private fun showImport(label: String, busy: Boolean = false) {
        importLabel = label
        importing = busy
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CONTACTS) return
        if (PhoneContacts.granted(this)) startImport() else showImport("no access to contacts")
    }

    override fun buildAppSections(screen: SettingsScreen, surface: NineSurface) {
        screen.section("Telegram") {
            action("Account", value = ::accountLabel) {}
            toggle(
                label = "Background connection",
                get = { Prefs.backgroundConnection(this@SettingsActivity) },
                set = { on ->
                    Prefs.setBackgroundConnection(this@SettingsActivity, on)
                    if (on) ConnectionService.startIfEnabled(this@SettingsActivity) else ConnectionService.stop(this@SettingsActivity)
                },
                on = "on (messages arrive any time)",
                off = "off (only while Telegram is open)",
            )
            action("Notification sound and vibration") {
                startActivity(
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, Notifications.CHANNEL_MESSAGES),
                )
            }
            if (Tg.isReady) {
                action("Add contacts to the phone", value = { importLabel }) { startImport() }
                action("Log out") { confirmLogOut() }
            }
        }
        screen.section("Chats") {
            intRange(
                label = "Text size",
                min = MIN_FONT_SIZE,
                max = MAX_FONT_SIZE,
                get = { Prefs.messageFontSize(this@SettingsActivity) },
                set = { Prefs.setMessageFontSize(this@SettingsActivity, it) },
            )
        }
        if (Tg.isReady) {
            screen.section("Storage") {
                action("Clear cache", value = { if (clearing) "clearing…" else cacheLabel }) { confirmClearCache() }
                action("Data used", value = { usageLabel }) { confirmResetUsage() }
                action("By type", value = { usageByKind }) {}
                toggle(
                    label = "Media on mobile data",
                    get = { Prefs.mobileMediaWhenOpened(this@SettingsActivity) },
                    set = { Prefs.setMobileMediaWhenOpened(this@SettingsActivity, it) },
                    on = "download when opened",
                    off = "ask over ${Downloads.MOBILE_AUTO_BYTES / (1024 * 1024)} MB",
                )
            }
        }
    }

    private fun loadCacheSize() {
        if (!Tg.isReady) return
        Tg.request<TdApi.StorageStatisticsFast>(TdApi.GetStorageStatisticsFast()) { stats ->
            if (isDestroyed) return@request
            cacheLabel = Storage.label(stats)
            refresh()
        }
    }

    private fun loadDataUsage() {
        if (!Tg.isReady) return
        Tg.request<TdApi.NetworkStatistics>(TdApi.GetNetworkStatistics(false)) { stats ->
            if (isDestroyed) return@request
            usageLabel = DataUsage.byNetwork(stats)
            usageByKind = DataUsage.byKind(stats)
            refresh()
        }
    }

    private fun confirmResetUsage() {
        confirm("Start counting the data used again from now?", yes = "Reset", no = "Keep") {
            Tg.send(TdApi.ResetNetworkStatistics()) { if (!isDestroyed) loadDataUsage() }
        }
    }

    private fun confirmClearCache() {
        if (clearing) return
        confirm(
            "Delete downloaded photos, videos, voice messages and files? They download again when " +
                "opened; files saved to the phone stay. Files not opened for ${Storage.MAX_AGE_DAYS} days, " +
                "and the oldest beyond ${Storage.MAX_CACHE_MB} MB, go by themselves once a day.",
            yes = "Clear cache",
            no = "Keep",
        ) { clearCache() }
    }

    private fun clearCache() {
        clearing = true
        refresh()
        Tg.send(Storage.clearAll()) {
            clearing = false
            if (isDestroyed) return@send
            loadCacheSize()
            refresh()
        }
    }

    private fun accountLabel(): String {
        if (!Tg.isReady) return "not signed in"
        val me = TgStore.users[Tg.myUserId] ?: return "signed in"
        val name = TgStore.userName(me.id)
        return if (me.phoneNumber.isNotBlank()) "$name, +${me.phoneNumber}" else name
    }

    private fun confirmLogOut() {
        confirm("Log out of Telegram on this phone? Your chats stay in Telegram.", yes = "Log out") {
            Tg.logOut()
            finish()
        }
    }
}
