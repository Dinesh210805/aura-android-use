package com.aura.aura_ui.voice.live

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaPlayingTest {
    @Test fun `a player that stutters keeps the mic closed, and silence opens it`() = runTest {
        val seen = mutableListOf<Pair<Boolean, Long>>()
        flow {
            emit(true)
            repeat(10) { delay(500); emit(false); delay(300); emit(true) }
            delay(1_000)
            emit(false)
        }.settled(quietMs = 2_000).collect { seen += it to currentTime }
        assertEquals(listOf(true to 0L, false to 11_000L), seen)
    }
}
