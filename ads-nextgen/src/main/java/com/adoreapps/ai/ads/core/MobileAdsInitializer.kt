package com.adoreapps.ai.ads.core

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Drives one-time initialization of the GMA Next-Gen SDK.
 *
 * The next-gen `MobileAds.initialize(...)` call must run on a background
 * thread; we dispatch it on [Dispatchers.IO]. It also throws
 * `IllegalStateException` if any ad load is attempted before init completes
 * (legacy queued internally). [runWhenReady] provides a deferred-execution
 * queue so library load paths can fire even if the calling code races init.
 *
 * Unlike the legacy SDK, next-gen has NO `MobileAds.initialize(Context)`
 * overload that auto-reads the manifest's
 * `com.google.android.gms.ads.APPLICATION_ID` meta-data — an explicit
 * [InitializationConfig] with the app ID is required. To preserve drop-in
 * compatibility with the legacy module (where apps just declared the
 * meta-data and never called `setApplicationId(...)` on the config), this
 * initializer reads that meta-data itself when the supplied app ID is empty.
 */
object MobileAdsInitializer {

    private const val TAG = "AdoreAds-NG-Init"
    private const val MANIFEST_APP_ID_KEY = "com.google.android.gms.ads.APPLICATION_ID"
    private const val INIT_WARN_TIMEOUT_MS = 10_000L

    /**
     * How long queued ad loads wait for the FULL `MobileAds.initialize` completion callback
     * before they are flushed anyway.
     *
     * The completion callback only fires once EVERY mediation adapter has resolved — and a
     * broken/unconfigured adapter (observed: Liftoff/Vungle with no server-side App ID) times
     * out at its own 30s ceiling, holding the callback — and therefore every queued ad load —
     * hostage for the whole 30s. But the Google core adapter reports READY in ~1s (well before
     * the aggregate), and ad loads only require the CORE SDK, so there is no reason to wait for
     * the slowest third-party adapter. After this timeout we mark ready and flush: the core is
     * long since up, and any adapter still initialising simply sits out the early auctions until
     * it reports in. Each flushed action is already exception-guarded, so an over-eager flush can
     * never crash — worst case a single early load no-fills and is retried on the next request.
     */
    private const val INIT_FLUSH_TIMEOUT_MS = 5_000L

    private val started = AtomicBoolean(false)

    @Volatile
    @JvmStatic
    var isInitialized: Boolean = false
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ConcurrentLinkedQueue<Runnable>()
    private val warnHandler = android.os.Handler(android.os.Looper.getMainLooper())

    @JvmStatic
    fun initialize(context: Context, appId: String, onComplete: Runnable?) {
        if (isInitialized) {
            onComplete?.run()
            return
        }
        if (!started.compareAndSet(false, true)) {
            Log.d(TAG, "Init already in progress; ignoring duplicate request")
            return
        }
        val resolvedAppId = if (appId.isEmpty()) readAppIdFromManifest(context) else appId
        if (resolvedAppId.isEmpty()) {
            Log.e(TAG, "AdMob APP ID not found. Set it via " +
                "AdoreAdsConfig.Builder.setApplicationId(...) OR declare " +
                "<meta-data android:name=\"$MANIFEST_APP_ID_KEY\" .../> in your manifest. " +
                "Ad loads will remain queued until a valid ID is supplied.")
            // IMPORTANT: do NOT mark ready / flush — the SDK would throw on every
            // queued load. Leave init pending so a subsequent fix can re-trigger.
            started.set(false)
            onComplete?.run()
            return
        }
        val start = System.currentTimeMillis()
        Log.i("AdsDebug", "[init] MobileAds.initialize START | appId=$resolvedAppId")

        // Pure warning timer — if init takes longer than expected, log a hint
        // but DO NOT flush the queue (the SDK still isn't ready, so flushed
        // actions would crash).
        val warn = Runnable {
            if (!isInitialized) {
                Log.w(TAG, "MobileAds.initialize still pending after ${INIT_WARN_TIMEOUT_MS}ms — " +
                    "check the app ID + network. Queued actions: ${pending.size}")
            }
        }
        warnHandler.postDelayed(warn, INIT_WARN_TIMEOUT_MS)

        // Bounded flush: don't let a slow/broken mediation adapter (e.g. Vungle timing out at
        // 30s) block every queued ad load for the whole init. The Google core SDK is ready in
        // ~1s, so once this timeout elapses we flush and let ads load; lagging adapters join
        // later auctions when they report in. Idempotent with the completion callback below —
        // whichever runs first wins, the other's markReadyAndFlush is a no-op.
        val flushFallback = Runnable {
            if (!isInitialized) {
                Log.w("AdsDebug", "[init] core-ready flush after ${INIT_FLUSH_TIMEOUT_MS}ms — " +
                    "releasing ${pending.size} queued ad-load(s) without waiting for slow adapters")
                markReadyAndFlush()
            }
        }
        warnHandler.postDelayed(flushFallback, INIT_FLUSH_TIMEOUT_MS)

        scope.launch {
            try {
                // Pangle "Personalized Ads" consent, derived from the UMP-written IAB TCF
                // state. Must be set BEFORE the Pangle adapter initializes (i.e. before
                // MobileAds.initialize), or it isn't honored for this session.
                applyPangleConsent(context.applicationContext)

                // setNativeValidatorDisabled(): Next-Gen replacement for the legacy
                // `com.google.android.gms.ads.flag.NATIVE_AD_DEBUGGER_ENABLED` manifest flag,
                // which the Next-Gen SDK ignores. Suppresses the on-screen native ad validator
                // overlay (shown on test devices). Safe in production — the validator never
                // renders for real users; this only stops it on registered test devices.
                val config = InitializationConfig.Builder(resolvedAppId)
                    .setNativeValidatorDisabled()
                    .build()
                MobileAds.initialize(context.applicationContext, config) { _ ->
                    val duration = System.currentTimeMillis() - start
                    Log.i("AdsDebug", "[init] Next-Gen MobileAds initialized in ${duration}ms")
                    // Per-adapter init status — shows which mediation adapters reached READY.
                    // An adapter that is NOT_READY (or absent from this map) never enters the
                    // waterfall/bidding, so it "never triggers" regardless of dashboard setup.
                    runCatching {
                        val statusMap = MobileAds.getInitializationStatus()?.adapterStatusMap ?: emptyMap()
                        Log.i("AdsDebug", "[init] mediation adapters initialized: ${statusMap.size}")
                        statusMap.forEach { (cls, st) ->
                            Log.i("AdsDebug", "[init][adapter] $cls -> ${st.initializationState}" +
                                    " | latency=${st.latency}ms | desc='${st.description}'")
                        }
                    }.onFailure { Log.w("AdsDebug", "[init] adapter-status dump failed: ${it.message}") }
                    warnHandler.removeCallbacks(warn)
                    warnHandler.removeCallbacks(flushFallback)
                    markReadyAndFlush()
                    onComplete?.run()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "MobileAds.initialize threw", t)
                warnHandler.removeCallbacks(warn)
                started.set(false)
                onComplete?.run()
                // Don't mark ready — SDK isn't usable; let queued ops stay queued
                // for a future retry.
            }
        }
    }

