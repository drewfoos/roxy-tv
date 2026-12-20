package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A font a subtitle names and its file does not carry is stood in for the same way in the
 * app and on the web (S4 of 2026-12-20: Psych's sans-serif was Open Sans here, a fifth
 * narrower than the web's and Windows' Arial-sized font; Times New Roman a serif here and a
 * sans on the web; Tahoma 18% wider here, 8% there). The web's table is the server's.
 */
class FontAliasesTest {
    private val aliases = FontAliases.all().toMap()

    @Test fun theStandInsAreTheServers() {
        // The server's table, as its source has it (the app's tests run in apps/android/app).
        val source = File("../../../server/internal/api/standinfont.go").readText()
        val server = Regex("""\{"([^"]+)", \[]string\{([^}]*)}""").findAll(source)
            .associate { m -> m.groupValues[1] to m.groupValues[2].split(",").map { it.trim().trim('"') }.filter { it.isNotEmpty() } }
        assertTrue("the server's table was not found in standinfont.go", server.size >= 5)
        val app = FontAliases.standIns.associate { st -> st.family to st.stands.map { it.lowercase() } }
        assertEquals(server, app)
        assertEquals("const standInGeneric = \"${FontAliases.GENERIC}\"", Regex("""const standInGeneric = "[^"]*"""").find(source)?.value)
    }

    @Test fun eachFamilyGoesToItsStandInFirst() {
        for (st in FontAliases.standIns) for (asked in st.stands) {
            if (asked == st.family) continue
            assertEquals(asked, st.family, if (asked == "sans-serif") aliases[asked]?.first() else aliases[asked]?.single())
        }
        assertEquals("Liberation Serif", aliases["Times New Roman"]?.single())
        assertEquals("Liberation Sans", aliases["Trebuchet MS"]?.single())
        assertEquals("Tahoma is Wine's, found by its own name", null, aliases["Tahoma"])
    }

    // "Arial Bold" (13 tracks here) is Arial's bold face to Windows, found by its full name.
    @Test fun aFaceNamedWithItsFamilyGoesToThatFaceOfTheStandIn() {
        assertEquals(listOf("Liberation Sans Bold"), aliases["Arial Bold"])
        assertEquals(listOf("Liberation Sans Bold Italic"), aliases["Arial Bold Italic"])
        assertEquals(listOf("Liberation Serif Bold"), aliases["Georgia Bold"])
        assertEquals(listOf("DejaVu Sans Oblique"), aliases["Verdana Italic"])
        assertEquals(null, aliases["Tahoma Bold"]) // Wine's bold face has that full name itself
    }

    // Roboto, Lato, Cabin and Open Sans are drawn in the app's own fonts (Roboto the device's),
    // and the web is given the same: no alias may send them elsewhere here.
    @Test fun theFamiliesTheAppHasAreFoundByTheirOwnNames() {
        for (family in listOf("Lato", "Cabin", "Open Sans", "Open Sans SemiBold", "Roboto Thin", "Roboto Light", "Roboto Medium", "Roboto Black")) {
            assertEquals(family, null, aliases[family])
        }
        assertEquals("Roboto", aliases["Roboto"]?.first())
    }

    @Test fun everyOtherFamilyFallsToTheGenericStandInFirst() {
        assertEquals(FontAliases.GENERIC, aliases["sans-serif"]?.first())
        assertTrue(aliases["sans-serif"]!!.containsAll(listOf("Open Sans", "Noto Sans CJK JP", "Symbola")))
    }
}
