package io.olkkani.lolviewback.adapter.config

import org.apache.commons.text.StringEscapeUtils
import tools.jackson.core.SerializableString
import tools.jackson.core.io.CharacterEscapes
import tools.jackson.core.io.SerializedString

class HtmlCharacterEscapes : CharacterEscapes() {
    // 1. XSS 방지 처리할 특수 문자 지정
    private val asciiEscapes: IntArray = standardAsciiEscapesForJSON()

    init {
        asciiEscapes['<'.code] = ESCAPE_CUSTOM
        asciiEscapes['>'.code] = ESCAPE_CUSTOM
        asciiEscapes['\"'.code] = ESCAPE_CUSTOM
        asciiEscapes['('.code] = ESCAPE_CUSTOM
        asciiEscapes[')'.code] = ESCAPE_CUSTOM
        asciiEscapes['#'.code] = ESCAPE_CUSTOM
        asciiEscapes['\''.code] = ESCAPE_CUSTOM
    }

    override fun getEscapeCodesForAscii(): IntArray = asciiEscapes

    override fun getEscapeSequence(ch: Int): SerializableString = SerializedString(StringEscapeUtils.escapeHtml4(ch.toChar().toString()))
}
