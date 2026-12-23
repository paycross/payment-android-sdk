package com.paycross.sdk.internal

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossFailedAttempt
import com.paycross.sdk.PayCrossFailedAttemptListener
import com.paycross.sdk.Recovery
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class FailedAttemptListenersTest {

    private val attempt = PayCrossFailedAttempt("tx-1", Recovery.RETRY, "retry")

    private class Owner(state: Lifecycle.State = Lifecycle.State.RESUMED) : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry

        init {
            registry.currentState = Lifecycle.State.RESUMED
            registry.currentState = state
        }
    }

    private class Recorder : PayCrossFailedAttemptListener {
        var calls = 0
        override fun onFailedAttempt(attempt: PayCrossFailedAttempt) {
            calls++
        }
    }

    @After
    fun tearDown() {
        FailedAttemptListeners.clear()
    }

    @Test
    fun `a listener stops hearing when its owner is destroyed`() {
        val owner = Owner()
        val listener = Recorder()
        PayCross.addFailedAttemptListener(owner, listener)

        FailedAttemptListeners.deliver(attempt)
        owner.registry.currentState = Lifecycle.State.CREATED
        FailedAttemptListeners.deliver(attempt)
        owner.registry.currentState = Lifecycle.State.DESTROYED
        FailedAttemptListeners.deliver(attempt)
        assertEquals(2, listener.calls)

        val late = Recorder()
        PayCross.addFailedAttemptListener(owner, late)
        FailedAttemptListeners.deliver(attempt)
        assertEquals(0, late.calls)
    }

    @Test
    fun `a recreated owner hears once per attempt`() {
        val first = Owner()
        val old = Recorder()
        PayCross.addFailedAttemptListener(first, old)
        first.registry.currentState = Lifecycle.State.DESTROYED

        val second = Owner()
        val new = Recorder()
        PayCross.addFailedAttemptListener(second, new)
        PayCross.addFailedAttemptListener(second, new)
        FailedAttemptListeners.deliver(attempt)

        assertEquals(0, old.calls)
        assertEquals(1, new.calls)
    }

    @Test
    fun `a listener shared by two owners is called once and outlives the second owner`() {
        val first = Owner()
        val second = Owner()
        val shared = Recorder()
        PayCross.addFailedAttemptListener(first, shared)
        PayCross.addFailedAttemptListener(second, shared)

        FailedAttemptListeners.deliver(attempt)
        assertEquals(1, shared.calls)

        second.registry.currentState = Lifecycle.State.DESTROYED
        FailedAttemptListeners.deliver(attempt)
        assertEquals(2, shared.calls)
    }

    @Test
    fun `a removed listener is not called and another still is`() {
        val owner = Owner()
        val removed = Recorder()
        val kept = Recorder()
        PayCross.addFailedAttemptListener(owner, removed)
        PayCross.addFailedAttemptListener(owner, kept)

        PayCross.removeFailedAttemptListener(removed)
        FailedAttemptListeners.deliver(attempt)

        assertEquals(0, removed.calls)
        assertEquals(1, kept.calls)
    }
}
