package com.xposed.douyinhelper.hook

import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/** Only inspect the supplied panel model. Never traverse contexts, views or collections. */
internal object Host416 {
    private val fields = ConcurrentHashMap<Class<*>, List<Field>>()

    private fun local(type: Class<*>) = type.name.startsWith("X.") ||
        type.name.startsWith("com.ss.android.ugc.aweme.") || type.name.startsWith("com.ss.ugc.aweme.")

    private fun links(type: Class<*>) = fields.computeIfAbsent(type) {
        generateSequence<Class<*>>(it) { c -> c.superclass }.takeWhile(::local)
            .flatMap { c -> c.declaredFields.asSequence() }
            .filter { f -> !Modifier.isStatic(f.modifiers) && !f.isSynthetic &&
                local(f.type) && !android.view.View::class.java.isAssignableFrom(f.type) &&
                !android.content.Context::class.java.isAssignableFrom(f.type) }
            .onEach { f -> f.isAccessible = true }.toList()
    }

    fun post(root: Any?): Any? {
        if (root == null) return null
        val seen = IdentityHashMap<Any, Boolean>()
        val queue = ArrayDeque<Pair<Any, Int>>()
        queue.add(root to 0)
        var found: Any? = null
        var id = ""
        var budget = 100
        while (queue.isNotEmpty()) {
            val (item, depth) = queue.removeFirst()
            if (seen.put(item, true) != null) continue
            if (seen.size > 32) return null
            if (HostModels.isPost(item)) {
                val key = HostModels.stablePostId(item)
                if (key.isBlank() || (found != null && key != id)) return null
                found = item
                id = key
            } else if (depth < 3) {
                for (field in links(item.javaClass)) {
                    if (--budget < 0) return null
                    field.get(item)?.let { queue.add(it to depth + 1) }
                }
            }
        }
        return found
    }
}
