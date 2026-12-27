package io.github.vasilkalchev.bglivetv

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelOrderTest {
    private val all = StreamResolver.channels.take(4)
    private val names = all.map { it.name }

    @Test fun newChannelsGoLastAndRemovedOnesAreDropped() = assertEquals(
        listOf(names[2], names[0], names[1], names[3]),
        ChannelOrder.ordered(all, listOf(names[2], "Gone", names[0])).map { it.name },
    )

    @Test fun hiddenChannelsAreLeftOutInOrder() = assertEquals(
        listOf(names[0], names[3]),
        ChannelOrder.visible(all, setOf(names[1], names[2], "Gone")).map { it.name },
    )

    @Test fun foreignChannelsAreHiddenUntilTheUserChooses() {
        assertEquals(ChannelOrder.HIDDEN_BY_DEFAULT, ChannelOrder.parseHidden(null))
        assertEquals(emptySet<String>(), ChannelOrder.parseHidden(""))
        assertEquals(setOf("DW", "bTV"), ChannelOrder.parseHidden("DW\nbTV"))
    }

    @Test fun channelsHiddenByDefaultExist() = assertEquals(
        ChannelOrder.HIDDEN_BY_DEFAULT,
        StreamResolver.channels.map { it.name }.toSet().intersect(ChannelOrder.HIDDEN_BY_DEFAULT),
    )

    @Test fun neverHidesEverything() = assertEquals(all, ChannelOrder.visible(all, names.toSet()))
}
