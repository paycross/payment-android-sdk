package com.paycross.sdk.internal.api

import com.paycross.sdk.BuildConfig
import okhttp3.Interceptor
import okhttp3.Response

internal object ClientIdentity {
    private val NAME = Regex("[A-Za-z][A-Za-z0-9]{0,23}")
    private val VERSION = Regex("[0-9A-Za-z][0-9A-Za-z.+-]{0,31}")
    private val platform = "PayCross-Android/${BuildConfig.SDK_VERSION}"

    @Volatile
    private var current: String = platform

    fun userAgent(): String = current

    fun register(name: String, version: String) {
        if (!NAME.matches(name) || !VERSION.matches(version)) return
        current = "PayCross-$name/$version $platform"
    }

    fun reset() {
        current = platform
    }
}

internal class ClientIdentityInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        chain.proceed(
            chain.request().newBuilder().header("User-Agent", ClientIdentity.userAgent()).build()
        )
}
