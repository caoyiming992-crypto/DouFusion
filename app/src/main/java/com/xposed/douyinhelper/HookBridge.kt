package com.xposed.douyinhelper

import android.app.Activity
import android.content.ContextWrapper
import android.view.View
import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import android.content.ContentProviderClient
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.hhst.dydownloader.fusion.BridgeCodec
import com.hhst.dydownloader.fusion.BridgeRequest
import com.hhst.dydownloader.fusion.BridgeTransport
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal object HookBridge {
    const val PACKAGE = com.hhst.dydownloader.fusion.TargetHost.PACKAGE
    private val uri = Uri.parse("content://org.doufusion.personal.bridge/submit")
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS, ArrayBlockingQueue(8))
        .apply { allowCoreThreadTimeOut(true) }
    private lateinit var app: Context
    private var lastRefresh = -30_000L
    @Volatile private var bridgeAvailable = false
    @Volatile private var probes = 0
    @Volatile var share = true
        private set
    @Volatile var comments = true
        private set
    @Volatile private var quality = 0

    fun initialize(context: Context): Boolean {
        if (::app.isInitialized) return false
        app = context
        return true
    }

    fun startInstall(install: () -> Unit) {
        runCatching {
            worker.execute {
                try {
                    install()
                } catch (_: Exception) {
                    // Unsupported host or a failed probe leaves the host alone.
                } catch (_: LinkageError) {
                    // Some host stubs are not resolvable in the runtime class loader.
                }
            }
        }
    }

    @Volatile var modernHost = false
        private set

    fun supported(context: Context): Boolean {
        val installed = context.packageManager.getPackageInfo(PACKAGE, 0)
        val arm64 = android.os.Process.is64Bit() &&
            com.hhst.dydownloader.fusion.TargetHost.ABI in android.os.Build.SUPPORTED_64_BIT_ABIS
        modernHost = installed.versionName == com.hhst.dydownloader.fusion.TargetHost.NEXT
        return com.hhst.dydownloader.fusion.TargetHost.matches(installed.packageName,
            installed.versionName, installed.longVersionCode, arm64)
    }

    fun addProbe(bits: Int) { probes = probes or bits }

    private var refreshing: CompletableFuture<Unit>? = null

    // A setting may have changed in the companion app while the host was paused.
    // Refresh once on return to an actual comment surface, not once per action row.
    @Volatile private var commentsStale = false

    @Synchronized fun refresh(force: Boolean = false, commentSurface: Boolean = false,
                              whenReady: (() -> Unit)? = null) {
        val now = SystemClock.elapsedRealtime()
        val refreshInterval = if (bridgeAvailable) 30_000L else 2_000L
        if (!force && !(commentSurface && commentsStale) && now - lastRefresh < refreshInterval) {
            // A menu can bind many rows in one frame. Never fill the bounded submit queue
            // with callbacks waiting for the same capability read.
            if (whenReady != null) refreshing?.thenRun { main.post(whenReady) }
            return
        }
        val flags = probes
        val pending = CompletableFuture<Unit>()
        refreshing = pending
        if (whenReady != null) pending.thenRun { main.post(whenReady) }
        try {
            worker.execute {
                try {
                    runCatching {
                        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { refreshFromApp(flags) }.onFailure { bridgeAvailable = false }
                } finally {
                    synchronized(this) { if (refreshing === pending) refreshing = null }
                    pending.complete(Unit)
                }
            }
            lastRefresh = now
            commentsStale = false
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            refreshing = null
            pending.complete(Unit)
        }
    }

    private fun refreshFromApp(flags: Int) =
        BridgeTransport.withClient(app) { refreshFromApp(it, flags) }

    private fun refreshFromApp(client: ContentProviderClient, flags: Int) {
        val result = client.call("capabilities", null, Bundle().apply {
            putInt("hooks", flags)
        }) ?: throw BridgeTransport.Unavailable()
        share = result.getBoolean("share")
        comments = result.getBoolean("comments")
        quality = result.getInt("quality", 0)
        bridgeAvailable = true
    }

    private var foreground = WeakReference<Activity>(null)
    fun resumed(activity: Activity) { foreground = WeakReference(activity) }
    fun paused(activity: Activity) {
        if (foreground.get() == null || foreground.get() === activity) {
            foreground = WeakReference(null)
            commentsStale = true
        }
    }

    fun activityOf(view: View?): Activity? {
        var current: Context = view?.context ?: return null
        repeat(6) {
            (current as? Activity)?.let { return it }
            val base = (current as? ContextWrapper)?.baseContext ?: return null
            if (base === current) return null
            current = base
        }
        return null
    }

    fun submit(comment: Boolean, source: View? = null, extract: (Int) -> BridgeRequest?) {
        val clickedAt = SystemClock.elapsedRealtime()
        // The initial Activity can already be resumed when the host loader becomes available.
        val lifecycle = foreground
        val origin = activityOf(source) ?: lifecycle.get()
        val caller = WeakReference(origin)
        val visible = android.os.Build.VERSION.SDK_INT >= 35 && origin != null &&
            (source == null || (source.isShown && source.hasWindowFocus()))
        fun reportFailure(error: Throwable) {
            val reason = (error as? java.util.concurrent.CompletionException)?.cause ?: error
            when (reason) {
                is SecurityException -> {
                    bridgeAvailable = false
                    toast("DouFusion 接入授权失效，请在 DouFusion 设置中重新授权")
                }
                is BridgeTransport.Stopped -> {
                    bridgeAvailable = false
                    toast("DouFusion 已被系统停止，请手动打开一次后重试")
                }
                is BridgeTransport.NoEndpoint -> {
                    bridgeAvailable = false
                    toast("系统未接通 DouFusion，本次未提交。请检查自启动权限或打开应用后重试")
                }
                is BridgeTransport.Unavailable -> {
                    bridgeAvailable = false
                    toast("系统暂未接通 DouFusion，下载未确认受理。请打开应用检查接入状态")
                }
                is IllegalArgumentException -> toast("当前作品的媒体信息不完整，无法提交下载")
                is LinkageError -> toast("当前抖音构建的媒体接口不可用")
                else -> toast("提交下载失败，请在 DouFusion 检查兼容状态")
            }
        }
        fun attempt(chosenQuality: Int, previousResolveMs: Long, expectedMedia: String?) {
            try {
                val started = SystemClock.elapsedRealtime()
                val payload = extract(chosenQuality)
                val resolveMs = previousResolveMs + SystemClock.elapsedRealtime() - started
                if (payload == null) {
                    toast(if (comment) "未能获取当前评论的原图或实况原件，请打开原图后重试"
                          else "当前媒体没有可保存的无水印资源")
                    return
                }
                if (expectedMedia != null && payload.sourceKey() != expectedMedia) {
                    toast("当前作品已切换，请重新选择保存")
                    return
                }
                val extras = Bundle().apply {
                    putLong("clickedAtElapsedMs", clickedAt)
                    putLong("hostResolveMs", resolveMs)
                    putInt("requestedQuality", chosenQuality)
                }
                val memory = BridgeCodec.putRequest(extras, payload)
                val pending = try {
                    extras.putLong("submitAtElapsedMs", SystemClock.elapsedRealtime())
                    BridgeTransport.submit(app, extras, worker, visible)
                } catch (failure: Exception) {
                    memory?.close()
                    throw failure
                }
                val confirmation = CompletableFuture<Bundle>()
                pending.whenComplete { reply, failure ->
                    val reason = (failure as? java.util.concurrent.CompletionException)?.cause ?: failure
                    if (failure == null) confirmation.complete(reply)
                    else if (reason !is BridgeTransport.NoEndpoint || !visible)
                        confirmation.completeExceptionally(failure)
                    else main.post {
                        val activity = caller.get()
                        if (activity == null || lifecycle !== foreground ||
                            (lifecycle.get() != null && lifecycle.get() !== activity) ||
                            activity.isFinishing || activity.isDestroyed || !activity.window.decorView.isShown ||
                            SystemClock.elapsedRealtime() - clickedAt > 4_000L) {
                            confirmation.completeExceptionally(failure)
                            return@post
                        }
                        // The save gesture already selected the item. This native receiving page
                        // only exchanges an endpoint, verifies the caller and returns after admission.
                        try {
                            BridgeTransport.submitVisible(activity, extras, worker)
                                .whenComplete { result, error ->
                                    if (error == null) confirmation.complete(result)
                                    else confirmation.completeExceptionally(error)
                                }
                        } catch (_: RuntimeException) {
                            confirmation.completeExceptionally(failure)
                        }
                    }
                }
                confirmation.whenComplete { result, error ->
                    memory?.close()
                    if (error != null) {
                        reportFailure(error)
                        return@whenComplete
                    }
                    when (result.getString("failure")) {
                        "invalid_media" -> toast("当前作品的媒体地址无法提交")
                        "quality_changed" -> if (expectedMedia != null) {
                            toast("下载画质刚刚改变，请点击保存重试")
                        } else {
                            quality = result.getInt("quality", 0)
                            attempt(quality, resolveMs, payload.sourceKey())
                        }
                        "disabled" -> toast("此保存入口已在 DouFusion 中关闭")
                        "schedule_unavailable" -> toast("系统暂时无法调度下载，任务未受理")
                        null -> toast(when {
                            result.getBoolean("queued") -> "已加入 DouFusion 下载队列"
                            result.containsKey("queued") -> "未新增任务，作品已保存或正在处理"
                            else -> "DouFusion 未返回任务回执，请检查下载队列"
                        })
                        else -> toast("DouFusion 未能受理，请检查下载队列")
                    }
                }
            } catch (error: Exception) {
                reportFailure(error)
            } catch (error: LinkageError) {
                reportFailure(error)
            }
        }
        try {
            worker.execute { attempt(quality, 0, null) }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            toast("正在接收其他保存任务，请稍后重试")
        }
    }

    fun toast(text: String) { main.post { Toast.makeText(app, text, Toast.LENGTH_SHORT).show() } }
}
