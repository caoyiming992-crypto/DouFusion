package com.xposed.douyinhelper.hook

import com.hhst.dydownloader.fusion.BridgeRequest
import com.hhst.dydownloader.douyin.DouyinMediaUrls
import java.lang.reflect.Modifier
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/** Version-specific observations of Douyin model accessors, resolved once per class/name. */
internal object HostModels {
    private val readers = ConcurrentHashMap<Pair<Class<*>, String>, Optional<Any>>()
    private val jsonFields = ConcurrentHashMap<Class<*>, Map<String, Field>>()
    private val liveFields = ConcurrentHashMap<Class<*>, Optional<Field>>()
    private val liveUrlFields = ConcurrentHashMap<Class<*>, List<Field>>()
    private val gsonName = "com.google.gson.annotations.SerializedName"

    // FreedomPlus 1.4.0 verified that 40.6.0 obfuscates Video fields but keeps these annotations.
    private fun jsonValue(owner: Any?, key: String): Any? {
        if (owner == null) return null
        val fields = jsonFields.computeIfAbsent(owner.javaClass) { type ->
            val lookup = LinkedHashMap<String, Field>()
            generateSequence<Class<*>>(type) { it.superclass }.takeWhile { it != Any::class.java }
                .forEach { candidate ->
                    runCatching { candidate.declaredFields }.getOrDefault(emptyArray()).forEach { field ->
                        if (!Modifier.isStatic(field.modifiers)) {
                            runCatching {
                                val annotation = field.declaredAnnotations.firstOrNull {
                                    it.annotationClass.java.name == gsonName
                                } ?: return@runCatching
                                val name = annotation.annotationClass.java.getMethod("value")
                                    .invoke(annotation) as? String ?: return@runCatching
                                field.isAccessible = true
                                lookup.putIfAbsent(name, field)
                            }
                        }
                    }
                }
            lookup
        }
        return runCatching { fields[key]?.get(owner) }.getOrNull()
    }
    private val modelLinks = listOf("getAweme", "aweme", "getComment", "comment",
        "getSharePackage", "sharePackage", "getShareData", "shareData",
        "getAwemeInfo", "awemeInfo", "getData", "data")
    private val awemeTypes = setOf("com.ss.android.ugc.aweme.feed.model.Aweme",
        "com.ss.ugc.aweme.Aweme", "com.ss.ugc.aweme.AwemeStruct")
    private val commentTypes = setOf("com.ss.android.ugc.aweme.comment.model.Comment",
        "com.ss.ugc.aweme.Comment", "com.ss.ugc.aweme.CommentStruct")

    fun isPost(value: Any): Boolean = named(value, awemeTypes)
    fun isComment(value: Any): Boolean = named(value, commentTypes)

    private fun named(value: Any, names: Set<String>) =
        generateSequence<Class<*>>(value.javaClass) { it.superclass }.any { it.name in names }

    fun value(instance: Any?, vararg names: String): Any? {
        if (instance == null) return null
        for (name in names) {
            val reader = readers.computeIfAbsent(instance.javaClass to name) {
                Optional.ofNullable(resolve(it.first, it.second))
            }.orElse(null)
            try {
                val value = when (reader) {
                    is Field -> reader.get(instance)
                    is Method -> reader.invoke(instance)
                    else -> null
                }
                if (value != null) return value
            } catch (_: ReflectiveOperationException) {}
        }
        return null
    }

