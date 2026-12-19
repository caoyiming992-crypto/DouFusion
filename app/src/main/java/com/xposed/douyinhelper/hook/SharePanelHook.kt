package com.xposed.douyinhelper.hook

import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.os.Looper
import android.util.TypedValue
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
import java.util.WeakHashMap

/** Entry points and their model fields checked against the installed 40.6.0 host APK. */
class SharePanelHook {
    private val panelPosts = WeakHashMap<View, WeakReference<Any>>()
    private var primary = false
    private var alternate = false
    private var native = false
    val installed get() = primary && (HookBridge.modernHost || alternate) && native

    fun install(loader: ClassLoader): Int {
        if (!primary) primary = runCatching { installShareDialog(loader) }.getOrDefault(false)
        if (!HookBridge.modernHost && !alternate) alternate = runCatching { installShareBuilder(loader) }.getOrDefault(false)
        if (!native) native = installNativeDownloadRow(loader)
        return (if (primary || alternate) 1 else 0) or (if (native) 4 else 0)
    }

    private fun installShareDialog(loader: ClassLoader): Boolean {
        val type = Class.forName(
            "com.ss.android.ugc.aweme.im.share.aweme.only.sharepanel.ui.SharePanelDialog", false, loader)
        if (HookBridge.modernHost) {
            if (!Dialog::class.java.isAssignableFrom(type)) return false
            val entry = listOf("onStart", "onAttachedToWindow", "show", "onCreate").firstNotNullOfOrNull { name ->
                type.declaredMethods.singleOrNull { method ->
                    method.name == name && method.returnType == Void.TYPE &&
                        !java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                        (if (name == "onCreate") method.parameterTypes.contentEquals(arrayOf(android.os.Bundle::class.java))
                         else method.parameterTypes.isEmpty())
                }
            } ?: return false
            XposedBridge.hookMethod(entry, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return
                    runCatching {
                        val dialog = param.thisObject as? Dialog ?: return
                        val surface = dialog.window?.decorView ?: return
                        panelPosts.remove(surface)
                        surface.findViewWithTag<View>(BUTTON_TAG)?.visibility = View.GONE
                        Host416.post(dialog)?.let { mountOnShow(dialog, it) }
                    }
                }
            })
            return true
        }
        val bindLayout = type.getDeclaredMethod("LLIIJI")
        val packageField = hostClass(loader, "0xJw").getDeclaredField("LIZIZ")
            .apply { isAccessible = true }
        val configField = type.getDeclaredField("b").apply { isAccessible = true }
        val sharePost = hostClass(loader, "0nXZ").getDeclaredField("a")
            .apply { isAccessible = true }
        XposedBridge.hookMethod(bindLayout, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return
                runCatching {
                    val dialog = param.thisObject as? Dialog ?: return
                    val config = configField.get(dialog) ?: return
                    val share = packageField.get(config) ?: return
                    if (!sharePost.declaringClass.isInstance(share)) return
                    val post = sharePost.get(share) ?: return
                    mountOnShow(dialog, post)
                }
            }
        })
        return true
    }

    private fun installShareBuilder(loader: ClassLoader): Boolean {
        val builder = hostClass(loader, "0xIY")
        val build = builder.getDeclaredMethod("LIZ")
        val postField = builder.getDeclaredField("LIZJ").apply { isAccessible = true }
        if (!Dialog::class.java.isAssignableFrom(build.returnType)) return false
        XposedBridge.hookMethod(build, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return
                runCatching {
                    val dialog = param.result as? Dialog ?: return
                    val post = postField.get(param.thisObject) ?: return
                    mountOnShow(dialog, post)
                }
            }
        })
        return true
    }

    private fun hostClass(loader: ClassLoader, symbol: String): Class<*> =
        loader.loadClass("X." + symbol)

    private fun mountOnShow(dialog: Dialog, post: Any) {
        if (!HostModels.isPost(post) || HostModels.stablePostId(post).isBlank()) return
        val surface = dialog.window?.decorView ?: return
        panelPosts[surface] = WeakReference(post)
        HookBridge.refresh(whenReady = { runCatching { mountHeader(surface, post) } })
        surface.post {
            runCatching { mountHeader(surface, post) }
        }
        surface.postDelayed({ runCatching { mountHeader(surface, post) } }, 220)
    }

    @android.annotation.SuppressLint("ResourceType") // This ID belongs to the fixed host APK.
    private fun mountHeader(surface: View, post: Any) {
        if (!surface.isAttachedToWindow || panelPosts[surface]?.get() !== post) return
        val existing = surface.findViewWithTag<View>(BUTTON_TAG)
        if (existing != null) {
            existing.visibility = if (HookBridge.share) View.VISIBLE else View.GONE
            existing.setOnClickListener { HookBridge.submit(false, it) { quality -> HostModels.post(post, quality) } }
            return
        }
        if (!HookBridge.share) return
        val title = (if (HookBridge.modernHost) null else surface.findViewById<TextView>(0x7f0aa9f7))
            ?.takeIf { it.text?.toString()?.trim() in shareTitles }
            ?: visibleLabels(surface).filter { it.text?.toString()?.trim() in shareTitles }.singleOrNull()
            ?: return
        val density = surface.resources.displayMetrics.density
        val header = nearestFrame(title, density) ?: return
        val titleAt = IntArray(2)
        val headerAt = IntArray(2)
        title.getLocationOnScreen(titleAt)
        header.getLocationOnScreen(headerAt)
        if (titleAt[1] < headerAt[1]) return
        val height = (38 * density).toInt()
        val endSpace = (58 * density).toInt()
        val top = (titleAt[1] - headerAt[1] + (title.height - height) / 2).coerceAtLeast(0)
        if (top + height > header.height ||
            headerAt[0] + header.width - endSpace - (126 * density).toInt() <= titleAt[0] + title.width) return
        val save = TextView(title.context).apply {
            tag = BUTTON_TAG
            text = "DouFusion 保存"
            contentDescription = "DouFusion 无水印保存"
            setTextColor(title.currentTextColor)
            textSize = 13f
            setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
            gravity = Gravity.CENTER
            isFocusable = true
            val ripple = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                && ripple.resourceId != 0) setBackgroundResource(ripple.resourceId)
            setOnClickListener { HookBridge.submit(false, it) { quality -> HostModels.post(post, quality) } }
        }
        header.addView(save, FrameLayout.LayoutParams(-2, height, Gravity.TOP or Gravity.END).apply {
            marginEnd = endSpace
            topMargin = top
        })
    }

    private fun nearestFrame(title: View, density: Float): FrameLayout? {
        var current = title.parent as? View
        repeat(8) {
            val candidate = current ?: return null
            if (candidate is FrameLayout && candidate.width >= 275 * density &&
                candidate.height >= 36 * density) return candidate
            current = candidate.parent as? View
        }
        return null
    }

    private fun visibleLabels(root: View): List<TextView> {
        val labels = ArrayList<TextView>()
        val queue = ArrayDeque<View>()
        queue.add(root)
        var remaining = 180
        while (queue.isNotEmpty() && remaining-- > 0) {
            val next = queue.removeFirst()
            if (!next.isShown) continue
            if (next is TextView && !next.text.isNullOrBlank()) labels.add(next)
            if (next is ViewGroup) {
                for (index in 0 until minOf(next.childCount, 26)) queue.add(next.getChildAt(index))
            }
        }
        return labels
    }

    private fun nativeMenuColor(root: View): Int {
        val titles = visibleLabels(root)
        val native = titles.firstOrNull { it.text?.toString() in nativeLabels }
            ?: titles.firstOrNull { it.isEnabled && it.text?.toString() != "保存至相册" }
        return native?.currentTextColor ?: android.graphics.Color.WHITE
    }

    private companion object {
        const val BUTTON_TAG = "doufusion_save"
        val shareTitles = setOf("分享给", "分享到", "分享至")
        val nativeLabels = setOf("缓存视频", "听抖音", "投屏", "电脑/Pad打开")
    }

    private fun installNativeDownloadRow(loader: ClassLoader): Boolean = runCatching {
        val type = Class.forName(
            "com.ss.android.ugc.aweme.feed.long_press_panel.modules.business.homepage.LppDownloadModule", false, loader)
        val factory = if (HookBridge.modernHost) {
            type.declaredMethods.singleOrNull {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.isBridge &&
                    it.parameterTypes.contentEquals(arrayOf(Context::class.java, ViewGroup::class.java)) &&
                    View::class.java.isAssignableFrom(it.returnType)
            } ?: return false
        } else type.getDeclaredMethod("LJJIFFI", Context::class.java, ViewGroup::class.java)
        if (!View::class.java.isAssignableFrom(factory.returnType)) return false
        XposedBridge.hookMethod(factory, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return
                runCatching {
                    val row = param.result as? View ?: return
                    val module = param.thisObject ?: return
                    HookBridge.refresh()
                    fun current(owner: Any?) = if (HookBridge.modernHost) Host416.post(owner)
                        else HostModels.value(owner, "LJIIJJI")
                    val selected = current(module)?.takeIf(HostModels::isPost) ?: return
                    val id = HostModels.stablePostId(selected)
                    if (id.isBlank()) return
                    val holder = WeakReference(module)
                    row.post {
                        runCatching {
                            val parent = row.parent as? LinearLayout ?: return@runCatching
                            if (!row.isAttachedToWindow || !row.isShown || parent.orientation != LinearLayout.VERTICAL)
                                return@runCatching
                            val source = {
                                current(holder.get())?.takeIf {
                                    HostModels.isPost(it) && HostModels.stablePostId(it) == id
                                }
                            }
                            val save = parent.findViewWithTag<View>(BUTTON_TAG)
                            if (save != null) {
                                save.visibility = if (HookBridge.share) View.VISIBLE else View.GONE
                                bindSaveClick(save, source)
                            } else if (HookBridge.share) {
                                parent.addView(createSaveButtonRow(parent.context, nativeMenuColor(parent), source),
                                    parent.indexOfChild(row) + 1)
                            }
                        }
                    }
                }
            }
        })
        true
    }.getOrDefault(false)

    private fun createSaveButtonRow(context: Context, foreground: Int, candidate: () -> Any?): LinearLayout {
        val density = context.resources.displayMetrics.density

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = BUTTON_TAG
            isClickable = true
            isFocusable = true

            val hPad = (16 * density).toInt()
            val vPad = (12 * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)

            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
            setBackgroundResource(outValue.resourceId)

            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val icon = TextView(context).apply {
            text = "\uD83D\uDCBE"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (12 * density).toInt()
            }
        }

        val label = TextView(context).apply {
            text = "DouFusion 无水印保存"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(foreground)
            typeface = Typeface.DEFAULT
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        row.addView(icon)
        row.addView(label)
        bindSaveClick(row, candidate)

        return row
    }

    private fun bindSaveClick(view: View, candidate: () -> Any?) {
        view.setOnClickListener {
            HookBridge.submit(false, it) { quality -> candidate()?.let { HostModels.post(it, quality) } }
        }
    }


}

