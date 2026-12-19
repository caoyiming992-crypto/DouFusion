package com.xposed.douyinhelper.hook

import android.app.AlertDialog
import android.widget.RelativeLayout
import android.content.Context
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
    private val bindings = WeakHashMap<View, WeakReference<Binding>>()
    private class Displayed(comment: Any, val work: String) {
        val picture = WeakReference(comment)
    }
    private val browserPosts = WeakHashMap<Any, Displayed>()
    private val toolbars = WeakHashMap<ViewGroup, WeakReference<Binding>>()
    private val fieldsByType = ConcurrentHashMap<Class<*>, ConcurrentHashMap<Class<*>, List<Field>>>()
    private var menu = false
    private var browser = false
    val installed get() = menu && browser

    fun install(loader: ClassLoader): Int {
        if (!menu) menu = runCatching { installImageMenu(loader) }.getOrDefault(false)
        if (!browser) browser = runCatching { installBrowser(loader) }.getOrDefault(false)
        return if (menu || browser) 2 else 0
    }

    fun refreshVisible() {
        if (bindings.keys.none { it.isShown }) return
        HookBridge.refresh(commentSurface = true) {
            for (binding in bindings.values) binding.get()?.schedule()
        }
    }

    private class Target(val comment: Any, val work: String, val pageRoot: View? = null)
    @android.annotation.SuppressLint("AppCompatCustomView") // The host owns the theme and widget resources.
    private class Save(context: Context) : TextView(context) {
        var anchor: View? = null
        var preferred = false
        var comment: Any? = null
    }

    /** Only the presenting row or toolbar owns the binding. No activity is retained across menus. */
    private inner class Binding(val anchor: View, val toolbar: Boolean, val preferred: Boolean,
                                val read: () -> Target?) :
        View.OnAttachStateChangeListener, View.OnLayoutChangeListener, Runnable {
        private var active = true
        private var posted = false
        private var mounted: Save? = null
        private var group: LinearLayout? = null
        private var visible = false

        // GONE removes the native row from layout. It cannot notify its own layout listener.
        // Observe only its menu while attached and react only to a real visibility change.
        private fun observe(parent: LinearLayout?) {
            if (group === parent) return
            group?.removeOnLayoutChangeListener(this)
            group = parent
            parent?.addOnLayoutChangeListener(this)
        }

        private fun rowVisible(): Boolean {
            if (anchor.visibility != View.VISIBLE) return false
            val menu = group ?: return true
            var node = anchor.parent
            while (node !== menu) {
                if (node !is View || node.visibility != View.VISIBLE) return false
                node = node.parent
            }
            return true
        }

        fun start() {
            if (toolbar) toolbars[anchor as ViewGroup] = WeakReference(this)
            bindings[anchor] = WeakReference(this)
            anchor.addOnAttachStateChangeListener(this)
            anchor.addOnLayoutChangeListener(this)
            schedule()
        }

        fun release() {
            active = false
            anchor.removeOnAttachStateChangeListener(this)
            anchor.removeOnLayoutChangeListener(this)
            observe(null)
            anchor.removeCallbacks(this)
            clear()
        }

        private fun clear() {
            val old = mounted
            mounted = null
            if (old == null || old.anchor !== anchor) return
            old.setOnClickListener(null)
            old.visibility = View.GONE
            old.comment = null
            old.anchor = null
            // Removing/rebinding the preferred native action must not strand the other
            // visible rows that share this exact menu. Re-read their current models.
            val menu = old.parent as? LinearLayout ?: return
            if (!toolbar && HookBridge.comments) {
                for (ref in bindings.values) {
                    val peer = ref.get() ?: continue
                    if (peer !== this && peer.group === menu) peer.schedule()
                }
            }
        }

        override fun onViewDetachedFromWindow(v: View) {
            observe(null)
            anchor.removeCallbacks(this)
            posted = false
            visible = false
            clear()
        }

        override fun onViewAttachedToWindow(v: View) = schedule()
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
            oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
            if (visible != rowVisible() || (v === anchor && mounted?.parent == null) ||
                (v === group && mounted?.let { it.parent !== group } == true)) schedule()
        }

        fun schedule() {
            if (active && !posted && anchor.isAttachedToWindow) posted = anchor.post(this)
        }

        // A fallback comment row can be reused before the previous one is detached.
        // Resolve that ambiguity only on a user's tap and only within this menu.
        private fun selected(): Target? {
            val target = read() ?: return null
            val menu = group ?: return target
            for (entry in bindings.values) {
                val peer = entry.get() ?: continue
                if (peer === this || peer.group !== menu || !peer.active ||
                    preferred && !peer.preferred || !peer.anchor.isShown) continue
                val other = peer.read() ?: continue
                if (other.comment === target.comment || HostModels.commentImageCount(other.comment) == 0) continue
                if (HostModels.commentId(other.comment) != HostModels.commentId(target.comment) ||
                    HostModels.commentWorkId(other.comment, other.work) !=
                    HostModels.commentWorkId(target.comment, target.work)) return null
            }
            return target
        }

        override fun run() {
            posted = false
            if (!active || !anchor.isAttachedToWindow) return
            runCatching {
                val (parent, index) = if (toolbar) (anchor as ViewGroup) to -1
                    else menuContainer(anchor) ?: return clear()
                if (!toolbar) observe(parent as LinearLayout)
                val appeared = !visible
                visible = rowVisible()
                if (visible && appeared) HookBridge.refresh(commentSurface = true) { schedule() }
                if (!HookBridge.comments || !visible) return clear()
                val target = read() ?: return clear()
                if (HostModels.commentImageCount(target.comment) == 0) return clear()
                val existing = (0 until parent.childCount).firstNotNullOfOrNull { parent.getChildAt(it) as? Save }
                if (existing != null && existing.anchor !== anchor && existing.anchor?.isShown == true) {
                    // A delayed fallback row must not steal a visible native image action.
                    if (existing.preferred && !preferred) return
                    if (existing.preferred == preferred && existing.comment === target.comment) return
                }
                val save = existing ?: button(parent).also {
                    if (toolbar) addToToolbar(parent, it) else parent.addView(it, index)
                }
                if (mounted !== save) clear()
                mounted = save
                save.anchor = anchor
                save.comment = target.comment
                save.preferred = preferred
                save.visibility = View.VISIBLE
                save.setOnClickListener {
                    runCatching {
                        val current = selected()
                        if (!active || !HookBridge.comments || current == null ||
                            save.anchor !== anchor || !anchor.isShown || current.comment !== save.comment) {
                            schedule()
                            HookBridge.toast("评论已切换，请在当前图片上重新保存")
                        } else choose(save, current, ::selected)
                    }.onFailure { HookBridge.toast("无法读取当前评论图片，请重新打开图片") }
                }
            }.onFailure { clear() }
        }
    }

    private fun menuContainer(view: View): Pair<LinearLayout, Int>? {
        var child = view
        repeat(4) {
            val parent = child.parent
            if (parent is LinearLayout && parent.orientation == LinearLayout.VERTICAL)
                return parent to (parent.indexOfChild(child) + 1)
            if (parent !is FrameLayout && parent !is LinearLayout && parent !is RelativeLayout) return null
            child = parent as View
        }
        return null
    }

    private fun addToToolbar(top: ViewGroup, save: View) {
        val place = when (top) {
            is LinearLayout -> LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_VERTICAL }
            is RelativeLayout -> RelativeLayout.LayoutParams(-2, -2).apply {
                addRule(RelativeLayout.ALIGN_PARENT_END)
            }
            else -> FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP)
        }
        place.marginEnd = (12 * top.resources.displayMetrics.density).toInt()
        top.addView(save, place)
    }

    private fun choose(save: Save, source: Target, current: () -> Target?) {
        val comment = source.comment
        val id = HostModels.commentId(comment)
        val work = HostModels.commentWorkId(comment, source.work)
        val slots = HostModels.commentSlots(comment)
        if (id.isEmpty() || work.isEmpty() || slots.isEmpty()) {
            HookBridge.toast("评论图片信息尚未加载，请打开原图后重试")
            return
        }
        fun submit(index: Int, gesture: View = save) {
            if (save.comment !== comment || !save.isShown || !HookBridge.comments ||
                (gesture !== save && current()?.comment !== comment)) {
                HookBridge.toast("评论已切换，请重新选择")
                return
            }
            val image = slots.getOrNull(index)
            if (image == null) {
                HookBridge.toast("第 ${index + 1} 张图片尚未加载，请打开后重试")
                return
            }
            HookBridge.submit(true, gesture) {
                HostModels.comment(comment, image, work, index, slots.size)
                    ?.takeIf { it.workId() == work && it.commentId() == id }
            }
        }
        val page = source.pageRoot?.let(::visibleBrowserPage)
        if (page != null) {
            if (page.second == slots.size) return submit(page.first)
            HookBridge.toast("页码与评论图片数量不一致，请等原图加载后重试")
            return
        }
        if (slots.size == 1) return submit(0)
        val activity = HookBridge.activityOf(save)
        if (activity == null || activity.isFinishing || activity.isDestroyed || slots.size > 100) {
            HookBridge.toast("无法确定页码，请在评论看图页选择要保存的图片")
            return
        }
        AlertDialog.Builder(activity).setTitle("选择要保存的评论图片")
            .setItems(Array(slots.size) { "第 ${it + 1} 张" }) { dialog, which ->
                // The chooser owns the user's focused window until this callback returns.
                runCatching {
                    val window = (dialog as? android.app.Dialog)?.window
                    submit(which, window?.decorView ?: save)
                }.onFailure { HookBridge.toast("无法读取当前评论图片，请重新打开图片") }
            }
            .setNegativeButton("取消", null).show()
    }

    private fun installImageMenu(loader: ClassLoader): Boolean {
        val presenter = Class.forName("com.ss.android.ugc.aweme.comment.ui.longpress.CommentLongPressItemPresenter",
            false, loader)
        val qModel = Class.forName("com.ss.android.ugc.aweme.kiwi.model.QModel", false, loader)
        val imageAction = Class.forName(
            "com.ss.android.ugc.aweme.comment.manager.longclickaction.actions.SaveImageActionItem", false, loader)
        val item = imageAction.superclass?.takeIf {
            it.name == "com.ss.android.ugc.aweme.comment.ui.longpress.CommentLongPressItemModel"
        }
        val bind = presenter.getDeclaredMethod("onBind", qModel)
        if (bind.returnType != Void.TYPE) return false
        XposedBridge.hookMethod(bind, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable() || !mainThread()) return
                runCatching {
                    val owner = param.thisObject ?: return
                    val row = HostModels.value(owner, "getView", "view") as? View ?: return
                    bindings.remove(row)?.get()?.release()
                    val model = param.args.firstOrNull() ?: return
                    fun valid(value: Any?) = imageAction.isInstance(value) || item?.isInstance(value) == true
                    val action = model.takeIf(::valid) ?: compatibleFields(model.javaClass, Map::class.java)
                        .firstNotNullOfOrNull { field ->
                            runCatching { (field.get(model) as? Map<*, *>)?.get(owner) }.getOrNull()
                                ?.takeIf(::valid)
                        } ?: return
                    val preferred = imageAction.isInstance(action)
                    fun target(): Target? {
                        val params = HostModels.value(action, "k")?.takeIf {
                            HostModels.value(it, "LJIIIIZZ")?.let(HostModels::isComment) == true
                        } ?: if (preferred) HostModels.value(action, "n") else null
                        val comment = HostModels.value(params, "LJIIIIZZ")?.takeIf(HostModels::isComment) ?: return null
                        val workId = (HostModels.value(params, "LJIIIZ") as? String).orEmpty()
                        val fragment = HostModels.value(params, "LJII")
                        val displayed = fragment?.let { browserPosts[it]?.picture?.get() }
                        val page = if (displayed === comment)
                            HostModels.value(fragment, "getView") as? View else null
                        return Target(comment, workId, page)
                    }
                    if (!preferred) {
                        val current = target() ?: return
                        if (HostModels.commentImageCount(current.comment) == 0) return
                    }
                    Binding(row, false, preferred, ::target).start()
                }
            }
        })
        return true
    }

    private fun outerComment(displayed: Any) = HostModels.value(displayed,
        "getCommentFeedOuterComment", "commentFeedOuterComment")?.takeIf(HostModels::isComment)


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
                            val observerOwner = param.thisObject ?: return
                            val owner = compatibleFields(observerOwner.javaClass, fragment).firstNotNullOfOrNull {
                                runCatching { it.get(observerOwner) }.getOrNull()
                            } ?: compatibleFields(observerOwner.javaClass, View::class.java).firstNotNullOfOrNull {
                                runCatching { findFragment.invoke(null, it.get(observerOwner)) }.getOrNull()
                            } ?: return
                            val model = param.args.firstOrNull()
                            val comment = model?.let(::outerComment)
                            if (comment == null) browserPosts.remove(owner)
                            else browserPosts[owner] = Displayed(comment, HostModels.stablePostId(model))
                            for ((top, slot) in toolbars) {
                                if (top.isAttachedToWindow && runCatching {
                                    findFragment.invoke(null, top)
                                }.getOrNull() === owner) slot.get()?.schedule()
                            }
                        }
                    }
                })
            }
            for (constructor in constructors) {
                installed += XposedBridge.hookMethod(constructor, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable() || !mainThread()) return
                        runCatching {
                            val top = param.args.firstOrNull() as? ViewGroup ?: return
                            if (top !is FrameLayout && top !is LinearLayout && top !is RelativeLayout) return
                            bindings.remove(top)?.get()?.release()
                            Binding(top, true, true) read@{
                                val owner = findFragment.invoke(null, top) ?: return@read null
                                val displayed = browserPosts[owner] ?: return@read null
                                val comment = displayed.picture.get() ?: return@read null
                                val root = HostModels.value(owner, "getView") as? View
                                Target(comment, displayed.work, root)
                            }.start()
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

    @android.annotation.SuppressLint("ResourceType") // This ID belongs to the fixed host APK.
    private fun visibleBrowserPage(view: View): Pair<Int, Int>? {
        // Comment text and accessibility descriptions may themselves be "1/2".
        // Only the known page indicator can select an image without confirmation.
        val queue = ArrayDeque<View>()
        queue.add(view)
        var page: Pair<Int, Int>? = null
        var remaining = 110
        while (queue.isNotEmpty()) {
            if (--remaining < 0) return null
            val current = queue.removeFirst()
            if (current.visibility != View.VISIBLE) continue
            if (current.id == 0x7f0a8773 && current is TextView && current.isShown) {
                val label = CommentPage.parse(current.text) ?: return null
                if (page != null && page != label) return null
                page = label
            }
            if (current is ViewGroup) {
                if (current.childCount > remaining - queue.size) return null
                for (i in 0 until current.childCount) queue.add(current.getChildAt(i))
            }
        }
        return page
    }

    private fun button(parent: ViewGroup): Save = Save(parent.context).apply {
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
