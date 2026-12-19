package com.ljyh.mei.utils.lyric

import com.ljyh.mei.ui.model.LyricData
import com.ljyh.mei.ui.model.LyricSource
import com.ljyh.mei.ui.model.LyricVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LyricPrioritySettingsTest {
    @Test
    fun defaultPriorityOrderIsCompleteAndMatchesProductOrder() {
        assertEquals(
            listOf(
                LyricVariant.AppleMusic,
                LyricVariant.NeteaseYrc,
                LyricVariant.QqQrc,
                LyricVariant.ProviderQrc,
                LyricVariant.NeteaseLrc,
                LyricVariant.QqLrc,
                LyricVariant.ProviderLrc,
            ),
            LyricVariant.DefaultPriorityOrder,
        )
        assertEquals(LyricVariant.entries.toSet(), LyricVariant.DefaultPriorityOrder.toSet())
    }

    @Test
    fun customOrderRoundTripsThroughPreferenceEncoding() {
        val custom = listOf(
            LyricVariant.QqQrc,
            LyricVariant.AppleMusic,
            LyricVariant.ProviderQrc,
            LyricVariant.NeteaseYrc,
            LyricVariant.ProviderLrc,
            LyricVariant.NeteaseLrc,
            LyricVariant.QqLrc,
        )

        assertEquals(custom, decodeLyricVariantOrder(encodeLyricVariantOrder(custom)))
        assertEquals(LyricVariant.DefaultPriorityOrder, decodeLyricVariantOrder(null))
    }

    @Test
    fun normalizationAlwaysRestoresEveryVariantOnce() {
        val decoded = decodeLyricVariantOrder("unknown,QqQrc,QqQrc")

        assertEquals(LyricVariant.entries.toSet(), decoded.toSet())
        assertEquals(decoded.distinct(), decoded)
    }

    @Test
    fun sourceOverrideTakesPrecedenceOverGlobalOrder() {
        val global = LyricVariant.DefaultPriorityOrder
        val override = listOf(
            LyricVariant.ProviderQrc,
            LyricVariant.AppleMusic,
            LyricVariant.NeteaseYrc,
            LyricVariant.QqQrc,
            LyricVariant.NeteaseLrc,
            LyricVariant.QqLrc,
            LyricVariant.ProviderLrc,
        )
        val state = LyricPrioritySettingsState(
            globalOrder = global,
            sourceOverrides = mapOf("netease" to override),
        )

        assertEquals(override, state.orderFor("netease"))
        assertEquals(global, state.orderFor("qqmusic"))
        assertEquals(global, state.orderFor(null))

        val overrides = mapOf("netease" to override, "local" to global)
        assertEquals(overrides, decodeLyricVariantOverrides(encodeLyricVariantOverrides(overrides)))
        assertEquals(emptyMap<String, List<LyricVariant>>(), decodeLyricVariantOverrides("{broken"))
    }

    @Test
    fun configuredOrderSelectsAmongEquivalentWordTimedSources() {
        val apple = wordTimed(LyricSource.AM)
        val netease = wordTimed(LyricSource.NetEaseCloudMusic)
        val qq = wordTimed(LyricSource.QQMusic)
        val provider = wordTimed(LyricSource.Provider)
        val candidates = listOf(provider, qq, netease, apple)

        assertSame(apple, selectAutomaticLyric(candidates, 10_000))

        val qqFirst = listOf(
            LyricVariant.QqQrc,
            LyricVariant.NeteaseYrc,
            LyricVariant.ProviderQrc,
            LyricVariant.AppleMusic,
            LyricVariant.QqLrc,
            LyricVariant.NeteaseLrc,
            LyricVariant.ProviderLrc,
        )
        assertSame(qq, selectAutomaticLyric(candidates, 10_000, priorityOrder = qqFirst))

        val providerFirst = listOf(
            LyricVariant.ProviderQrc,
            LyricVariant.QqQrc,
            LyricVariant.NeteaseYrc,
            LyricVariant.AppleMusic,
            LyricVariant.QqLrc,
            LyricVariant.NeteaseLrc,
            LyricVariant.ProviderLrc,
        )
        assertSame(provider, selectAutomaticLyric(candidates, 10_000, priorityOrder = providerFirst))
    }

    private fun wordTimed(source: LyricSource): LyricData = LyricData(
        isVerbatim = true,
        source = source,
        lyricLine = QRCParser.parse("[1000,1000]First(1000,500) line(1500,500)", null),
    )
}