    private fun resolve(type: Class<*>, name: String): Any? {
        var current: Class<*>? = type
        while (current != null && current != Any::class.java) {
            val candidate = current
            val field = runCatching { candidate.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (field != null) return field
            val method = runCatching { candidate.getDeclaredMethod(name).apply { isAccessible = true } }.getOrNull()
            if (method != null) return method
            current = candidate.superclass
        }
        return null
    }

    fun model(root: Any?, comment: Boolean, depth: Int = 0): Any? {
        if (root == null || depth > 2) return null
        if (if (comment) isComment(root) else isPost(root)) return root
        for (name in modelLinks) {
            val next = value(root, name)
            if (next === root) continue
            val candidate = model(next, comment, depth + 1)
            if (candidate != null) return candidate
        }
        return null
    }

    private fun text(obj: Any?, vararg names: String): String =
        when (val found = value(obj, *names)) {
            is String -> found
            is Number -> found.toString()
            else -> ""
        }

    private fun items(value: Any?): List<Any> = when (value) {
        is List<*> -> value.filterNotNull()
        is Array<*> -> value.filterNotNull()
        else -> emptyList()
    }

    private fun url(obj: Any?, depth: Int = 0, eligible: (String) -> Boolean = { true }): String? {
        if (obj == null || depth > 3) return null
        if (obj is String) return obj.takeIf(BridgeRequest::isMediaUrl)?.takeIf(eligible)
        val list = items(obj)
        if (list.isNotEmpty()) return list.firstNotNullOfOrNull { url(it, depth + 1, eligible) }
        val names = listOf("getUrlList", "urlList", "url_list", "getUrl", "url")
        return names.firstNotNullOfOrNull { url(value(obj, it), depth + 1, eligible) }
    }

    private data class Rendition(val edge: Int, val fps: Long, val bitrate: Long, val address: String)

    private fun videoCandidates(video: Any?, quality: Int, compatibleFirst: Boolean = false): List<String> {
        val bitrate = items(value(video, "getBitRate", "bitRate", "bit_rate") ?: jsonValue(video, "bit_rate"))
            .mapNotNull { entry ->
                val format = text(entry, "format", "getFormat").lowercase()
                if (format == "dash" || format == "m4s") return@mapNotNull null
                val model = value(entry, "getPlayAddr", "playAddr", "play_addr")
                    ?: jsonValue(entry, "play_addr")
                val address = url(model) ?: return@mapNotNull null
                val bitrate = text(entry, "getBitRate", "bitRate", "bit_rate").toLongOrNull()
                    ?: (jsonValue(entry, "bit_rate") as? Number)?.toLong() ?: 0L
                val width = text(model, "getWidth", "width").toIntOrNull()
                    ?: (jsonValue(model, "width") as? Number)?.toInt() ?: 0
                val height = text(model, "getHeight", "height").toIntOrNull()
                    ?: (jsonValue(model, "height") as? Number)?.toInt() ?: 0
                val fps = text(entry, "getFps", "fPS", "fps").toLongOrNull() ?: 0L
                Rendition(maxOf(width, height), fps, bitrate, address)
            }.sortedWith(compareByDescending<Rendition> { it.edge }.thenByDescending { it.fps }
                .thenByDescending { it.bitrate })
        val urls = linkedSetOf<String>()
        val preferred = if (bitrate.isEmpty()) null else when (quality) {
                1 -> bitrate[bitrate.size / 2]
                2 -> bitrate.last()
                else -> bitrate.first()
        }
        if (!compatibleFirst && preferred != null) urls.add(preferred.address)
        val h264 = jsonValue(video, "play_addr_h264")
            ?: value(video, "getPlayAddrH264", "getH264PlayAddr", "playAddrH264", "h264PlayAddr")
        val standard = jsonValue(video, "play_addr") ?: value(video, "getPlayAddr", "playAddr", "play_addr")
        val h265 = jsonValue(video, "play_addr_265") ?: value(video, "getPlayAddrBytevc1")
        val playback = if (compatibleFirst) listOf(h264, h265, standard) else listOf(h264, standard, h265)
        for (model in playback) {
            url(model)?.let(urls::add)
        }
        for (model in playback) {
            items(value(model, "getUrlList", "urlList", "url_list"))
                .mapNotNull { url(it) }.firstOrNull { it !in urls }?.let(urls::add)
        }
        val download = jsonValue(video, "download_addr") ?: value(video, "getDownloadAddr", "downloadAddr")
        url(download)?.takeIf { "/playwm/" in it.substringBefore('?') }?.let(urls::add)
        val ratio = when (quality) { 1 -> "720p"; 2 -> "540p"; else -> "1080p" }
        for (model in listOf(h264, standard, download)) {
            val uri = text(model, "getUri", "uri")
            if (uri.matches(Regex("[A-Za-z0-9_-]{10,100}"))) {
                urls.add(com.hhst.dydownloader.douyin.DouyinDownloader.playApiUrl(uri, ratio))
                break
            }
        }
        bitrate.forEach { urls.add(it.address) }
        url(video)?.let(urls::add)
        return urls.take(BridgeRequest.MAX_VIDEO_CANDIDATES)
    }

    private fun imageAsset(image: Any): BridgeRequest.Asset? {
        val stills = cleanStills(image)
        val still = stills.firstOrNull() ?: return null
        val stillMirrors = stills.drop(1)
        val motion = value(image, "getLivePhotoVideo", "getLivePhoto", "getVideo",
            "livePhotoVideo", "livePhoto", "video", "live_photo")
            ?: jsonValue(image, "video") ?: jsonValue(image, "live_photo")
            ?: commentLiveModel(image)
        if (motion == null) return BridgeRequest.Asset("image", still, "", emptyList(), stillMirrors)
        val clips = (videoCandidates(motion, 0, compatibleFirst = true) + commentLiveUrls(motion)).distinct()
            .filter { it !in stills && !DouyinMediaUrls.hasWatermark(com.xposed.douyinhelper.util.UrlParser.rewritePlayPath(it)) }
            .take(BridgeRequest.MAX_VIDEO_CANDIDATES)
        return BridgeRequest.Asset("live", clips.firstOrNull() ?: return null, still, clips.drop(1), stillMirrors)
    }

    private fun cleanStills(image: Any): List<String> {
        val clean: (String) -> Boolean = { !DouyinMediaUrls.hasWatermark(it) }
        fun from(model: Any?): List<String> {
            if (model == null) return emptyList()
            val sources = items(model).ifEmpty { items(value(model, "getUrlList", "urlList", "url_list")) }
                .ifEmpty {
                    if (model is List<*> || model is Array<*> || model is String) emptyList()
                    else items(jsonValue(model, "url_list"))
                }
            return if (sources.isEmpty()) listOfNotNull(url(model, eligible = clean))
                else sources.mapNotNull { url(it, eligible = clean) }
        }
        val official = value(image, "watermarkFreeDownloadUrlList", "getWatermarkFreeDownloadUrlList")
            ?: jsonValue(image, "watermark_free_download_url_list")
        val urls = linkedSetOf<String>()
        urls.addAll(from(official))
        for ((key, names) in listOf(
            "origin_url" to listOf("getOriginUrl", "originUrl", "getOriginalUrl", "originalUrl"),
            "url_list" to listOf("getUrlList", "urlList", "url_list"),
            "medium_url" to listOf("getMediumUrl", "mediumUrl"),
            "display_image" to listOf("getDisplayImage", "displayImage"))) {
            for (name in names) urls.addAll(from(value(image, name)))
            urls.addAll(from(jsonValue(image, key)))
            if (urls.size >= BridgeRequest.MAX_VIDEO_CANDIDATES) break
        }
        return (urls.ifEmpty { from(image) }).take(BridgeRequest.MAX_VIDEO_CANDIDATES)
    }

    private fun commentLiveModel(image: Any): Any? {
        if (!image.javaClass.name.endsWith("CommentImageStruct")) return null
        val field = liveFields.computeIfAbsent(image.javaClass) { type ->
            Optional.ofNullable(type.declaredFields.firstOrNull {
                !Modifier.isStatic(it.modifiers) && it.type.name.endsWith("CommentImageLiveVideoStruct")
            }?.apply { isAccessible = true })
        }.orElse(null)
        return runCatching { field?.get(image) }.getOrNull()
    }

    private fun commentLiveUrls(motion: Any): List<String> {
        if (!motion.javaClass.name.endsWith("CommentImageLiveVideoStruct")) return emptyList()
        val urls = items(jsonValue(motion, "url_list") ?: value(motion, "b")).mapNotNull { url(it) }
        if (urls.isNotEmpty()) return urls
        val candidates = liveUrlFields.computeIfAbsent(motion.javaClass) { type ->
            type.declaredFields.filter {
                !Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.type)
            }.mapNotNull { runCatching { it.apply { isAccessible = true } }.getOrNull() }
        }
        return candidates.mapNotNull { runCatching { url(it.get(motion)) }.getOrNull() }
            .distinct().singleOrNull()?.let(::listOf).orEmpty()
    }

