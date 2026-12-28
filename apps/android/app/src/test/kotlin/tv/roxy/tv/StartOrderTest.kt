package tv.roxy.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Nothing in a class gets its first value below the place where the class begins to work.
 *
 * Kotlin gives a class's properties their values in the order they are written, its `init`
 * blocks among them. Work begun in one (a coroutine on Main.immediate, a callback, another
 * thread) may run before the constructor has come to the properties further down: they are
 * null whatever their type says, or what the work put in them is overwritten a moment later,
 * and nothing says so. The app of 0.8.41 to 0.8.43 closed at every play on a TV for this
 * (PlayerSession); mpv's thread met it before (MpvInitOrderTest).
 *
 * So: no property with a starting value (`=` or `by`) stands below an `init` block, or below
 * a property whose own value begins work. Whether the block touches it today is not asked:
 * the way out is always to move the line up. Let through are values the compiler writes
 * nothing for (null; false and 0 of a type that is never null).
 */
class StartOrderTest {
    @Test fun nothingGetsItsFirstValueBelowTheStart() {
        val root = File("src/main/kotlin")
        var blocks = 0
        val late = root.walkTopDown().filter { it.extension == "kt" }.sortedBy { it.path }.flatMap { f ->
            val found = lateValues(f.readText())
            blocks += found.starts
            found.late.map { "${f.relativeTo(root)}:$it" }
        }.toList()
        assertTrue("the init blocks were found ($blocks)", blocks >= 15)
        assertEquals("move these above the init block (or the property) they stand below", emptyList<String>(), late)
    }

    /** What is made by hand in the app's onCreate: who asks whether there is a network comes after the one that knows. */
    @Test fun theAppKnowsOfTheNetworkBeforeAnythingFetches() {
        val made = File("src/main/kotlin/tv/roxy/tv/RoxyApp.kt").readLines().mapNotNull { Regex("""^        (\w+) = """).find(it)?.groupValues?.get(1) }
        assertTrue("$made", made.indexOf("server") in 1 until minOf(made.indexOf("downloads"), made.indexOf("later"), made.indexOf("keptSongs")))
    }

    @Test fun whatIsFoundAndWhatIsLetThrough() {
        fun late(source: String) = lateValues(source.trimIndent()).late
        assertEquals(listOf("3 a"), late("""
            class A {
                init { go() }
                private val a = HashMap<String, Int>()
            }"""))
        assertEquals("on a line of its own, with an annotation, by a delegate", listOf("3 a", "5 b", "7 c"), late("""
            class A(x: Int = 1) {
                init { go() }
                @Volatile private var a: List<Int> =
                    emptyList()
                @VisibleForTesting(otherwise = 2) internal var b: () -> String = { "${'$'}{x} }" }
                fun f() { val inside = 1 }
                val c by lazy { 1 }
            }"""))
        assertEquals("below a value that begins work", listOf("3 a"), late("""
            class A(scope: CoroutineScope) {
                val list = flow.stateIn(scope, SharingStarted.Eagerly, 0)
                private val a = Any()
            }"""))
        assertEquals("a class inside, and an object", listOf("4 a", "9 b"), late("""
            class Outer {
                class In {
                    init { go() }
                    val a = Any()
                }
            }
            object O {
                init { go() }
                var b: Boolean? = false
            }"""))
        assertEquals("nothing to be lost, or nothing given", emptyList<String>(), late("""
            class A {
                private val above = Any()
                private val runs = Runnable { scope.launch { } }
                init { go() }
                // private val inAComment = 1
                private var job: Job? = null
                private var on = false
                private var n: Int = 0
                lateinit var later: String
                val given: String
                val asked get() = above
                override val asked1: Map<String, Int> get() = emptyMap()
                val asked2: Int
                    get() = 1
                companion object { const val X = 3 }
                private class B { val fine = 1 }
            }"""))
    }

    private class Found(val starts: Int, val late: List<String>)

    /** The properties of [source]'s classes that get a value below their class's start, as "line name". */
    private fun lateValues(source: String): Found {
        val text = blanked(source)
        var starts = 0
        val late = ArrayList<Pair<Int, String>>()
        for ((from, to) in bodies(text)) {
            val own = ownLevel(text, from + 1, to)
            val given = PROPERTY.findAll(own).mapNotNull { m ->
                val before = own.substring(0, m.range.first)
                if (before.count { it == '(' } != before.count { it == ')' } || "const" in m.value.split(Regex("\\s+"))) return@mapNotNull null
                if (GETTER.matchesAt(own, m.range.last + 1)) return@mapNotNull null
                val g = GIVEN.matchAt(own, m.range.last + 1) ?: return@mapNotNull null
                val value = valueAt(text, from + 1 + g.range.last + 1, to)
                Value(m.groups["name"]!!.range.first, m.groups["name"]!!.value, value, by = g.groupValues[2] == "by", orNull = g.groupValues[1].trim().endsWith("?"))
            }.toList()
            val begins = INIT.findAll(own).map { it.range.first }.toList().also { starts += it.size } + given.filter { it.beginsWork }.map { it.at }
            val first = begins.minOrNull() ?: continue
            given.filter { it.at > first && !it.harmless }.forEach { late += (from + 1 + it.at) to it.name }
        }
        return Found(starts, late.sortedBy { it.first }.map { (at, name) -> "${text.substring(0, at).count { it == '\n' } + 1} $name" })
    }

