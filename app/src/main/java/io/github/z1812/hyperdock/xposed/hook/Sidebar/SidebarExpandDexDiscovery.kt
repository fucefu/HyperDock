package io.github.z1812.hyperdock.xposed.hook.Sidebar

import io.github.z1812.hyperdock.xposed.hook.DexKitHub
import org.luckypray.dexkit.query.enums.MatchType
import org.luckypray.dexkit.query.matchers.base.AccessFlagsMatcher
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Shared DexKit class cache for the sidebar hooks. */
internal object SidebarExpandDexDiscovery {
    @Volatile private var openMethod: Method? = null
    @Volatile private var openMethodResolved = false

    /**
     * 侧边栏开合的静态入口：`(sidebarWrapper, opening, x, y, Runnable, Runnable)`。
     * 名字随版本漂移，只按签名匹配；结果缓存，多个 Hook 共用同一次发现。
     *
     * 这里**不再**把宿主全部类 Class.forName 一遍：那会把几十 MB dex 里每个类都加载，
     * 在安全中心进程初始化阶段是最大的一笔开销（首开慢的主要来源之一）。
     * 改用 DexKit 按「静态 + void + 6 参」收窄，再由 [isOpenSignature] 精筛签名；
     * 第 0 个参数（wrapper）类型在各版本不稳定，因此不在 dex 层约束。
     */
    fun findOpenMethod(loader: ClassLoader): Method? {
        openMethod?.let { return it }
        // 失败也记为「已尝试」：多个 Hook 都会调用这里，不能让它们各自重扫一遍 dex。
        if (openMethodResolved) return null
        synchronized(this) {
            openMethod?.let { return it }
            if (openMethodResolved) return null
            val result = findByDexKit(loader) ?: findByScanning(loader)
            openMethod = result
            openMethodResolved = true
            return result
        }
    }

    /**
     * 主路径：DexKit 直接按方法签名查，不加载任何无关类。
     * `getMethodInstance` 对个别反编译失败的类会抛异常，这里跳过但不算定局——
     * 查不到时由 [findByScanning] 兜底，避免把「能挂上的宿主」判死。
     */
    private fun findByDexKit(loader: ClassLoader): Method? =
        DexKitHub.query(loader) { bridge ->
            bridge.findMethod {
                matcher {
                    modifiers(AccessFlagsMatcher(Modifier.STATIC, MatchType.Contains))
                    returnType("void")
                    paramCount(6)
                }
            }.mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
                .firstOrNull { isOpenSignature(it) }
        }

    /**
     * 兜底路径：只在 DexKit 没命中时执行一次（错误结果不缓存，下次还会重试）。
     * 遍历的是已加载类而非全部 dex 条目，代价远小于「把整个 dex 的类全加载一遍」。
     */
    private fun findByScanning(loader: ClassLoader): Method? =
        runCatching {
            DexKitHub.query(loader) { bridge ->
                bridge.findClass { }
                    .distinctBy { it.name }
                    .mapNotNull { data -> runCatching { data.getInstance(loader) }.getOrNull() }
            }
        }.getOrNull().orEmpty().asSequence()
            .flatMap { type -> runCatching { type.declaredMethods.asSequence() }.getOrDefault(emptySequence()) }
            .firstOrNull { isOpenSignature(it) }

    private fun isOpenSignature(method: Method): Boolean {
        val p = method.parameterTypes
        return Modifier.isStatic(method.modifiers) && method.returnType == Void.TYPE && p.size == 6 &&
            p[1] == Boolean::class.javaPrimitiveType &&
            p[2] == Float::class.javaPrimitiveType && p[3] == Float::class.javaPrimitiveType &&
            Runnable::class.java.isAssignableFrom(p[4]) && Runnable::class.java.isAssignableFrom(p[5])
    }
}
