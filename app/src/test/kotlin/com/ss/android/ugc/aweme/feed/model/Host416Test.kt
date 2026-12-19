package com.ss.android.ugc.aweme.feed.model

import com.xposed.douyinhelper.hook.Host416
import org.junit.Assert.*
import org.junit.Test

internal class Aweme(val aid: String)

class Host416Test {
    private class Box(var item: Aweme? = null, var link: Box? = null)

    @Test fun onlyUniqueCurrentWorkIsAccepted() {
        val selected = Aweme("100")
        val box = Box(link = Box(link = Box(selected)))
        assertSame(selected, Host416.post(box))
        box.item = Aweme("101")
        assertNull(Host416.post(box))
        box.link = box
        assertSame(box.item, Host416.post(box))
        box.item = Aweme("")
        assertNull(Host416.post(box))
        box.item = null
        assertNull(Host416.post(box))
    }
}