    private fun author(model: Any) = value(model, "getAuthor", "author", "getUser", "user")

    private fun images(model: Any, comment: Boolean): List<Any?> {
        // A comment's key includes its original one-based slot, even when
        // adjacent entries have not been loaded by the host yet.
        fun slots(source: Any?): List<Any?> = when (source) {
            is List<*> -> source
            is Array<*> -> source.asList()
            else -> emptyList()
        }
        val names = if (comment) listOf("getImageList", "getImages", "getImageInfos", "imageList",
            "images", "image_list", "getImage", "image") else listOf("getImages", "images", "getImagePostInfo",
            "imagePostInfo", "image_post_info", "getImageInfos",
            "imageInfos", "getImageList", "imageList")
        for (name in names) {
            val field = value(model, name) ?: continue
            val list = slots(field).ifEmpty {
                slots(value(field, "getImages", "images", "getImageList", "imageList"))
            }
            if (list.isNotEmpty() && (comment || list.any { it != null })) return list
            if (comment && name in listOf("getImage", "image") &&
                field !is List<*> && field !is Array<*>) return listOf(field)
        }
        return slots(jsonValue(model, if (comment) "image_list" else "images"))
    }

    fun post(aweme: Any, quality: Int): BridgeRequest? {
        val images = images(aweme, false).filterNotNull()
        val assets = if (images.isNotEmpty()) images.map { imageAsset(it) ?: return null } else {
            val video = value(aweme, "getVideo", "video")
            val addresses = videoCandidates(video, quality)
            if (addresses.isEmpty()) return null
            addresses.map { BridgeRequest.Asset("video", it, "") }
        }
        return request(aweme, stablePostId(aweme), "", assets)
    }

