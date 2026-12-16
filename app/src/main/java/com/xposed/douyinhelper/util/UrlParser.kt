package com.xposed.douyinhelper.util

// Dou+ path rule. Used only by the standalone download worker on copied URLs.
object UrlParser {

    /** Use the original signed query and touch only the explicit watermarked endpoint. */
    fun rewritePlayPath(url: String): String {
        val query = url.indexOf('?').let { if (it < 0) url.length else it }
        return url.substring(0, query).replace("/playwm/", "/play/") + url.substring(query)
    }
}
