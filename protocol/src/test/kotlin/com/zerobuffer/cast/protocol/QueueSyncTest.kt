package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals

class QueueSyncTest {
    private fun reconcile(local: List<String>, sent: Set<String>, onTv: List<String>) = QueueSync.reconcile(local, sent, onTv) { it }

    @Test fun playedItemsLeaveThePhoneToo() = assertEquals(listOf("c"), reconcile(listOf("a", "b", "c"), setOf("a", "b", "c"), listOf("c")))

    @Test fun itemsAddedWhileOfflineSurvive() = assertEquals(listOf("b", "new"), reconcile(listOf("a", "b", "new"), setOf("a", "b"), listOf("b")))

    @Test fun phoneOrderWins() = assertEquals(listOf("b", "a"), reconcile(listOf("b", "a"), setOf("a", "b"), listOf("a", "b")))

    @Test fun restartedPhoneKeepsTheTvQueue() =
        assertEquals(listOf("a", "b", "new"), QueueSync.merge(listOf("a", "b"), listOf("b", "new")) { it })
}
