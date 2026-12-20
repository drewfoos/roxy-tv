package tv.roxy.tv.player

import dev.jdtech.mpv.MPVLib
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.zip.ZipFile

/**
 * The tests' stand-in for the player library's class (src/test/.../dev/jdtech/mpv/MPVLib.kt)
 * has every method the real one has, with the same shape: the player is compiled against the
 * AAR's class and run in tests against the stand-in, so a method one has and the other lacks
 * would pass every test and fail on a device. The real class is read out of the AAR here as
 * a file (never loaded: its first use loads native code). When the library gains a method,
 * add it to the stand-in.
 */
class MpvStandInTest {
    private val aar: File = Regex("""implementation\(files\("(libs/libmpv-roxy-[^"]+\.aar)"\)\)""")
        .find(File("build.gradle.kts").readText())!!.groupValues[1].let(::File)

    /** The AAR's classes of the library's package, by name. */
    private val real: Map<String, ByteArray> by lazy {
        val jar = File.createTempFile("classes", ".jar").apply { deleteOnExit() }
        ZipFile(aar).use { zip -> jar.writeBytes(zip.getInputStream(zip.getEntry("classes.jar")).readBytes()) }
        ZipFile(jar).use { zip ->
            zip.entries().asSequence().filter { it.name.startsWith("dev/jdtech/mpv/") && it.name.endsWith(".class") }
                .associate { it.name.removeSuffix(".class").replace('/', '.') to zip.getInputStream(it).readBytes() }
        }
    }

    /** A class file's public methods ("name(descriptor)", static ones marked) and its int constants. */
    private class ClassFile(bytes: ByteArray) {
        val methods = mutableSetOf<String>()
        val constants = mutableMapOf<String, Int>()

        init {
            val d = DataInputStream(ByteArrayInputStream(bytes))
            check(d.readInt() == 0xCAFEBABE.toInt()) { "not a class file" }
            d.readUnsignedShort(); d.readUnsignedShort()
            val count = d.readUnsignedShort()
            val pool = arrayOfNulls<Any>(count)
            var i = 1
            while (i < count) {
                when (val tag = d.readUnsignedByte()) {
                    1 -> pool[i] = d.readUTF()
                    3 -> pool[i] = d.readInt()
                    4 -> d.readFloat()
                    5, 6 -> { d.readLong(); i++ }
                    7, 8, 16, 19, 20 -> d.readUnsignedShort()
                    9, 10, 11, 12, 17, 18 -> { d.readUnsignedShort(); d.readUnsignedShort() }
                    15 -> { d.readUnsignedByte(); d.readUnsignedShort() }
                    else -> error("constant of kind $tag")
                }
                i++
            }
            d.readUnsignedShort(); d.readUnsignedShort(); d.readUnsignedShort()
            repeat(d.readUnsignedShort()) { d.readUnsignedShort() }
            // Fields: the int constants (a ConstantValue attribute names their value).
            repeat(d.readUnsignedShort()) {
                d.readUnsignedShort()
                val name = pool[d.readUnsignedShort()] as String
                d.readUnsignedShort()
                repeat(d.readUnsignedShort()) {
                    val attribute = pool[d.readUnsignedShort()] as String
                    val length = d.readInt()
                    if (attribute == "ConstantValue") (pool[d.readUnsignedShort()] as? Int)?.let { constants[name] = it } else d.skipBytes(length)
                }
            }
            repeat(d.readUnsignedShort()) {
                val access = d.readUnsignedShort()
                val name = pool[d.readUnsignedShort()] as String
                val descriptor = pool[d.readUnsignedShort()] as String
                repeat(d.readUnsignedShort()) { d.readUnsignedShort(); d.skipBytes(d.readInt()) }
                val public = access and 0x0001 != 0 && access and 0x1000 == 0
                if (public && !name.startsWith("<")) methods += (if (access and 0x0008 != 0) "static " else "") + name + descriptor
            }
        }
    }

    private fun descriptor(c: Class<*>): String = when {
        c.isArray -> "[" + descriptor(c.componentType)
        c == Void.TYPE -> "V"; c == Int::class.javaPrimitiveType -> "I"; c == Long::class.javaPrimitiveType -> "J"
        c == Double::class.javaPrimitiveType -> "D"; c == Boolean::class.javaPrimitiveType -> "Z"; c == Float::class.javaPrimitiveType -> "F"
        c.isPrimitive -> error("primitive $c")
        else -> "L" + c.name.replace('.', '/') + ";"
    }

    private fun shape(m: Method) = (if (Modifier.isStatic(m.modifiers)) "static " else "") + m.name +
        m.parameterTypes.joinToString("", "(", ")") { descriptor(it) } + descriptor(m.returnType)

    private fun ours(name: String) = Class.forName(name).declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map(::shape).toSet()

    @Test fun theStandInHasEveryMethodOfTheLibrarysClass() {
        for (name in listOf("dev.jdtech.mpv.MPVLib", "dev.jdtech.mpv.MPVLib\$EventObserver", "dev.jdtech.mpv.MPVLib\$LogObserver")) {
            val theirs = ClassFile(real.getValue(name)).methods
            assertTrue("the AAR's $name was read", theirs.isNotEmpty())
            assertEquals("methods of the AAR's $name that the tests' stand-in lacks", emptySet<String>(), theirs - ours(name))
        }
        assertTrue("the stand-in is the class the tests run", MPVLib::class.java.declaredFields.any { it.name == "calls" })
    }

    // The numbers the player passes and compares: mpv's formats, events and log levels.
    @Test fun theStandInsNumbersAreTheLibrarys() {
        for (name in listOf("MpvFormat", "MpvEvent", "MpvLogLevel")) {
            val theirs = ClassFile(real.getValue("dev.jdtech.mpv.MPVLib\$$name")).constants
            assertTrue("the AAR's $name was read", theirs.size > 5)
            val ours = Class.forName("dev.jdtech.mpv.MPVLib\$$name").declaredFields.filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
                .associate { it.isAccessible = true; it.name to it.getInt(null) }
            assertEquals("the numbers of $name", theirs, ours.filterKeys { it in theirs })
        }
    }
}
