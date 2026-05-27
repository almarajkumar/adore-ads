package com.adoreapps.ai.ads.nextgen.core

import android.content.Context
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Drives one-time initialization of the GMA Next-Gen SDK.
 *
 * The next-gen `MobileAds.initialize(...)` call is documented as needing to
 * run on a background thread, so we always dispatch it on [Dispatchers.IO].
 * The completion callback is delivered on whatever thread the SDK uses.
 */
internal object MobileAdsInitializer {

    private const val TAG = "AdoreAds-NG-Init"

    private val started = AtomicBoolean(false)

    @Volatile
    var isInitialized: Boolean = false
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun initialize(context: Context, appId: String, onComplete: Runnable?) {
        if (isInitialized) {
            onComplete?.run()
            return
        }
        if (!started.compareAndSet(false, true)) {
            // Init already in flight; deliver completion when it lands.
            // Simple v1: caller's onComplete is dropped — re-add a listener queue
            // in a follow-up if we ever start initializing twice in real apps.
            Log.d(TAG, "Init already in progress; ignoring duplicate request")
            return
        }
        if (appId.isEmpty()) {
            Log.e(TAG, "applicationId is empty — set it via AdoreAdsConfig.Builder.setApplicationId(...)")
            onComplete?.run()
            return
        }
        val start = System.currentTimeMillis()
        scope.launch {
            try {
                val config = InitializationConfig.Builder(appId).build()
                MobileAds.initialize(context.applicationContext, config) { _ ->
                    isInitialized = true
                    val duration = System.currentTimeMillis() - start
                    Log.i(TAG, "Next-Gen MobileAds initialized in ${duration}ms")
                    onComplete?.run()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "MobileAds.initialize failed", t)
                started.set(false)
                onComplete?.run()
            }
        }
    }
}