    private class Value(val at: Int, val name: String, val text: String, val by: Boolean, orNull: Boolean) {
        val harmless = !by && (text == "null" || (!orNull && text in setOf("false", "0", "0L", "0f", "0F", "0.0")))
        /** The value itself starts something: what stands in a block of it runs when that is called. */
        val beginsWork = !text.startsWith("object") && WORK.containsMatchIn(outside(text))
        private fun outside(v: String): String { var d = 0; return buildString { for (c in v) { if (c == '}') d--; if (d == 0) append(c); if (c == '{') d++ } } }
    }

    /** [source] with its comments and strings blanked, each character and line where it was. */
    private fun blanked(source: String): String {
        val out = source.toCharArray()
        var i = 0
        fun blank(to: Int, with: Char = ' ') { while (i < to.coerceAtMost(out.size)) { if (out[i] != '\n') out[i] = with; i++ } }
        /** The end of the string that begins at [at], what its templates hold with it. */
        fun endOfString(at: Int): Int {
            val raw = source.startsWith("\"\"\"", at)
            var j = at + if (raw) 3 else 1
            while (j < source.length) {
                when {
                    raw && source.startsWith("\"\"\"", j) -> { j += 3; while (j < source.length && source[j] == '"') j++; return j }
                    !raw && source[j] == '"' -> return j + 1
                    !raw && source[j] == '\\' -> j += 2
                    source.startsWith("\${", j) -> {
                        var d = 1
                        j += 2
                        while (d > 0 && j < source.length) when (source[j]) { '"' -> j = endOfString(j); '{' -> { d++; j++ }; '}' -> { d--; j++ }; else -> j++ }
                    }
                    else -> j++
                }
            }
            return j
        }
        while (i < source.length) when {
            source.startsWith("//", i) -> blank(source.indexOf('\n', i).let { if (it < 0) source.length else it })
            source.startsWith("/*", i) -> {
                var d = 1
                var j = i + 2
                while (d > 0 && j < source.length) if (source.startsWith("/*", j)) { d++; j += 2 } else if (source.startsWith("*/", j)) { d--; j += 2 } else j++
                blank(j)
            }
            source[i] == '"' -> blank(endOfString(i), '"')
            source[i] == '\'' -> CHARACTER.matchAt(source, i)?.let { blank(it.range.last + 1, '\'') } ?: i++
            else -> i++
        }
        return String(out)
    }

    /** Where each class's and object's body begins and ends (its braces). */
    private fun bodies(text: String): List<Pair<Int, Int>> {
        val open = ArrayDeque<Pair<Int, Boolean>>()
        val out = ArrayList<Pair<Int, Int>>()
        for ((i, c) in text.withIndex()) if (c == '{') open.addLast(i to opensAClass(text, i)) else if (c == '}') open.removeLastOrNull()?.let { (at, isClass) -> if (isClass) out += at to i }
        return out
    }

    private fun opensAClass(text: String, brace: Int): Boolean {
        val head = StringBuilder()
        var d = 0
        for (k in brace - 1 downTo 0) {
            val c = text[k]
            if (c == ')' || c == ']') d++
            else if (c == '(' || c == '[') { if (d == 0) break; d-- }
            else if (d == 0) { if (c in "{};") break; head.append(c) }
        }
        val before = head.reverse().toString()
        val word = Regex("""\b(class|object|interface)\b""").findAll(before).lastOrNull() ?: return false
        val after = before.substring(word.range.last + 1)
        return "=" !in after && "->" !in after && !before.substring(0, word.range.first).endsWith("::") && !Regex("""\b(fun|val|var|if|when|for|while|return)\b""").containsMatchIn(after)
    }

    /** A body without what its own braces hold. */
    private fun ownLevel(text: String, from: Int, to: Int): String {
        var d = 0
        return buildString { for (i in from until to) { val c = text[i]; if (c == '}') d--; append(if (c == '\n' || d == 0) c else ' '); if (c == '{') d++ } }
    }

    /** The value that begins at [from]: to the end of its line, or of what it has open there. */
    private fun valueAt(text: String, from: Int, to: Int): String {
        var j = from
        var d = 0
        while (j < to) {
            val c = text[j]
            if (c in "({[") d++ else if (c in ")}]") d--
            else if (d <= 0 && (c == ';' || (c == '\n' && !GOES_ON.matchesAt(text, j)))) break
            j++
        }
        return text.substring(from, j).trim()
    }

    private companion object {
        val INIT = Regex("""(?m)^[ \t]*init[ \t]*\{""")
        val PROPERTY = Regex("""(?m)^[ \t]*(?:@[\w.:]+(?:\([^()\n]*\))?[ \t\n]+)*(?:(?:private|internal|public|protected|override|open|final|lateinit|const|abstract)[ \t]+)*(?:val|var)[ \t]+(?<name>\w+)""")
        /** A property worked out each time it is read: nothing is kept for it. */
        val GETTER = Regex("""[ \t]*(?::[^=\n]*?)?[ \t]get\(\)""")
        /** After a property's name: its type, and that a value follows. */
        val GIVEN = Regex("""[ \t]*(?::([^=\n{]*?(?:\([^()\n]*\)[^=\n{]*?)?(?:->[^=\n{]*?)?))?[ \t]*(=(?!=)|\bby\b)[ \t\n]*""")
        val WORK = Regex("""\.(launch|async|launchIn|stateIn|shareIn)\b""")
        val GOES_ON = Regex("""\n\s*(\.|\?\.|\?:)""")
        val CHARACTER = Regex("""'(\\u[0-9a-fA-F]{4}|\\.|[^'\\])'""")
    }
}
