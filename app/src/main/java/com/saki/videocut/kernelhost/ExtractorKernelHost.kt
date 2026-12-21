package com.saki.videocut.kernelhost

import android.content.Context
import com.saki.videocut.BuildConfig
import com.saki.videocut.kernel.api.ExtractorKernel
import com.saki.videocut.kernel.api.KernelApi
import com.saki.videocut.kernel.impl.DownloadKernelImpl

/** 给 UI / VM 的内核状态快照。warning 为内部码：active_invalid / pending_invalid。 */
data class KernelHostState(
    val builtinVersionName: String,
    val builtinVersionCode: Int,
    val activeVersionName: String,
    val activeVersionCode: Int,
    val usingUpdated: Boolean,
    val pendingVersionName: String?,
    val pendingVersionCode: Int?,
    val warning: String?
)

/**
 * 下载解析内核宿主：
 * - 启动时校验并加载 active，尝试把已校验的 pending 激活；
 * - 运行中 `currentKernel()` 返回当前内核（更新版优先，否则内置）；
 * - App 升级后内置版本追平 / 超过更新版本时丢弃更新；
 * - 任何坏包 / 找不到类 / 版本不符都回退内置，不阻塞解析。
 */
object ExtractorKernelHost {
    private val lock = Any()

    @Volatile private var builtin: ExtractorKernel? = null
    @Volatile private var active: ExtractorKernel? = null
    @Volatile private var hostState: KernelHostState = KernelHostState("", 0, "", 0, false, null, null, null)
    private var store: KernelStore? = null

    fun builtinKernel(): ExtractorKernel {
        builtin?.let { return it }
        synchronized(lock) {
            builtin?.let { return it }
            val k = DownloadKernelImpl()
            builtin = k
            if (hostState.builtinVersionCode == 0) {
                hostState = KernelHostState(k.versionName, k.versionCode, k.versionName, k.versionCode, false, null, null, null)
            }
            return k
        }
    }

    fun currentKernel(): ExtractorKernel = active ?: builtinKernel()

    fun state(): KernelHostState = hostState

    /** 启动 / 首次初始化：校验 active、激活合法 pending、清理旧版本。同步执行，注意放到 IO 线程。 */
    fun prepare(context: Context): KernelHostState = synchronized(lock) {
        val app = context.applicationContext
        val st = KernelStore(app).also { store = it }
        val b = builtinKernel()
        val builtinCode = b.versionCode
        var warning: String? = null

        val aCode = st.activeCode
        if (aCode > 0) {
            if (aCode <= builtinCode) {
                // App 升级后自带的内核已经不旧于更新版：丢弃更新
                st.activeCode = 0
                st.deleteVersion(aCode)
                active = null
            } else {
                val loaded = loadAndValidate(app, st, aCode)
                if (loaded == null) {
                    st.activeCode = 0
                    st.deleteVersion(aCode)
                    active = null
                    warning = "active_invalid"
                } else {
                    active = loaded
                }
            }
        }

        val pCode = st.pendingCode
        if (pCode > 0) {
            val maxActive = maxOf(builtinCode, active?.versionCode ?: 0)
            val loaded = if (pCode > maxActive) loadAndValidate(app, st, pCode) else null
            if (loaded == null) {
                st.pendingCode = 0
                st.deleteVersion(pCode)
                if (warning == null) warning = "pending_invalid"
            } else {
                active = loaded
                st.activeCode = pCode
                st.pendingCode = 0
            }
        }

        st.cleanupExcept(st.activeCode, st.pendingCode, st.badCode)
        hostState = buildState(st, b, warning)
        hostState
    }

    /** 下载并校验写入 pending 的版本立即切换生效；失败则删掉待生效包并返回 null。 */
    fun activatePending(context: Context): KernelHostState? = synchronized(lock) {
        val app = context.applicationContext
        val st = store ?: KernelStore(app).also { store = it }
        val code = st.pendingCode
        if (code <= 0) return null
        val b = builtinKernel()
        val loaded = if (code > maxOf(b.versionCode, active?.versionCode ?: 0)) loadAndValidate(app, st, code) else null
        if (loaded == null) {
            st.pendingCode = 0
            st.deleteVersion(code)
            hostState = buildState(st, b, "pending_invalid")
            return null
        }
        active = loaded
        st.activeCode = code
        st.pendingCode = 0
        // 旧版本目录留到下次启动再清：正在进行的解析可能还持有旧内核实例，别当场删它的 DEX
        hostState = buildState(st, b, null)
        hostState
    }

    /** 恢复为内置版本：立即切回内置并清掉已下载的更新。 */
    fun resetToBuiltin(context: Context): KernelHostState = synchronized(lock) {
        val app = context.applicationContext
        val st = store ?: KernelStore(app).also { store = it }
        active = null
        st.activeCode = 0
        st.pendingCode = 0
        st.badCode = 0
        st.cleanupExcept()
        hostState = buildState(st, builtinKernel(), null)
        hostState
    }

    /** 仅重新读取 pending / active 元数据（下载完成写入 pending 后调用），不重新加载 DEX。 */
    fun refreshState(): KernelHostState = synchronized(lock) {
        val st = store ?: return hostState
        hostState = buildState(st, builtinKernel(), hostState.warning)
        hostState
    }

    private fun loadAndValidate(context: Context, st: KernelStore, code: Int): ExtractorKernel? {
        val manifest = st.readManifest(code) ?: return null
        if (manifest.versionCode != code) return null
        if (manifest.apiVersion != KernelApi.API_VERSION) return null
        if (manifest.minAppVersionCode > BuildConfig.VERSION_CODE) return null
        val apk = st.apkFile(code)
        if (!apk.isFile) return null
        if (apk.length() != manifest.size) return null
        if (!KernelLoader.sha256Hex(apk).equals(manifest.sha256, ignoreCase = true)) return null
        if (!KernelLoader.verifyApkSignature(context, apk)) return null
        val kernel = try {
            KernelLoader.load(context, apk)
        } catch (_: Throwable) {
            return null
        }
        if (kernel.versionCode != manifest.versionCode || kernel.versionName != manifest.versionName) return null
        return kernel
    }

    private fun buildState(st: KernelStore, b: ExtractorKernel, warning: String?): KernelHostState {
        val a = active ?: b
        val pendingMeta = st.pendingCode.takeIf { it > 0 }?.let { st.readManifest(it) }
        return KernelHostState(
            builtinVersionName = b.versionName,
            builtinVersionCode = b.versionCode,
            activeVersionName = a.versionName,
            activeVersionCode = a.versionCode,
            usingUpdated = active != null,
            pendingVersionName = pendingMeta?.versionName,
            pendingVersionCode = pendingMeta?.versionCode,
            warning = warning
        )
    }
}
