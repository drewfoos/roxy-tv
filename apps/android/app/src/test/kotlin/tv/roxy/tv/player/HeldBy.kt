package tv.roxy.tv.player

import java.lang.reflect.Modifier
import java.util.IdentityHashMap

/**
 * The chain of fields from [root] to [target], if [target] can be reached that way (a test's
 * look at what an object keeps alive); null when it cannot. Weak and soft references are not
 * followed (they keep nothing alive), nor static fields, threads or class loaders.
 */
internal fun heldBy(root: Any, target: Any, maxObjects: Int = 300_000): List<String>? {
    val seen = IdentityHashMap<Any, String>()
    val queue = ArrayDeque<Pair<Any, List<String>>>()
    queue.addLast(root to listOf(root.javaClass.name))
    seen[root] = ""
    while (queue.isNotEmpty() && seen.size < maxObjects) {
        val (o, path) = queue.removeFirst()
        if (o === target) return path
        if (o is java.lang.ref.Reference<*> || o is Thread || o is ClassLoader || o is Class<*>) continue
        val kids = mutableListOf<Pair<String, Any?>>()
        if (o is Array<*>) o.forEachIndexed { i, v -> kids += "[$i]" to v }
        else {
            var c: Class<*>? = o.javaClass
            while (c != null) {
                for (f in c.declaredFields) {
                    if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    val v = runCatching { f.isAccessible = true; f.get(o) }.getOrNull()
                    kids += "${c.simpleName}.${f.name}" to v
                }
                c = c.superclass
            }
        }
        for ((name, v) in kids) {
            if (v == null || seen.containsKey(v)) continue
            seen[v] = name
            queue.addLast(v to (path + name))
        }
    }
    return null
}
