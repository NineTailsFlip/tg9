package dev.tg9.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactImportTest {
    private fun person(phone: String, first: String = "A") = Person(first, "", phone)

    @Test
    fun `one number however it's written`() {
        val telegram = ContactImport.key("79161234567")
        assertEquals(telegram, ContactImport.key("+7 916 123-45-67"))
        assertEquals(telegram, ContactImport.key("8 (916) 123 45 67"))
        assertEquals(ContactImport.key("37126123456"), ContactImport.key("26123456"))
        assertNull(ContactImport.key(""))
        assertNull(ContactImport.key("112"))
    }

    @Test
    fun `new numbers are added, known ones and hidden ones aren't`() {
        val plan = ContactImport.plan(
            listOf(person("79161234567"), person("79990000000"), person(""), person("37126123456")),
            existing = listOf("8 916 123-45-67", "+371 2612 3456", "garbage"),
        )
        assertEquals(listOf("79990000000"), plan.toAdd.map { it.phone })
        assertEquals(2, plan.alreadyThere)
        assertEquals(1, plan.noNumber)
    }

    @Test
    fun `a number twice in Telegram is added once`() {
        val plan = ContactImport.plan(listOf(person("79990000000", "A"), person("79990000000", "B")), emptyList())
        assertEquals(listOf("A"), plan.toAdd.map { it.firstName })
        assertEquals(1, plan.alreadyThere)
    }

    @Test
    fun `the question and the row's words`() {
        assertEquals(
            "Add 2 Telegram contacts to the phone's contacts? 1 is there already. 3 don't show their number, so they're left out.",
            ContactImport.question(ImportPlan(listOf(person("1234567"), person("7654321")), 1, 3)),
        )
        assertEquals("Add 1 Telegram contact to the phone's contacts?", ContactImport.question(ImportPlan(listOf(person("1234567")), 0, 0)))
        assertEquals("all there already", ContactImport.nothingToAdd(ImportPlan(emptyList(), 4, 1)))
        assertEquals("no numbers shown", ContactImport.nothingToAdd(ImportPlan(emptyList(), 0, 2)))
        assertEquals("no contacts in Telegram", ContactImport.nothingToAdd(ImportPlan(emptyList(), 0, 0)))
    }
}
