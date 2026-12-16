package com.xposed.douyinhelper.hook

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.xposed.douyinhelper.HookBridge
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/** Comment media is scoped to a native image action or the current comment photo browser. */
class SelectedCommentHook {
    private val browserPosts = WeakHashMap<Any, WeakReference<Any>>()
    private val fieldsByType = ConcurrentHashMap<Class<*>, ConcurrentHashMap<Class<*>, List<Field>>>()
    private var menu = false
    private var browser = false
    val installed get() = menu && browser

    fun install(loader: ClassLoader): Int {
        if (!menu) menu = runCatching { installImageMenu(loader) }.getOrDefault(false)
        if (!browser) browser = runCatching { installBrowser(loader) }.getOrDefault(false)
        return if (menu || browser) 2 else 0
    }

    private fun installImageMenu(loader: ClassLoader): Boolean {
        val presenter = Class.forName("com.ss.android.ugc.aweme.comment.ui.longpress.CommentLongPressItemPresenter",
            false, loader)
        val qModel = Class.forName("com.ss.android.ugc.aweme.kiwi.model.QModel", false, loader)
        val imageAction = Class.forName(
            "com.ss.android.ugc.aweme.comment.manager.longclickaction.actions.SaveImageActionItem", false, loader)
        val bind = presenter.getDeclaredMethod("onBind", qModel)
        if (bind.returnType != Void.TYPE) return false
        XposedBridge.hookMethod(bind, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable() || !mainThread()) return
                runCatching {
                    val owner = param.thisObject ?: return
                    val model = param.args.firstOrNull() ?: return
                    val action = compatibleFields(model.javaClass, Map::class.java)
                        .firstNotNullOfOrNull { field ->
                            runCatching { (field.get(model) as? Map<*, *>)?.get(owner) }.getOrNull()
                                ?.takeIf(imageAction::isInstance)
                        } ?: return
                    HookBridge.refresh()
                    if (!HookBridge.comments) return
                    val params = HostModels.value(action, "k") ?: return
                    val comment = HostModels.value(params, "LJIIIIZZ")?.takeIf(HostModels::isComment) ?: return
                    val workId = (HostModels.value(params, "LJIIIZ") as? String).orEmpty()
                    val row = HostModels.value(owner, "getView", "view") as? View ?: return
                    val activity = HostModels.value(params, "LJFF") as? Activity ?: activityOf(row.context)
                    val boundPage = activity?.window?.decorView?.let(::visibleBrowserPage)
                    row.post {
                        runCatching {
                            if (!row.isAttachedToWindow || !row.isShown || !HookBridge.comments) return@runCatching
                            val list = row.parent as? LinearLayout ?: return@runCatching
                            if (list.orientation != LinearLayout.VERTICAL) return@runCatching
                            val existing = (list.findViewWithTag<View>(COMMENT_SAVE) as? TextView)
                                ?.takeIf { it.parent === list }
                            val save = existing ?: button(list).also { list.addView(it, list.indexOfChild(row) + 1) }
                            save.setOnClickListener {
                                val visiblePage = activity?.window?.decorView?.let(::visibleBrowserPage)
                                val page = visiblePage ?: boundPage
                                HookBridge.submit(true) {
                                    HostModels.comment(comment, null, workId,
                                        page?.first ?: -1, page?.second ?: -1)
                                }
                            }
                        }
                    }
                }
            }
        })
        return true
    }

    private fun installBrowser(loader: ClassLoader): Boolean {
        val observer = Class.forName("com.ss.android.ugc.aweme.commentfeed.CommentFeedFragmentObserver",
            false, loader)
        val toolbar = Class.forName("com.ss.android.ugc.aweme.commentfeed.uimodule.fragment.CommentFeedTopUIModule",
            false, loader)
        val aweme = Class.forName("com.ss.android.ugc.aweme.feed.model.Aweme", false, loader)
        val fragment = Class.forName("androidx.fragment.app.Fragment", false, loader)
        val fragmentManager = Class.forName("androidx.fragment.app.FragmentManager", false, loader)
        val findFragment = fragmentManager.getMethod("findFragment", View::class.java)
        val methods = observer.declaredMethods.filter {
            !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
                it.parameterTypes.contentEquals(arrayOf(aweme))
        }
        val constructors = toolbar.declaredConstructors.filter {
            it.parameterTypes.firstOrNull()?.let(ViewGroup::class.java::isAssignableFrom) == true
        }
        if (methods.isEmpty() || constructors.isEmpty()) return false
        val installed = mutableListOf<XC_MethodHook.Unhook>()
        try {
            for (method in methods) {
                installed += XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable() || !mainThread()) return
                        runCatching {
                            val model = param.args.firstOrNull() ?: return
                            val observerOwner = param.thisObject ?: return
                            val owner = compatibleFields(observerOwner.javaClass, fragment).firstNotNullOfOrNull {
                                runCatching { it.get(observerOwner) }.getOrNull()
                            } ?: compatibleFields(observerOwner.javaClass, View::class.java).firstNotNullOfOrNull {
                                runCatching { findFragment.invoke(null, it.get(observerOwner)) }.getOrNull()
                            } ?: return
                            browserPosts[owner] = WeakReference(model)
                        }
                    }
                })
            }
            for (constructor in constructors) {
                installed += XposedBridge.hookMethod(constructor, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable() || !mainThread()) return
                        runCatching {
                            val top = param.args.firstOrNull() as? FrameLayout ?: return
                            HookBridge.refresh()
                            if (!HookBridge.comments) return
                            top.post {
                                runCatching {
                                    if (!top.isAttachedToWindow || !HookBridge.comments ||
                                        top.findViewWithTag<View>(COMMENT_SAVE) != null) return@runCatching
                                    val owner = findFragment.invoke(null, top) ?: return@runCatching
                                    val ownerRef = WeakReference(owner)
                                    val save = button(top).apply {
                                        setOnClickListener {
                                            runCatching {
                                                val active = ownerRef.get() ?: return@runCatching
                                                val displayed = browserPosts[active]?.get() ?: return@runCatching
                                                val comment = HostModels.value(displayed,
                                                    "getCommentFeedOuterComment", "commentFeedOuterComment")
                                                    ?.takeIf(HostModels::isComment) ?: return@runCatching
                                                val root = HostModels.value(active, "getView") as? View
                                                val page = root?.let(::visibleBrowserPage)
                                                val workId = HostModels.stablePostId(displayed)
                                                HookBridge.submit(true) {
                                                    HostModels.comment(comment, null, workId,
                                                        page?.first ?: -1, page?.second ?: -1)
                                                }
                                            }
                                        }
                                    }
                                    val place = FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP)
                                    place.marginEnd = (12 * top.resources.displayMetrics.density).toInt()
                                    top.addView(save, place)
                                }
                            }
                        }
                    }
                })
            }
        } catch (failed: Throwable) {
            installed.forEach { runCatching { it.unhook() } }
            return false
        }
        return true
    }

    private fun compatibleFields(type: Class<*>, target: Class<*>): List<Field> {
        val cache = fieldsByType.computeIfAbsent(type) { ConcurrentHashMap() }
        return cache.computeIfAbsent(target) {
            generateSequence<Class<*>>(type) { it.superclass }.takeWhile { it != Any::class.java }
                .flatMap { it.declaredFields.asSequence() }
                .filter { !Modifier.isStatic(it.modifiers) && target.isAssignableFrom(it.type) }
                .take(12).mapNotNull { runCatching { it.apply { isAccessible = true } }.getOrNull() }.toList()
        }
    }

    private fun activityOf(context: Context): Activity? {
        var current = context
        repeat(6) {
            (current as? Activity)?.let { return it }
            val inner = (current as? ContextWrapper)?.baseContext ?: return null
            if (inner === current) return null
            current = inner
        }
        return null
    }

    @android.annotation.SuppressLint("ResourceType") // This ID belongs to the fixed host APK.
    private fun visibleBrowserPage(view: View): Pair<Int, Int>? {
        val indicator = view.findViewById<View>(0x7f0a8773) as? TextView
        if (indicator?.isShown == true) CommentPage.parse(indicator.text)?.let { return it }
        val queue = ArrayDeque<View>()
        queue.add(view)
        var page: Pair<Int, Int>? = null
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 110) {
            val current = queue.removeFirst()
            if (!current.isShown) continue
            val candidate = CommentPage.parse((current as? TextView)?.text)
                ?: CommentPage.parse(current.contentDescription)
            if (candidate != null) {
                if (page != null && page != candidate) return null
                page = candidate
            }
            if (current is ViewGroup) for (i in 0 until minOf(current.childCount, 16)) {
                queue.add(current.getChildAt(i))
            }
        }
        return page
    }

    private fun button(parent: ViewGroup): TextView = TextView(parent.context).apply {
        tag = COMMENT_SAVE
        text = "DouFusion 保存"
        textSize = 15f
        gravity = Gravity.CENTER
        val scale = resources.displayMetrics.density
        setPadding((12 * scale).toInt(), (10 * scale).toInt(), (12 * scale).toInt(), (10 * scale).toInt())
        val ripple = android.util.TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true) &&
            ripple.resourceId != 0) setBackgroundResource(ripple.resourceId)
        isFocusable = true
    }

    private fun mainThread() = Looper.myLooper() == Looper.getMainLooper()

    private companion object {
        const val COMMENT_SAVE = "doufusion_comment_save"
    }
}
