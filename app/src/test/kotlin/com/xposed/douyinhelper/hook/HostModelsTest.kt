package com.xposed.douyinhelper.hook

import org.junit.Assert.*
import org.junit.Test
import com.hhst.dydownloader.fusion.BridgeRequest
import com.xposed.douyinhelper.util.UrlParser
import com.google.gson.annotations.SerializedName

class HostModelsTest {
    data class Address(val urlList: List<String>)
    data class Video(val bitRate: List<Rate>)
    data class Rate(val bitRate: Long, val playAddr: Address)
    data class Picture(val originUrl: Address, val video: Video? = null)
    data class Work(val aid: String, val images: List<Picture>, val video: Video? = null)
    data class Comment(val cid: String, val awemeId: String, val images: List<Picture>)

    private val large = "https://v1-dy.douyinvod.com/aweme/v1/playwm/?line=1&token=a%2Fb"
    private val small = "https://v1-dy.douyinvod.com/short"
    private val highMedium = "https://v1-dy.douyinvod.com/mid"
    private val photo = Picture(Address(listOf("https://p1-pc.douyinpic.com/image/original")))
    private val second = Picture(Address(listOf("https://p1-pc.douyinpic.com/image/second")))

    @Test fun selectedVideoQualityRetainsSignedQuery() {
        val work = Work("111", emptyList(), video())
        val original = HostModels.post(work, 0)?.assets()?.firstOrNull()?.url()
        assertEquals(large, original)
        assertEquals(large.replace("/playwm/", "/play/"), UrlParser.rewritePlayPath(original!!))
        assertEquals(highMedium, HostModels.post(work, 1)?.assets()?.firstOrNull()?.url())
        assertEquals(small, HostModels.post(work, 2)?.assets()?.firstOrNull()?.url())
    }

    data class ObfuscatedClip(@field:SerializedName("play_addr_265") val b: Address)
    data class ObfuscatedWork(
        @field:SerializedName("aweme_id") val f: String,
        val video: ObfuscatedClip
    )

    @Test fun fixedHostUsesSerializedVideoAddressWhenFieldIsRenamed() {
        val work = ObfuscatedWork("111", ObfuscatedClip(Address(listOf(large))))
        assertEquals(large, HostModels.post(work, 0)?.assets()?.firstOrNull()?.url())
    }

    @Test fun albumUsesOrderedOriginalsAndKeepsMotionPaired() {
        val live = second.copy(video = video())
        val req = HostModels.post(Work("111", listOf(photo, live), video()), 0)!!
        assertFalse(req.isVideo())
        assertEquals(listOf("image", "live"), req.assets().map(BridgeRequest.Asset::kind))
        assertEquals(photo.originUrl.urlList.single(), req.assets()[0].url())
        assertEquals(second.originUrl.urlList.single(), req.assets()[1].still())
    }

    @Test fun largeAlbumKeepsEveryImageAndBothLiveOriginals() {
        val live = second.copy(video = video())
        val request = HostModels.post(Work("111", List(250) { photo } + live), 0)!!
        assertEquals(251, request.assets().size)
        assertEquals(second.originUrl.urlList.single(), request.assets().last().still())
        assertEquals(large, request.assets().last().url())
        assertEquals(request, com.hhst.dydownloader.fusion.BridgeCodec.read(
            com.hhst.dydownloader.fusion.BridgeCodec.write(request)))
    }

    data class DouyinImage(
        val downloadUrlList: List<String>,
        val urlList: List<String>,
        @field:SerializedName("watermark_free_download_url_list") val clean: List<String>,
        val video: Video? = null
    )
    data class DouyinAlbum(val aid: String, val images: List<DouyinImage>)

    @Test fun prefersHostWatermarkFreeListForStillAndLiveAndRejectsNativeDownloadFallback() {
        val watermarked = "https://p1.douyinpic.com/tos-cn-i/asset~tplv-dy-water.jpeg?signature=signed"
        val invisibleWatermarkTemplate = "https://p1.douyinpic.com/native-download"
        val original = "https://p1.douyinpic.com/asset.jpeg?signature=original"
        val live = DouyinImage(listOf(invisibleWatermarkTemplate), listOf(watermarked), listOf(original), video())
        val request = HostModels.post(DouyinAlbum("111", listOf(live, live.copy(video = null))), 0)!!
        assertEquals("mixed", request.mediaKind())
        assertEquals(original, request.assets().first().still())
        assertEquals(original, request.assets().last().url())
        assertEquals(listOf(highMedium, small), request.assets().first().motionMirrors())
        assertNull(HostModels.post(DouyinAlbum("111", listOf(live.copy(clean = emptyList()))), 0))
    }

