package com.paycross.sdk.internal

import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.paycross.sdk.PayCrossFailedAttempt
import com.paycross.sdk.PayCrossFailedAttemptListener

internal object FailedAttemptListeners {
    private class Registration(val owner: LifecycleOwner, val observer: LifecycleEventObserver)

    private val registrations = LinkedHashMap<PayCrossFailedAttemptListener, Registration>()

    @MainThread
    fun add(owner: LifecycleOwner, listener: PayCrossFailedAttemptListener) {
        if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return
        remove(listener)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) remove(listener)
        }
        registrations[listener] = Registration(owner, observer)
        owner.lifecycle.addObserver(observer)
    }

    @MainThread
    fun remove(listener: PayCrossFailedAttemptListener) {
        val registration = registrations.remove(listener) ?: return
        registration.owner.lifecycle.removeObserver(registration.observer)
    }

    @MainThread
    fun deliver(attempt: PayCrossFailedAttempt) {
        registrations.keys.toList().forEach { it.onFailedAttempt(attempt) }
    }

    fun send(attempt: PayCrossFailedAttempt) {
        Handler(Looper.getMainLooper()).post { deliver(attempt) }
    }

    @MainThread
    fun clear() {
        registrations.keys.toList().forEach(::remove)
    }
}
