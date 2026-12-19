package com.xposed.douyinhelper.hook

import com.google.gson.annotations.SerializedName
import com.hhst.dydownloader.fusion.BridgeCodec
import com.ss.android.ugc.aweme.feed.model.Aweme
import org.junit.Assert.*
import org.junit.Test

class CommentMediaTest {
    private data class Comment(
        val images: List<Any?>, val cid: String = "222", val awemeId: String = "111",
        val commentId: String = "", val aweme: Aweme? = null, val createTime: Long = 0
    )
    private data class Address(val urlList: List<String>)
    private data class RenamedAddress(@field:SerializedName("url_list") val links: List<String>)
    private data class CommentImageStruct(
        @field:SerializedName("origin_url") val a: Any,
        val g: CommentImageLiveVideoStruct? = null
    )
    private data class CommentImageLiveVideoStruct(val b: List<String>)
    private val a = "https://p1.douyinpic.com/one.heic?sig=A%2Fb"
    private val b = "https://p3.douyinpic.com/two.jpeg?sig=C"
    private val mark = "https://p3.douyinpic.com/two~tplv-dy-water.jpeg"
    private val photo = CommentImageStruct(Address(listOf(a)))
    private val second = CommentImageStruct(Address(listOf(b)))

    @Test fun unavailableSlotMustNotCollapseTheSecondPhotoIntoTheFirst() {
        val model = Comment(listOf(null, second))
        assertNull(HostModels.comment(model, null, "", 0, 2))
        assertNull(HostModels.comment(model, null))
        val page = HostModels.comment(model, null, "", 1, 2)!!
        assertEquals("111:comment:222:asset:2", page.sourceKey())
        assertEquals(b, page.assets().single().url())
        val complete = Comment(listOf(photo, second))
        assertEquals(page.sourceKey(), HostModels.comment(complete, null, "", 1, 2)?.sourceKey())
    }

    @Test fun stalePagerWithFewerModelSlotsCannotInventAnAssetIdentity() {
        assertNull(HostModels.comment(Comment(listOf(photo)), null, "", 1, 2))
        assertNull(HostModels.comment(Comment(listOf(photo, second)), null, "", 2, 3))
    }

    @Test fun placeholderIdsDoNotAliasUnrelatedComments() {
        val first = Comment(listOf(photo), cid = "0", commentId = "333")
        val next = first.copy(commentId = "444")
        assertEquals("111:comment:333", HostModels.comment(first, null)?.sourceKey())
        assertEquals("111:comment:444", HostModels.comment(next, null)?.sourceKey())
        assertNull(HostModels.comment(first.copy(commentId = ""), null))
    }

    @Test fun invalidOrSyntheticWorkIdFallsBackToTheBoundParent() {
        for (work in listOf("", "0", "-1", "222")) {
            val model = Comment(listOf(photo), awemeId = work)
            assertEquals(work, "111:comment:222", HostModels.comment(model, null, "111")?.sourceKey())
            assertNull(HostModels.comment(model, null))
        }
    }

    @Test fun ownParentTakesPrecedenceOverAnEmbeddedAweme() {
        for (aid in listOf("222", "999")) {
            val model = Comment(listOf(photo), aweme = Aweme(aid))
            assertEquals("111:comment:222", HostModels.comment(model, null)?.sourceKey())
        }
    }

    @Test fun renamedUrlListKeepsValidatedMirrorsAndNeverNativeDownloadWatermarks() {
        val image = CommentImageStruct(RenamedAddress(listOf(mark, "https://bad.invalid/x", a, b)))
        val req = HostModels.comment(Comment(listOf(image)), null)!!
        assertEquals(a, req.assets().single().url())
        assertEquals(listOf(b), req.assets().single().stillMirrors())
        assertEquals(req, BridgeCodec.read(BridgeCodec.write(req)))
        val bad = image.copy(a = RenamedAddress(listOf(mark, "file:///tmp/private")))
        assertNull(HostModels.comment(Comment(listOf(bad)), null))
    }

    @Test fun negativeTimestampIsMissingMetadataNotAMediaFailure() {
        val req = HostModels.comment(Comment(listOf(photo), createTime = -1), null)
        assertEquals(0L, req?.publishedAt())
    }

    @Test fun identicalContentKeepsTheSelectedSlotAndRequiresUnambiguousSelection() {
        val other = photo.copy()
        val model = Comment(listOf(photo, other))
        assertEquals("111:comment:222:asset:2", HostModels.comment(model, other)?.sourceKey())
        assertNull(HostModels.comment(model, photo.copy()))
        assertNull(HostModels.comment(model, other, "", 0, 2))
    }

    @Test fun liveCommentPreservesItsOwnClipAndCover() {
        val url = "https://v3.douyinvod.com/example.mp4?sig=first"
        val motion = CommentImageLiveVideoStruct(listOf(url, "$url&line=2"))
        val live = second.copy(g = motion)
        val req = HostModels.comment(Comment(listOf(photo, live)), null, "", 1, 2)!!
        assertEquals("111:comment:222:asset:2", req.sourceKey())
        assertEquals("live", req.mediaKind())
        assertEquals(b, req.assets().single().still())
        assertEquals(url, req.assets().single().url())
        assertEquals(listOf("$url&line=2"), req.assets().single().motionMirrors())
        val bad = live.copy(g = CommentImageLiveVideoStruct(listOf("$url&wm=1")))
        assertNull(HostModels.comment(Comment(listOf(bad)), null))
    }

    @Test fun duplicateStillEntryMustNotInvalidateTheOnlyCleanMotionAddress() {
        val url = "https://v3.douyinvod.com/example.mp4?sig=motion"
        val live = second.copy(g = CommentImageLiveVideoStruct(listOf(b, url)))
        val req = HostModels.comment(Comment(listOf(live)), null)!!
        assertEquals("live", req.mediaKind())
        assertEquals(b, req.assets().single().still())
        assertEquals(url, req.assets().single().url())
        assertTrue(req.assets().single().motionMirrors().isEmpty())
        assertNull(HostModels.comment(Comment(listOf(
            second.copy(g = CommentImageLiveVideoStruct(listOf(b))))), null))
    }

    @Test fun hookAndSaveShareTheSameCountAndIdentityChecks() {
        val sparse = Comment(listOf(null, second), awemeId = "0", aweme = Aweme("222"))
        assertEquals(2, HostModels.commentImageCount(sparse))
        assertEquals(0, HostModels.commentImageCount(sparse.copy(images = emptyList())))
        assertEquals("222", HostModels.commentId(sparse))
        assertEquals("", HostModels.commentWorkId(sparse))
        assertEquals("111", HostModels.commentWorkId(sparse, "111"))
        assertEquals("111:comment:222:asset:2", HostModels.comment(sparse, null, "111", 1, 2)?.sourceKey())
        assertEquals("333", HostModels.commentWorkId(sparse.copy(aweme = Aweme("333"))))
        for (badId in listOf("000", "-1", "abc", "1234567890123456789012345", "")) {
            val missing = sparse.copy(cid = badId)
            assertEquals("", HostModels.commentId(missing))
            assertEquals("", HostModels.commentWorkId(missing, "111"))
            assertNull(HostModels.comment(missing, null, "111", 1, 2))
        }
    }
}
