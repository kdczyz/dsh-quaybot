package com.dsh.remote.gateway

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteInputQueueTest {

    @Test
    fun `consecutive moves are coalesced to the latest endpoint`() {
        val queue = RemoteInputQueue()
        queue.enqueue("m1", coalesce = true)
        queue.enqueue("m2", coalesce = true)
        queue.enqueue("m3", coalesce = true)
        assertEquals(1, queue.size())
        assertEquals("m3", queue.poll())
        assertFalse(queue.hasPending())
    }

    @Test
    fun `move before click keeps its order and is not reordered after the click`() {
        val queue = RemoteInputQueue()
        queue.enqueue("move", coalesce = true)
        queue.enqueue("click", coalesce = false)
        queue.enqueue("move2", coalesce = true)
        assertEquals("move", queue.poll())
        assertEquals("click", queue.poll())
        assertEquals("move2", queue.poll())
        assertFalse(queue.hasPending())
    }

    @Test
    fun `overflow drops oldest coalesced move instead of mouseup or key events`() {
        val queue = RemoteInputQueue(maxEntries = 4)
        queue.enqueue("m1", coalesce = true)
        queue.enqueue("click", coalesce = false)
        queue.enqueue("m2", coalesce = true)
        queue.enqueue("up", coalesce = false)
        queue.enqueue("m3", coalesce = true)
        assertEquals(4, queue.size())
        assertEquals("click", queue.poll())
        assertEquals("m2", queue.poll())
        assertEquals("up", queue.poll())
        assertEquals("m3", queue.poll())
    }

    @Test
    fun `clear removes pending events`() {
        val queue = RemoteInputQueue()
        queue.enqueue("a", coalesce = false)
        queue.enqueue("b", coalesce = true)
        queue.clear()
        assertFalse(queue.hasPending())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `pump delivers one event at a time and keeps discrete ordering`() = runTest {
        val sent = mutableListOf<String>()
        val pump = RemoteInputPump(this, minIntervalMs = 10L, maxEntries = 16) { text ->
            sent += text
            true
        }
        pump.enqueue("m1", coalesce = true)
        pump.enqueue("m2", coalesce = true)
        pump.enqueue("click", coalesce = false)
        pump.enqueue("m3", coalesce = true)

        runCurrent()
        assertEquals(listOf("m1"), sent)
        advanceTimeBy(10L)
        runCurrent()
        assertEquals(listOf("m1", "m2"), sent)
        advanceTimeBy(10L)
        runCurrent()
        assertEquals(listOf("m1", "m2", "click"), sent)
        advanceTimeBy(10L)
        runCurrent()
        assertEquals(listOf("m1", "m2", "click", "m3"), sent)
        pump.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `failed discrete event is retried once and does not stall later events`() = runTest {
        val attempts = mutableListOf<String>()
        var failUpOnce = true
        val pump = RemoteInputPump(this, minIntervalMs = 10L, maxEntries = 16) { text ->
            attempts += text
            if (text == "up" && failUpOnce) {
                failUpOnce = false
                false
            } else {
                true
            }
        }
        pump.enqueue("down", coalesce = false)
        pump.enqueue("up", coalesce = false)
        pump.enqueue("release", coalesce = false)

        runCurrent()
        assertEquals(listOf("down"), attempts)
        advanceTimeBy(10L)
        runCurrent()
        assertEquals(listOf("down", "up"), attempts)
        advanceTimeBy(10L)
        runCurrent()
        assertEquals(listOf("down", "up", "up"), attempts)
        advanceTimeBy(10L)
        runCurrent()
        assertEquals(listOf("down", "up", "up", "release"), attempts)
        pump.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `failed coalesced move does not stall subsequent mouseup`() = runTest {
        val attempts = mutableListOf<String>()
        val pump = RemoteInputPump(this, minIntervalMs = 10L, maxEntries = 16) { text ->
            attempts += text
            text != "move"
        }
        pump.enqueue("m0", coalesce = true)
        pump.enqueue("move", coalesce = true)
        pump.enqueue("up", coalesce = false)

        runCurrent()
        assertEquals(listOf("m0"), attempts)
        advanceTimeBy(10L)
        runCurrent()
        assertEquals(listOf("m0", "move"), attempts)
        advanceTimeBy(10L)
        runCurrent()
        assertEquals(listOf("m0", "move", "up"), attempts)
        pump.close()
    }

    @Test
    fun `closed pump ignores further input`() {
        var calls = 0
        val pump = RemoteInputPump(
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        ) {
            calls += 1
            true
        }
        pump.close()
        pump.enqueue("click", coalesce = false)
        assertTrue(calls == 0)
    }
}
