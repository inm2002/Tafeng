package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class ChineseVoiceTextTest {
    @Test fun rideNumbersKeepPrecision() {
        assertEquals("已骑行零点五公里，均速二十六公里每小时，功率二百零五瓦，心率一百四十。",
            ChineseVoiceText.normalize("已骑行0.5公里，均速26公里每小时，功率205瓦，心率140。"))
        assertEquals("负十二点零五 正十",ChineseVoiceText.normalize("-12.05 +10"))
        assertEquals("一百万 一万零一 一万一千零一",ChineseVoiceText.normalize("1000000 10001 11001"))
    }
    @Test fun pronunciationHintsOnlyChangeKnownTermsAtSynthesis() {
        val original="骑行。当前功率205瓦，心率140，踏频80转每分钟。功率计已断开。"
        assertEquals("骑型。当前功律205瓦，心律140，榻频80撰每分钟。功律计已断开。",
            ChineseVoiceText.forSynthesis(original))
        assertEquals("骑型。当前功律二百零五瓦，心律一百四十，榻频八十撰每分钟。功律计已断开。",
            ChineseVoiceText.forSynthesis(ChineseVoiceText.normalize(original)))
        // Reference normalization and pack parsing must still see ordinary characters.
        assertEquals("骑行。当前功率二百零五瓦，心率一百四十，踏频八十转每分钟。功率计已断开。",
            ChineseVoiceText.normalize(original))
        val unrelated="银行、行走、率先、率领、转弯、踏实、计圈。"
        assertEquals(unrelated,ChineseVoiceText.forSynthesis(unrelated))
        assertEquals("平均时速26公里。心律每分钟140次。榻频每分钟八十撰。",
            ChineseVoiceText.forSynthesis("平均时速26公里。心率每分钟140次。踏频每分钟八十转。"))
    }
    @Test fun longIdentifiersReadAllDigitsWithoutOverflow() {
        assertEquals("零一零一二三",ChineseVoiceText.normalize("010123"))
        assertEquals("一三八零零一三八零零零",ChineseVoiceText.normalize("13800138000"))
        assertEquals("十 十一 一百零一 一千零一",ChineseVoiceText.normalize("10 11 101 1001"))
    }
    @Test fun engineControlTokensRejected() {
        listOf("<zhong1>","[S1] hello","a\u0000b").forEach { text ->
            assertThrows(IllegalArgumentException::class.java) { ChineseVoiceText.normalize(text) }
        }
    }
    @Test fun navigationReadsDistancesAndExitNumbersButPreservesRoadNames() {
        assertEquals("前方一百米，进入环岛，从第三个出口驶出。",
            ChineseVoiceText.forNavigation("前方100米，进入环岛，从第3个出口驶出。"))
        assertEquals("前方五十米，向右急转进入G104骑行绿道。",
            ChineseVoiceText.forNavigation("前方50米，向右急转进入G104骑行绿道。"))
    }
}