    /**
     * Set Pangle's "Personalized Ads" consent from the UMP-written IAB TCF state.
     *
     * UMP stores the consent decision in the default SharedPreferences as the standard
     * IAB TCF keys. We treat personalized ads as allowed when GDPR doesn't apply, or when
     * the user granted TCF purposes 1 (store/access), 3 (create personalised-ads profile)
     * and 4 (select personalised ads). No-op (logged) if the Pangle adapter/SDK isn't on
     * the classpath, so this is safe in apps that don't bundle Pangle.
     */
    private fun applyPangleConsent(context: Context) {
        runCatching {
            val prefs = context.getSharedPreferences(
                context.packageName + "_preferences", Context.MODE_PRIVATE)
            val gdprApplies = prefs.getInt("IABTCF_gdprApplies", 0)
            val purposes = prefs.getString("IABTCF_PurposeConsents", "") ?: ""
            val personalized = gdprApplies != 1 ||
                (purposes.length >= 4 && purposes[0] == '1' && purposes[2] == '1' && purposes[3] == '1')
            val value = if (personalized)
                com.bytedance.sdk.openadsdk.api.PAGConstant.PAGPAConsentType.PAG_PA_CONSENT_TYPE_CONSENT
            else
                com.bytedance.sdk.openadsdk.api.PAGConstant.PAGPAConsentType.PAG_PA_CONSENT_TYPE_NO_CONSENT
            com.google.ads.mediation.pangle.PangleMediationAdapter.setPAConsent(value)
            Log.i(TAG, "Pangle PA consent=$personalized (gdprApplies=$gdprApplies)")
        }.onFailure { Log.w(TAG, "Pangle PA consent set skipped: ${it.message}") }
    }

    /**
     * Execute [action] now if [isInitialized], else queue it. Queued actions
     * fire in FIFO order once MobileAds initialization completes.
     */
    @JvmStatic
    fun runWhenReady(action: Runnable) {
        if (isInitialized) {
            try { action.run() } catch (t: Throwable) { Log.e(TAG, "ready action threw", t) }
            return
        }
        pending.offer(action)
        Log.d("AdsDebug", "[init] Queued ad-load (waiting for MobileAds init) — queue=${pending.size}")
    }

    private val flushed = AtomicBoolean(false)

    /**
     * Mark the SDK ready and drain the pending queue exactly once, on the main thread. Two
     * triggers can call this — the [INIT_FLUSH_TIMEOUT_MS] core-ready fallback and the real
     * `MobileAds.initialize` completion callback — so the [flushed] guard ensures the queue is
     * drained by whichever fires first; the loser is a no-op. Draining on the main thread keeps
     * ad-load calls (which must run there) off whatever thread the completion callback arrives on.
     */
    private fun markReadyAndFlush() {
        if (!flushed.compareAndSet(false, true)) {
            isInitialized = true // ensure the flag is set even for the second (no-op) caller
            return
        }
        val drain = Runnable {
            isInitialized = true
            val n = pending.size
            while (true) {
                val r = pending.poll() ?: break
                try { r.run() } catch (t: Throwable) { Log.e(TAG, "queued action threw", t) }
            }
            if (n > 0) Log.i("AdsDebug", "[init] Flushed $n queued ad-load(s)")
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            drain.run()
        } else {
            warnHandler.post(drain)
        }
    }

    private fun readAppIdFromManifest(context: Context): String {
        return try {
            val pm = context.packageManager
            val ai = pm.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            val md = ai.metaData ?: return ""
            val v = md.get(MANIFEST_APP_ID_KEY)
            when (v) {
                is String -> v
                is Int -> context.getString(v) // android:value="@string/..."
                else -> ""
            }.also {
                if (it.isNotEmpty()) Log.i(TAG, "App ID resolved from manifest meta-data")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "readAppIdFromManifest failed: ${t.message}")
            ""
        }
    }
}
