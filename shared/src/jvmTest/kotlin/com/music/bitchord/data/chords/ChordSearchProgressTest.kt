package com.music.azmusic.data.chords

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChordSearchProgressTest {
    @Test fun fastProviderDoesNotWaitForSlowProvider() = runBlocking {
        withTimeout(5_000) {
            val slow = CompletableDeferred<Unit>()
            val firstResult = CompletableDeferred<ChordSearchProgress>()
            val finished = CompletableDeferred<ChordSearchProgress>()
            val version = ChordVersion("Song", "Artist", "1", "https://tabs.ultimate-guitar.com/tab/a/song-1")
            val job = launch {
                var latest = ChordSearchProgress()
                chordSearchFlow { source ->
                    if (source == ChordSource.ULTIMATE_GUITAR) listOf(version)
                    else { slow.await(); emptyList() }
                }.collect {
                    latest = it
                    if (it.versions.isNotEmpty()) firstResult.complete(it)
                }
                finished.complete(latest)
            }
            val early = firstResult.await()
            assertEquals(listOf(version), early.versions)
            assertTrue(early.pending.isNotEmpty())
            slow.complete(Unit)
            assertTrue(finished.await().pending.isEmpty())
            job.join()
        }
    }

    @Test fun providerFailureDoesNotDiscardSuccessfulResults() = runBlocking {
        val version = ChordVersion("Song", "Artist", "", "https://www.chordtela.com/song.html", ChordSource.CHORDTELA)
        val states = chordSearchFlow { source ->
            when (source) {
                ChordSource.CHORDTELA -> listOf(version)
                ChordSource.CHORD_INDONESIA -> emptyList()
                else -> error("Provider unavailable")
            }
        }.toList()
        assertEquals(3, states.first().pending.size)
        assertEquals(listOf(version), states.last().versions)
        assertEquals(listOf(ChordSource.ULTIMATE_GUITAR), states.last().unavailable)
        assertTrue(states.last().pending.isEmpty())
    }

    @Test fun stoppingCollectionCancelsPendingProviderWork() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            chordSearchFlow { source ->
                if (source == ChordSource.ULTIMATE_GUITAR) {
                    started.await()
                    emptyList()
                } else {
                    try { started.complete(Unit); awaitCancellation() }
                    finally { stopped.complete(Unit) }
                }
            }.first { it.pending.size < ChordSource.entries.size }
            stopped.await()
        }
    }
}
