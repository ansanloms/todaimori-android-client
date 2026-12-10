package org.ansanloms.todaimori

// 文の中の {表示|よみ} を、通知に出す文と声で読む文に展開する。表示と読みには { | } を含まない文字列だけを受け、形が合わない部分はそのまま残す。
object Reading {
    private val NOTATION = Regex("""\{([^{|}]+)\|([^{|}]+)\}""")

    fun displayText(text: String): String = NOTATION.replace(text) { it.groupValues[1] }

    fun readingText(text: String): String = NOTATION.replace(text) { it.groupValues[2] }
}
