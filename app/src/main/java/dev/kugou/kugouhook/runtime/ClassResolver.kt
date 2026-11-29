package dev.kugou.kugouhook.runtime

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * 对宿主 ClassLoader 的并发安全反射查找器。
 *
 * 设计取舍：**不把 DexKit 当作必需依赖。**
 *
 * 追查过的类名都是确定值，先用反射直接命中并做正负双缓存（`Missing` 哨兵），
 * 避免缺失类在高频路径或跨线程场景下重复 `Class.forName` 与重复刷 WARN。
 */
class ClassResolver(
    private val classLoader: ClassLoader,
    private val log: ModuleLog
) {

    private object Missing

    private val classCache = ConcurrentHashMap<String, Any>()
    private val methodCache = ConcurrentHashMap<String, Any>()
    private val fieldCache = ConcurrentHashMap<String, Any>()

    fun findClass(name: String): Class<*>? {
        classCache[name]?.let { return it as? Class<*> }
        val resolved = try {
            Class.forName(name, false, classLoader)
        } catch (_: ClassNotFoundException) {
            log.warn("class not found: $name")
            null
        } catch (t: Throwable) {
            log.warn("class lookup failed: $name (${t.javaClass.simpleName}: ${t.message})")
            null
        }
        val prev = classCache.putIfAbsent(name, resolved ?: Missing)
        return (prev ?: resolved) as? Class<*>
    }

    /**
     * 按名字 + 参数类型名查方法。
     *
     * 参数类型里允许出现：
     *   - 基本类型：`boolean` `int` `long` `void` …
     *   - 包装类型：`Integer` `Long` …
     *   - `java.lang.*` / `android.*` 全限定名
     *   - 宿主类全限定名
     */
    fun findMethod(className: String, methodName: String, vararg paramTypeNames: String): Method? {
        val key = "$className#$methodName(${paramTypeNames.joinToString(",")})"
        methodCache[key]?.let { return it as? Method }

        val c = findClass(className)
        if (c == null) {
            methodCache.putIfAbsent(key, Missing)
            return null
        }

        val resolved = try {
            val types = paramTypeNames.map { resolveType(it) }
            try {
                c.getDeclaredMethod(methodName, *types.toTypedArray()).also { it.isAccessible = true }
            } catch (_: NoSuchMethodException) {
                val byName = c.declaredMethods.firstOrNull { it.name == methodName }
                if (byName == null) {
                    log.warn("method not found: $key")
                } else {
                    log.warn(
                        "method signature mismatch: $key -> found " +
                            byName.parameterTypes.joinToString(",") { it.simpleName }
                    )
                    byName.isAccessible = true
                }
                byName
            }
        } catch (t: Throwable) {
            log.warn("method lookup failed: $key (${t.javaClass.simpleName})")
            null
        }

        val prev = methodCache.putIfAbsent(key, resolved ?: Missing)
        return (prev ?: resolved) as? Method
    }

    /** 按精确返回类型与参数类型查找非抽象方法。 */
    fun findExactMethod(
        owner: Class<*>,
        returnType: Class<*>,
        name: String,
        vararg params: Class<*>
    ): Method? = runCatching { owner.getDeclaredMethod(name, *params) }
        .getOrNull()
        ?.takeIf { it.returnType == returnType && !Modifier.isAbstract(it.modifiers) }
        ?.also { it.isAccessible = true }

    /** 按精确参数类型查找非抽象 void 方法。 */
    fun findExactVoid(owner: Class<*>, name: String, vararg params: Class<*>): Method? =
        findExactMethod(owner, Void.TYPE, name, *params)

    /** 在继承链上找字段（酷狗的 bean 字段常定义在父类），按 `(Class, fieldName)` 缓存。 */
    fun findField(clazz: Class<*>, fieldName: String, maxDepth: Int = 8): Field? {
        val key = "${clazz.name}#$fieldName#$maxDepth"
        fieldCache[key]?.let { return it as? Field }

        var c: Class<*>? = clazz
        var depth = 0
        var resolved: Field? = null
        while (c != null && depth < maxDepth) {
            try {
                resolved = c.getDeclaredField(fieldName).also { it.isAccessible = true }
                break
            } catch (_: NoSuchFieldException) {
                c = c.superclass
                depth++
            } catch (_: Throwable) {
                break
            }
        }
        val prev = fieldCache.putIfAbsent(key, resolved ?: Missing)
        return (prev ?: resolved) as? Field
    }

    /** 在继承链上按类名找字段，找不到时记录一次 WARN。 */
    fun findField(className: String, fieldName: String): Field? {
        val c = findClass(className) ?: return null
        val found = findField(c, fieldName)
        if (found == null) {
            log.warn("field not found: $className.$fieldName")
        }
        return found
    }

    /** 查找当前类直接声明的字段（不遍历父类），带缓存。 */
    fun findDeclaredField(clazz: Class<*>, fieldName: String): Field? {
        val key = "${clazz.name}.$fieldName"
        fieldCache[key]?.let { return it as? Field }
        val resolved = runCatching {
            clazz.getDeclaredField(fieldName).apply { isAccessible = true }
        }.getOrNull()
        val prev = fieldCache.putIfAbsent(key, resolved ?: Missing)
        return (prev ?: resolved) as? Field
    }

    /** 找某个类的所有无参 boolean 方法。 */
    fun findNoArgBooleanMethods(className: String): List<Method> {
        val c = findClass(className) ?: return emptyList()
        return c.declaredMethods.filter {
            it.parameterTypes.isEmpty() && it.returnType == java.lang.Boolean.TYPE
        }.onEach { it.isAccessible = true }
    }

    private fun resolveType(name: String): Class<*> {
        return when (name) {
            "boolean" -> java.lang.Boolean.TYPE
            "byte" -> java.lang.Byte.TYPE
            "char" -> java.lang.Character.TYPE
            "short" -> java.lang.Short.TYPE
            "int" -> java.lang.Integer.TYPE
            "long" -> java.lang.Long.TYPE
            "float" -> java.lang.Float.TYPE
            "double" -> java.lang.Double.TYPE
            "void" -> java.lang.Void.TYPE
            "Boolean" -> java.lang.Boolean::class.java
            "Integer" -> java.lang.Integer::class.java
            "Long" -> java.lang.Long::class.java
            "String" -> String::class.java
            "Object" -> Any::class.java
            else -> Class.forName(name, false, classLoader)
        }
    }
}