    @Test fun multiImageCommentNeedsSpecificMedia() {
        val comment = Comment("222", "111", listOf(photo, second))
        assertNull(HostModels.comment(comment, null))
        assertNull(HostModels.comment(comment, null, "", 0, 3))
        assertEquals(photo.originUrl.urlList.single(),
            HostModels.comment(comment, null, "", 0, 2)?.assets()?.firstOrNull()?.url())
        val selected = HostModels.comment(comment, second)!!
        assertEquals("111:comment:222:asset:2", selected.sourceKey())
        assertEquals(second.originUrl.urlList.single(), selected.assets().single().url())
    }

    @Test fun cleanPlaybackStillSurvivesAlongsideThePreferredOriginal() {
        val original = "https://p1.douyinpic.com/photo.heic?signature=original"
        val playback = "https://p3.douyinpic.com/photo.jpeg?signature=same-slide"
        val watermarked = "https://p1.douyinpic.com/photo~tplv-dy-water.jpeg"
        val picture = DouyinImage(listOf(watermarked), listOf(playback, watermarked, original),
            listOf(original), video())
        val asset = HostModels.post(DouyinAlbum("111", listOf(picture)), 0)!!.assets().single()
        assertEquals(original, asset.still())
        assertEquals(listOf(playback), asset.stillMirrors())
    }

    @Test fun commentSaveUsesSecondVisibleImageAndPreservesIndex() {
        val comment = Comment("222", "111", listOf(photo, second))
        val page = CommentPage.parse(" 2／2 ")!!
        val request = HostModels.comment(comment, null, "", page.first, page.second)!!
        assertEquals("111:comment:222:asset:2", request.sourceKey())
        assertEquals(second.originUrl.urlList.single(), request.assets().first().url())
        assertNull(CommentPage.parse("2/1"))
    }

    @Test fun videoKeepsLowerRankedSourcesForPlaybackFallback() {
        val candidates = HostModels.post(Work("111", emptyList(), video()), 0)!!.assets()
        assertEquals(listOf(large, highMedium, small), candidates.map { it.url() })
    }

    data class HostAddress(val urlList: List<String>, val uri: String = "")
    data class HostVideo(val bitRate: List<Rate>,
        @field:SerializedName("play_addr") val a: HostAddress,
        @field:SerializedName("play_addr_265") val b: HostAddress,
        @field:SerializedName("play_addr_h264") val d: HostAddress)
    data class HostWork(val aid: String, val video: HostVideo)

    @Test fun standardCodecAddressesCannotBeCrowdedOutByBitrateVariants() {
        val rates = (1..8).map { Rate(it.toLong(), Address(listOf("$large&v=$it"))) }
        val work = HostWork("111", HostVideo(rates, HostAddress(listOf(small), "v0200f-video"),
            HostAddress(listOf(highMedium)), HostAddress(listOf(large))))
        val addresses = HostModels.post(work, 0)!!.assets().map { it.url() }
        assertEquals(listOf("$large&v=8", large, small, highMedium), addresses.take(4))
        assertTrue(addresses[4].startsWith("https://aweme.snssdk.com/aweme/v1/play/"))
        assertEquals(BridgeRequest.MAX_VIDEO_CANDIDATES, addresses.size)
    }

    @Test fun timedCachedModelExtraction() {
        val work = Work("111", listOf(photo, second.copy(video = video())), video())
        repeat(3000) { HostModels.post(work, 0) }
        val cache = HostModels.javaClass.getDeclaredField("readers").apply { isAccessible = true }
            .get(HostModels) as Map<*, *>
        val size = cache.size
        val sample = LongArray(5) {
            val before = System.nanoTime()
            repeat(10_000) { check(HostModels.post(work, 0)?.assets()?.size == 2) }
            (System.nanoTime() - before) / 10_000
        }.sorted()
        assertEquals(size, cache.size)
        println("DFP001 host parser 5×10000, median ${sample[2]} ns/extraction")
    }

    private fun video() = Video(listOf(Rate(100, Address(listOf(small))),
        Rate(1000, Address(listOf(large))), Rate(500, Address(listOf(highMedium)))))
}


