package dev.tg9.contacts

import dev.tg9.tg.Tg
import dev.tg9.tg.TgStore
import org.drinkless.tdlib.TdApi

/** A Telegram contact as the phone keeps it. [phone] is Telegram's: digits, no "+"; empty when
 *  the contact doesn't show it. */
data class Person(val firstName: String, val lastName: String, val phone: String)

/** What adding Telegram's contacts to the phone would do: [toAdd] are new to it, [alreadyThere]
 *  have their number there already, [noNumber] don't show theirs and can't be added. */
data class ImportPlan(val toAdd: List<Person>, val alreadyThere: Int, val noNumber: Int)

/** Telegram's contacts into the phone's contacts (Settings → "Add contacts to the phone"). One
 *  way and once per ask: nothing goes to Telegram, and nothing is kept in step afterwards. */
object ContactImport {
    /** Numbers match on their last digits, as many as this: "+7 916 123-45-67", "8 916 1234567"
     *  and Telegram's "79161234567" are one number, and so are "+371 26123456" and "26123456". */
    private const val MATCH_DIGITS = 8
    private const val MIN_DIGITS = 5

    /** The part of [number] that says which number it is; null when it's too short to tell. */
    fun key(number: String): String? {
        val digits = number.filter { it in '0'..'9' }
        return if (digits.length < MIN_DIGITS) null else digits.takeLast(MATCH_DIGITS)
    }

    /** [people] against the numbers the phone has already ([existing]); a number twice in
     *  [people] is added once. */
    fun plan(people: List<Person>, existing: Collection<String>): ImportPlan {
        val known = existing.mapNotNullTo(HashSet(), ::key)
        val toAdd = mutableListOf<Person>()
        var alreadyThere = 0
        var noNumber = 0
        for (person in people) {
            val key = key(person.phone)
            when {
                key == null -> noNumber++
                !known.add(key) -> alreadyThere++
                else -> toAdd += person
            }
        }
        return ImportPlan(toAdd, alreadyThere, noNumber)
    }

    fun question(plan: ImportPlan): String = buildString {
        append("Add ${count(plan.toAdd.size, "Telegram contact")} to the phone's contacts?")
        if (plan.alreadyThere > 0) append(" ${count(plan.alreadyThere, "is", "are")} there already.")
        if (plan.noNumber > 0) append(" ${count(plan.noNumber, "doesn't", "don't")} show their number, so they're left out.")
    }

    /** The row's value when there's nothing to add. */
    fun nothingToAdd(plan: ImportPlan): String = when {
        plan.alreadyThere > 0 -> "all there already"
        plan.noNumber > 0 -> "no numbers shown"
        else -> "no contacts in Telegram"
    }

    fun added(count: Int): String = "$count added"

    /** "1 Telegram contact", "3 Telegram contacts"; with a verb: "1 is", "3 are". */
    private fun count(n: Int, one: String, many: String = one + "s"): String = "$n ${if (n == 1) one else many}"

    /** The account's contacts, as Telegram has them; null when Telegram doesn't answer. Main
     *  thread, like every [Tg] callback. */
    fun fromTelegram(onDone: (List<Person>?) -> Unit) {
        Tg.request<TdApi.Users>(TdApi.GetContacts(), onError = { onDone(null) }) { users ->
            val ids = users.userIds
            if (ids.isEmpty()) return@request onDone(emptyList())
            val people = arrayOfNulls<Person>(ids.size)
            var left = ids.size
            fun one(index: Int, user: TdApi.User?) {
                if (user != null && user.type !is TdApi.UserTypeDeleted) people[index] = person(user)
                if (--left == 0) onDone(people.filterNotNull())
            }
            ids.forEachIndexed { index, id ->
                val known = TgStore.users[id]
                if (known != null) {
                    one(index, known)
                } else {
                    Tg.request<TdApi.User>(TdApi.GetUser(id), onError = { one(index, null) }) { one(index, it) }
                }
            }
        }
    }

    private fun person(user: TdApi.User) = Person(user.firstName.trim(), user.lastName.trim(), user.phoneNumber.trim())
}
