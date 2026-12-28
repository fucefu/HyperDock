package io.github.z1812.hyperdock.xposed.hook

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageItemInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import io.github.z1812.hyperdock.log.HookContext
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 宿主「全部应用 / 快捷方式」加载的性能优化（2026-12-28 真机计时 + 反编译定位，只在 :ui 进程生效）。
 *
 * 1. `com.miui.common.g.c(pm, pkg)` 逐包调 `getPackageInfoAsUser(pkg, 0, 999)`；本机只有 user 0，
 *    每包都抛 NameNotFoundException 并打栈。改成先用一次 `getInstalledPackagesAsUser(0, 999)`
 *    批量查：结果为空时直接返回 false（与原来 catch 后返回 false 等价）；有双开包时走原方法。
 *
 * 2. `android.util.MiuiMultiWindowUtils.getFreeformSuggestionList(Context)` 每次全量重算
 *    （queryUsageStats + 遍历已装包查图标/可缩放，约 1.0–1.5s），一次展开会调两次。
 *    进程内缓存 60s；算完把列表存成快照（安装包集合 + freeform 黑名单签名 + 墙钟时间）。
 *    过期或新进程时签名一致就立刻返回快照、后台线程重算预热；签名变了同步重算。
 *
 * 3. `PackageItemInfo.loadLabel(pm)`（> `getText` > `getResourcesForApplication`）实测 360 次共
 *    1.25s，占列表循环的九成。按 `包名|labelRes|versionCode` 持久化（文件头校验 locale），
 *    命中直接返回字符串；换语言/升级包自然失效。
 *
 * 4. 诊断用的 `q1.i` / `q1.t` 计时探针已删（只在验证期存在）。
 *
 * 持久化文件是 securitycenter 自己的 SharedPreferences `hyperdock_perf_cache`；
 * 找不到宿主类/方法或取不到 Context 就跳过缓存：绝不因为缓存不可用而影响宿主。
 */
object AllAppsLoadPerfHook : BaseHook() {

    private const val TAG = "HyperDock[AllAppsPerf]"
    private const val DUAL_USER_ID = 999
    private const val CACHE_TTL_MS = 60_000L
    private const val KEY_FREEFORM = "freeform_v1"
    private const val FREEFORM_MAX_AGE_MS = 12L * 60L * 60L * 1000L

    override fun getTag(): String = TAG

    // ---- A：user 999 批量查询 ----
    private val dualLock = Any()
    @Volatile private var dualPackages: Set<String>? = null
    @Volatile private var dualPackagesAt = 0L
    @Volatile private var dualQueryResolved = false
    @Volatile private var dualQueryMethod: Method? = null
    @Volatile private var dualFastLogged = false

    // ---- B：freeform 建议列表缓存 ----
    private val freeformLock = Any()
    private var freeformList: List<String>? = null
    private var freeformAt = 0L
    private var freeformMisses = 0
    @Volatile private var freeformMethod: Method? = null
    private val freeformBypass = ThreadLocal<Boolean>()
    @Volatile private var freeformRefreshing = false
    @Volatile private var freeformRefreshes = 0
    @Volatile private var freeformDiagLogged = false

    override fun onInit(module: XposedModule, param: PackageLoadedParam) {
        val processName = runCatching { Application.getProcessName() }.getOrNull().orEmpty()
        if (!isUiProcess(param.packageName, processName)) return
        installDualUserFastPath(module, param.defaultClassLoader)
        installLabelCache(module, param.defaultClassLoader)
        installFreeformCache(module)
    }

    // ---- loadLabel 持久化缓存（探针实测：1.25s / 360 次，占剩余 1.39s 的约 90%） ----

    private const val PREFS_NAME = "hyperdock_perf_cache"
    private const val KEY_LABELS = "labels_v1"

    private val labelLock = Any()
    @Volatile private var labelCacheLoaded = false
    private var labelCache: ConcurrentHashMap<String, String>? = null
    private var labelHitCount = 0
    @Volatile private var labelSaveScheduled = false
    @Volatile private var labelDiagLogged = false
    @Volatile private var versionFieldResolved = false
    @Volatile private var versionField: Field? = null

