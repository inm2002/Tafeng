package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class VoiceTranscriptTest {
    @Test fun spokenTextAcceptsOrdinaryPunctuationAndNormalizesPastedLineEndings() {
        assertEquals("今天阳光很好，我们一起出发。",validateVoiceTranscript(" 今天阳光很好，我们一起出发。 "))
        assertEquals("今天。 出发。",validateVoiceTranscript("今天。\r\n出发。"))
        assertEquals("今天。 出发。",validateVoiceTranscript("今天。\n出发。"))
        assertEquals(160,validateVoiceTranscript("字".repeat(160)).length)
    }
    @Test fun markupControlsAndContentWithoutWordsAreRejected() {
        listOf("","字","字".repeat(161),"今天<abc>出发","今天[abc]出发","今天\u0000出发","……。！？","😀😀").forEach { value ->
            try {validateVoiceTranscript(value);fail("Invalid reference text accepted")}
            catch(_:IllegalArgumentException) { }
        }
    }
}
