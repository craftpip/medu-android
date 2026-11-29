package pe.boniface.medu.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RadioPageTest {
    private fun t(id: String) = Track(id = id, title = id)
    private fun ids(s: RadioSection) = s.title to s.tracks.map { it.id }

    @Test
    fun sectionsSkipRepeatsAndEmptyGroups() {
        val s = radioSections(true, listOf(t("a"), t("b")), listOf(t("b"), t("c")), listOf(t("a")))
        assertEquals(listOf("Picked for you" to listOf("a", "b"), "From your favourites" to listOf("c")), s.map(::ids))
    }

    @Test
    fun plainJellyfinSaysSuggested() {
        assertEquals("Suggested", radioSections(false, listOf(t("a")), emptyList(), emptyList()).single().title)
    }

    @Test
    fun limitsAndRepeatsDoNotUseSlots() {
        val picks = (1..20).map { t("p$it") }
        // The first 5 favourites were already picked; they must not count towards the 8.
        val favs = (1..5).map { t("p$it") } + (1..20).map { t("f$it") }
        val s = radioSections(true, picks, favs, emptyList())
        assertEquals(12, s[0].tracks.size)
        assertEquals((1..8).map { "f$it" }, s[1].tracks.map { it.id })
    }
}