    private fun installLabelCache(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val pi = Class.forName("android.content.pm.PackageItemInfo", false, loader)
            val ml = pi.getDeclaredMethod("loadLabel", PackageManager::class.java)
            ml.isAccessible = true
            module.hook(ml).intercept { chain ->
                val info = chain.thisObject as? ApplicationInfo
                    ?: return@intercept chain.proceed()
                val cache = ensureLabelCache(module)
                val key = if (cache != null) labelCacheKey(info) else null
                val hit = if (cache != null && key != null) cache[key] else null
                if (hit != null) {
                    val n = synchronized(labelLock) { ++labelHitCount }
                    if (n % 100 == 0) log(module, "loadLabel cache hit n=$n")
                    return@intercept hit
                }
                val result = chain.proceed()
                if (result is CharSequence && cache != null && key != null) {
                    cache[key] = result.toString()
                    scheduleLabelSave(module)
                }
                result
            }
            log(module, "hooked PackageItemInfo.loadLabel cache (persistent)")
        }.onFailure { log(module, "loadLabel cache hook failed: ${it.message}") }
    }

    /** key：包名|labelRes|versionCode —— 语言在文件头校验；版本/资源 id 变了就重新取 label。 */
    private fun labelCacheKey(info: ApplicationInfo): String? {
        val pkg = info.packageName ?: return null
        val vf = labelVersionField()
        val version = if (vf == null) 0L else runCatching { vf.getLong(info) }.getOrDefault(0L)
        return "$pkg|${info.labelRes}|$version"
    }

    private fun labelVersionField(): Field? {
        if (!versionFieldResolved) {
            synchronized(labelLock) {
                if (!versionFieldResolved) {
                    versionField = runCatching {
                        ApplicationInfo::class.java.getDeclaredField("longVersionCode")
                    }.getOrNull()
                    versionFieldResolved = true
                }
            }
        }
        return versionField
    }

    private fun ensureLabelCache(module: XposedModule): ConcurrentHashMap<String, String>? {
        if (labelCacheLoaded) return labelCache
        synchronized(labelLock) {
            if (labelCacheLoaded) return labelCache
            val ctxRes = runCatching { labelStorageContext() }
            val ctx = ctxRes.getOrNull()
            if (ctx == null) {
                if (!labelDiagLogged) {
                    labelDiagLogged = true
                    log(module, "loadLabel cache unavailable: context null err=${ctxRes.exceptionOrNull()}")
                }
                return null
            }
            val prefsRes = runCatching {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }
            val prefs = prefsRes.getOrNull()
            if (prefs == null) {
                if (!labelDiagLogged) {
                    labelDiagLogged = true
                    log(module, "loadLabel cache unavailable: prefs null err=${prefsRes.exceptionOrNull()}")
                }
                return null
            }
            if (!labelDiagLogged) {
                labelDiagLogged = true
                log(module, "loadLabel cache context: ${ctx.javaClass.name} pkg=${ctx.packageName}")
            }
            labelCacheLoaded = true
            val locale = labelLocaleTag(ctx)
            val map = ConcurrentHashMap<String, String>()
            runCatching {
                val raw = prefs.getString(KEY_LABELS, null)
                if (!raw.isNullOrEmpty()) {
                    val root = JSONObject(raw)
                    val savedLocale = root.optString("locale")
                    if (savedLocale == locale) {
                        val entries = root.optJSONObject("labels")
                        if (entries != null) {
                            val it = entries.keys()
                            while (it.hasNext()) {
                                val k = it.next()
                                map[k] = entries.getString(k)
                            }
                        }
                    } else {
                        log(module, "loadLabel cache discarded: locale $savedLocale -> $locale")
                    }
                }
            }
            labelCache = map
            log(module, "loadLabel cache ready: ${map.size} entries, locale=$locale")
            return map
        }
    }

    /**
     * 要的是 securitycenter 的 Application Context（可写它自己的共享偏好）。
     * HookContext.current() 可能在 Application 还没建好时缓存了 system context（package=android）——
     * 实测 getSharedPreferences 会抛 "No data directory found for package android"。
     * 这里按「currentApplication → ActivityThread.getApplication → HookContext」现取，并排除 android 包。
     */
    private fun labelStorageContext(): Context? {
        runCatching {
            val helper = Class.forName("android.app.AndroidAppHelper")
            helper.getMethod("currentApplication").invoke(null) as? Context
        }.getOrNull()?.let { c -> return c.applicationContext ?: c }
        runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getDeclaredMethod("currentActivityThread").invoke(null)
            at.getDeclaredMethod("getApplication").invoke(thread) as? Context
        }.getOrNull()?.let { c -> return c.applicationContext ?: c }
        val hc = runCatching { HookContext.current() }.getOrNull()
        if (hc != null && hc.packageName != "android") return hc
        return null
    }

    private fun labelLocaleTag(ctx: Context): String =
        runCatching { ctx.resources.configuration.locales.toLanguageTags() }
            .getOrElse { Locale.getDefault().toLanguageTag() }

    private fun scheduleLabelSave(module: XposedModule) {
        if (labelSaveScheduled) return
        labelSaveScheduled = true
        val t = Thread {
            runCatching { Thread.sleep(1200L) }
            labelSaveScheduled = false
            saveLabelCache(module)
        }
        t.isDaemon = true
        t.start()
    }

    private fun saveLabelCache(module: XposedModule) {
        val cache = labelCache ?: return
        val ctx = runCatching { labelStorageContext() }.getOrNull() ?: return
        runCatching {
            val entries = JSONObject()
            for ((k, v) in cache) entries.put(k, v)
            val root = JSONObject()
            root.put("locale", labelLocaleTag(ctx))
            root.put("labels", entries)
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_LABELS, root.toString()).apply()
            log(module, "loadLabel cache saved: ${cache.size} entries")
        }.onFailure { log(module, "loadLabel cache save failed: ${it.message}") }
    }

    private fun isUiProcess(packageName: String, processName: String): Boolean {
        if (processName.isEmpty()) return true
        return processName == packageName || processName == "$packageName:ui"
    }

    private fun installDualUserFastPath(module: XposedModule, loader: ClassLoader) {
        val target = runCatching { Class.forName("com.miui.common.g", false, loader) }.getOrNull()
        if (target == null) {
            log(module, "com.miui.common.g absent; dual-user fast path skipped")
            return
        }
        val method = runCatching {
            target.getDeclaredMethod("c", PackageManager::class.java, String::class.java)
        }.getOrNull()
        if (method == null) {
            log(module, "com.miui.common.g.c absent; dual-user fast path skipped")
            return
        }
        method.isAccessible = true
        module.hook(method).intercept { chain ->
            val pm = chain.args.getOrNull(0) as? PackageManager ?: return@intercept chain.proceed()
            val packages = dualUserPackages(pm)
            if (packages != null && packages.isEmpty()) {
                if (!dualFastLogged) {
                    dualFastLogged = true
                    log(module, "g.c: user $DUAL_USER_ID has no packages; returns false without exception")
                }
                return@intercept false
            }
            chain.proceed()
        }
        log(module, "hooked com.miui.common.g.c (user $DUAL_USER_ID bulk check)")
    }

    /**
     * user 999 已装的包名集合；null 表示查不了（调用方继续走原方法）。
     * 只缓存 60s，避免双开应用增删后长期拿到旧集合。
     */
    private fun dualUserPackages(pm: PackageManager): Set<String>? {
        dualPackages?.let { cached ->
            if (SystemClock.elapsedRealtime() - dualPackagesAt < CACHE_TTL_MS) return cached
        }
        synchronized(dualLock) {
            dualPackages?.let { cached ->
                if (SystemClock.elapsedRealtime() - dualPackagesAt < CACHE_TTL_MS) return cached
            }
            val method = dualPackagesQueryMethod(pm) ?: return null
            val result = try {
                val list = method.invoke(pm, 0, DUAL_USER_ID) as? List<*>
                if (list == null) {
                    null
                } else {
                    val set = HashSet<String>(list.size)
                    for (item in list) {
                        val pkg = (item as? PackageInfo)?.packageName
                        if (pkg != null) set.add(pkg)
                    }
                    set
                }
            } catch (_: Throwable) {
                null
            }
            if (result != null) {
                dualPackages = result
                dualPackagesAt = SystemClock.elapsedRealtime()
            }
            return result
        }
    }

    /** ApplicationPackageManager.getInstalledPackagesAsUser(int, int) —— 隐藏 API，沿继承链找。 */
    private fun dualPackagesQueryMethod(pm: PackageManager): Method? {
        dualQueryMethod?.let { return it }
        if (dualQueryResolved) return null
        synchronized(dualLock) {
            dualQueryMethod?.let { return it }
            if (dualQueryResolved) return null
            dualQueryResolved = true
            var type: Class<*>? = pm.javaClass
            while (type != null) {
                val candidate = runCatching {
                    type.getDeclaredMethod(
                        "getInstalledPackagesAsUser",
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                    )
                }.getOrNull()
                if (candidate != null) {
                    candidate.isAccessible = true
                    dualQueryMethod = candidate
                    return candidate
                }
                type = type.superclass
            }
            return null
        }
    }

    private fun installFreeformCache(module: XposedModule) {
        val target = runCatching { Class.forName("android.util.MiuiMultiWindowUtils") }.getOrNull()
        if (target == null) {
            log(module, "MiuiMultiWindowUtils absent; freeform cache skipped")
            return
        }
        val method = runCatching {
            target.getDeclaredMethod("getFreeformSuggestionList", Context::class.java)
        }.getOrNull()
        if (method == null) {
            log(module, "getFreeformSuggestionList absent; freeform cache skipped")
            return
        }
        method.isAccessible = true
        freeformMethod = method
        module.hook(method).intercept { chain ->
            // 后台预热线程：直接放行，由调用方处理结果，避免再次命中缓存
            if (freeformBypass.get() == true) return@intercept chain.proceed()
            val ctx = chain.args.getOrNull(0) as? Context
            val now = SystemClock.elapsedRealtime()
            val fresh = synchronized(freeformLock) {
                val list = freeformList
                if (list != null && now - freeformAt < CACHE_TTL_MS) list else null
            }
            if (fresh != null) {
                log(module, "freeform cache hit (age=${now - freeformAt}ms, size=${fresh.size})")
                return@intercept ArrayList(fresh)
            }
            // 过期/新进程：先看有没有校验通过的上次快照，有就立刻给旧列表 + 后台重算预热
            if (ctx != null) {
                val stale = loadFreeformSnapshot(module, ctx)
                if (stale != null) {
                    synchronized(freeformLock) {
                        freeformList = stale
                        freeformAt = SystemClock.elapsedRealtime()
                    }
                    log(module, "freeform stale snapshot served (size=${stale.size}); background refresh")
                    startFreeformRefresh(module, ctx)
                    return@intercept ArrayList(stale)
                }
            }
            val started = SystemClock.elapsedRealtime()
            val result = chain.proceed()
            val snapshot = (result as? List<*>)?.mapNotNull { it as? String }?.toList()
            if (snapshot != null) {
                synchronized(freeformLock) {
                    freeformList = snapshot
                    freeformAt = SystemClock.elapsedRealtime()
                    freeformMisses++
                }
                log(
                    module,
                    "freeform cache fill #$freeformMisses size=${snapshot.size} took " +
                        "${SystemClock.elapsedRealtime() - started}ms",
                )
                if (ctx != null) persistFreeformAsync(module, ctx, snapshot)
            }
            result
        }
        log(
            module,
            "hooked MiuiMultiWindowUtils.getFreeformSuggestionList persistent cache " +
                "(ttl=${CACHE_TTL_MS}ms, maxAge=${FREEFORM_MAX_AGE_MS}ms)",
        )
    }

    /**
     * 快照有效性：墙钟年龄 + 已装包集合(包名:versionCode) + 系统 freeform 黑名单。
     * 任何一项变了就失效，回到同步重算；否则复用旧列表，并让后台线程重算一遍（下次调用就是新排序）。
     */
    private fun loadFreeformSnapshot(module: XposedModule, ctx: Context): List<String>? {
        return try {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_FREEFORM, null) ?: return null
            val root = JSONObject(raw)
            val age = System.currentTimeMillis() - root.optLong("at", 0L)
            if (age < 0 || age > FREEFORM_MAX_AGE_MS) {
                log(module, "freeform snapshot expired age=${age / 1000}s")
                return null
            }
            val savedSig = root.optString("sig", "")
            val t0 = System.nanoTime()
            val curSig = freeformSignature(module, ctx)
            val sigMs = (System.nanoTime() - t0) / 1_000_000
            if (curSig == null) {
                if (!freeformDiagLogged) {
                    freeformDiagLogged = true
                    log(module, "freeform signature unavailable")
                }
                return null
            }
            if (savedSig != curSig) {
                log(module, "freeform snapshot invalidated sig $savedSig -> $curSig (sig ${sigMs}ms)")
                return null
            }
            val arr = root.optJSONArray("list") ?: return null
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) list.add(arr.getString(i))
            log(module, "freeform snapshot valid age=${age / 1000}s size=${list.size} sigTook=${sigMs}ms")
            list
        } catch (t: Throwable) {
            log(module, "freeform snapshot read failed: ${t.message}")
            null
        }
    }

    /** 包集合 + 系统 freeform 黑名单的稳定签名（排序后拼 hash）；任何一步失败就返回 null（放弃复用）。 */
    private fun freeformSignature(module: XposedModule, ctx: Context): String? {
        return try {
            val apps = ctx.packageManager.getInstalledApplications(0)
            val parts = ArrayList<String>(apps.size)
            val vf = labelVersionField()
            for (ai in apps) {
                val v = if (vf == null) 0L else runCatching { vf.getLong(ai) }.getOrDefault(0L)
                parts.add("${ai.packageName}:$v")
            }
            parts.sort()
            var hash = 1125899906842597L
            for (p in parts) hash = 31 * hash + p.hashCode()
            var blackCount = -1
            val black = runCatching {
                val am = ctx.getSystemService(Context.ACTIVITY_SERVICE)
                @Suppress("UNCHECKED_CAST")
                am.javaClass.getMethod("getFreeformBlackList").invoke(am) as? List<String>
            }.getOrNull()
            if (black != null) {
                val sorted = black.sorted()
                blackCount = sorted.size
                for (b in sorted) hash = 31 * hash + b.hashCode()
            } else if (!freeformDiagLogged) {
                freeformDiagLogged = true
                log(module, "freeform blacklist unavailable in signature")
            }
            "$hash:${parts.size}:$blackCount"
        } catch (t: Throwable) {
            null
        }
    }

    private fun startFreeformRefresh(module: XposedModule, ctx: Context) {
        synchronized(freeformLock) {
            if (freeformRefreshing) return
            freeformRefreshing = true
        }
        val t = Thread {
            try {
                val method = freeformMethod ?: return@Thread
                freeformBypass.set(true)
                val started = SystemClock.elapsedRealtime()
                val result = method.invoke(null, ctx) as? List<*>
                val list = result?.mapNotNull { it as? String }?.toList()
                if (list != null) {
                    synchronized(freeformLock) {
                        freeformList = list
                        freeformAt = SystemClock.elapsedRealtime()
                        freeformRefreshes++
                    }
                    log(
                        module,
                        "freeform background refresh #$freeformRefreshes size=${list.size} took " +
                            "${SystemClock.elapsedRealtime() - started}ms",
                    )
                    writeFreeformSnapshot(module, ctx, list)
                }
            } catch (t: Throwable) {
                log(module, "freeform background refresh failed: ${t.message}")
            } finally {
                freeformBypass.remove()
                synchronized(freeformLock) { freeformRefreshing = false }
            }
        }
        t.isDaemon = true
        t.start()
    }

    private fun persistFreeformAsync(module: XposedModule, ctx: Context, list: List<String>) {
        val t = Thread { writeFreeformSnapshot(module, ctx, list) }
        t.isDaemon = true
        t.start()
    }

    private fun writeFreeformSnapshot(module: XposedModule, ctx: Context, list: List<String>) {
        try {
            val sig = freeformSignature(module, ctx) ?: run {
                log(module, "freeform snapshot not saved: signature unavailable")
                return
            }
            val arr = JSONArray()
            for (s in list) arr.put(s)
            val root = JSONObject()
            root.put("at", System.currentTimeMillis())
            root.put("sig", sig)
            root.put("list", arr)
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_FREEFORM, root.toString()).apply()
            log(module, "freeform snapshot saved size=${list.size} sig=$sig")
        } catch (t: Throwable) {
            log(module, "freeform snapshot save failed: ${t.message}")
        }
    }
}