    private fun commentKeyPart(raw: Any?): String? {
        if (raw !is String && raw !is Number) return null
        val id = raw.toString().trim()
        return id.takeIf { it.length in 1..24 && it.all { c -> c in '0'..'9' } && it.any { c -> c != '0' } }
    }

    fun commentSlots(comment: Any): List<Any?> = images(comment, true).toList()

    fun commentImageCount(comment: Any): Int = images(comment, true).size

    fun commentId(comment: Any): String =
        listOf("getCid", "cid", "getCommentId", "commentId")
            .firstNotNullOfOrNull { commentKeyPart(value(comment, it)) }
            ?: commentKeyPart(jsonValue(comment, "cid")).orEmpty()

    fun commentWorkId(comment: Any, boundWorkId: String = ""): String =
        parentWorkId(comment, commentId(comment), boundWorkId)

    private fun parentWorkId(comment: Any, id: String, boundWorkId: String): String {
        if (id.isEmpty()) return ""
        fun parent(raw: Any?) = commentKeyPart(raw)?.takeUnless { it == id }
        // The attached Aweme can be the comment browser's own synthetic item.
        return listOf("getAwemeId", "awemeId", "aweme_id")
            .firstNotNullOfOrNull { parent(value(comment, it)) }
            ?: parent(jsonValue(comment, "aweme_id"))
            ?: parent(model(comment, false)?.let(::stablePostId))
            ?: parent(boundWorkId).orEmpty()
    }

    fun comment(comment: Any, selected: Any?, boundWorkId: String = "", pagerIndex: Int = -1, pagerTotal: Int = -1): BridgeRequest? {
        val id = commentId(comment)
        val workId = parentWorkId(comment, id, boundWorkId)
        if (workId.isEmpty()) return null
        val slots = commentSlots(comment)
        val page = if (pagerTotal > 0 || pagerIndex >= 0) {
            if (pagerTotal != slots.size || pagerIndex !in slots.indices) return null
            pagerIndex
        } else null
        val index = if (selected == null) {
            page ?: if (slots.size == 1) 0 else return null
        } else {
            val matches = slots.indices.filter { slots[it] === selected }.ifEmpty {
                val wanted = imageAsset(selected) ?: return null
                slots.indices.filter { slots[it]?.let(::imageAsset) == wanted }
            }
            if (page != null) page.takeIf { it in matches } ?: return null
            else matches.singleOrNull() ?: return null
        }
        val asset = slots[index]?.let(::imageAsset) ?: return null
        return request(comment, workId, id, listOf(asset), if (slots.size > 1) index + 1 else 0)
    }

    fun stablePostId(aweme: Any) = text(aweme, "getAid", "getAwemeId", "aid", "awemeId", "aweme_id")
        .ifBlank { jsonValue(aweme, "aweme_id")?.toString().orEmpty() }

    private fun request(model: Any, workId: String, commentId: String,
        assets: List<BridgeRequest.Asset>, commentAssetIndex: Int = 0): BridgeRequest? {
        val user = author(model)
        val authorId = text(user, "getSecUid", "getSecUserId", "secUid", "secUserId", "sec_uid")
        val publicId = BridgeRequest.publicAccount(
            text(user, "getUniqueId", "uniqueId", "unique_id")
                .ifBlank { jsonValue(user, "unique_id")?.toString().orEmpty() }
        ).ifBlank {
            BridgeRequest.publicAccount(
                text(user, "getShortId", "shortId", "short_id")
                    .ifBlank { jsonValue(user, "short_id")?.toString().orEmpty() }
            ).takeIf { it.all(Char::isDigit) }.orEmpty()
        }
        val nickname = text(user, "getNickname", "nickname").take(160)
        val avatar = url(value(user, "getAvatarThumb", "avatarThumb", "avatar_thumb")) ?: ""
        val description = text(model, "getDesc", "desc", "getText", "text").take(2000)
        val time = text(model, "getCreateTime", "createTime", "create_time").toLongOrNull() ?: 0L
        val timestamp = when {
            time in 1..9_999_999_999L -> time * 1000L
            commentId.isNotEmpty() && time < 0L -> 0L
            else -> time
        }
        return runCatching {
            BridgeRequest(workId, commentId,
                authorId.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,180}")) } ?: "",
                nickname, avatar, description, timestamp, commentAssetIndex, assets, publicId)
        }.getOrNull()
    }
}
