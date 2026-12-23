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
    private data class Registration(val owner: LifecycleOwner, val listener: PayCrossFailedAttemptListener)

    private val registrations = LinkedHashMap<Registration, LifecycleEventObserver>()

    @MainThread
    fun add(owner: LifecycleOwner, listener: PayCrossFailedAttemptListener) {
        if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return
        val registration = Registration(owner, listener)
        remove(registration)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) remove(registration)
        }
        registrations[registration] = observer
        owner.lifecycle.addObserver(observer)
    }

    @MainThread
    fun remove(listener: PayCrossFailedAttemptListener) {
        registrations.keys.filter { it.listener == listener }.forEach(::remove)
    }

    private fun remove(registration: Registration) {
        val observer = registrations.remove(registration) ?: return
        registration.owner.lifecycle.removeObserver(observer)
    }

    @MainThread
    fun deliver(attempt: PayCrossFailedAttempt) {
        registrations.keys.map { it.listener }.distinct().forEach { it.onFailedAttempt(attempt) }
    }

    fun send(attempt: PayCrossFailedAttempt) {
        Handler(Looper.getMainLooper()).post { deliver(attempt) }
    }

    @MainThread
    fun clear() {
        registrations.keys.toList().forEach(::remove)
    }
}
