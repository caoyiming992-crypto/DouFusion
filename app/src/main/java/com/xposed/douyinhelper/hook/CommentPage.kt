package com.xposed.douyinhelper.hook

internal object CommentPage {
    private val caption = Regex("^(\\d{1,3})\\s*[/／]\\s*(\\d{1,3})$")

    fun parse(text: CharSequence?): Pair<Int, Int>? {
        val match = caption.matchEntire(text?.toString()?.trim().orEmpty()) ?: return null
        val index = match.groupValues[1].toInt()
        val total = match.groupValues[2].toInt()
        return if (index in 1..total && total <= 100) (index - 1) to total else null
    }
}
