package com.adoreapps.ai.ads.nextgen.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.facebook.ads.AudienceNetworkAds
import com.inmobi.sdk.InMobiSdk
import com.ironsource.mediationsdk.metadata.MetaData as IronSourceMetaData
import com.mbridge.msdk.MBridgeConstans
import com.mbridge.msdk.out.MBridgeSDKFactory
import com.unity3d.ads.metadata.MetaData
import com.unity3d.mediation.LevelPlay
import com.unity3d.mediation.LevelPlayPrivacySettings
import com.vungle.ads.VunglePrivacySettings
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Mediation network initializer for the next-gen module — mirrors the legacy
 * `AdsMobileAdsManager.initRemainingNetworksAsync` flow.
 *
 * Most of the mediation init work is handled by the GMA Next-Gen SDK's
 * `MobileAds.initialize(...)` (which calls into each adapter's `initialize`).
 * What this helper adds:
 *
 *  - Vungle / MBridge / Unity / InMobi / ironSource consent setters that need
 *    explicit propagation (the IAB TCF string from UMP covers AppLovin,
 *    Pangle 7.9+, MBridge 17.1+ automatically — older networks need manual
 *    setters).
 *  - Meta Audience Network init, which the adapter does not auto-init.
 */
object MediationInitializer {

    private const val TAG = "AdoreAds-NG-Mediation"

    /**
     * Propagate consent + initialize networks that need a manual init step.
     * Safe to call from `Application.onCreate` after consent is known.
     */
    @JvmStatic
    @JvmOverloads
    fun initializeAll(context: Context, hasConsent: Boolean, facebookEnabled: Boolean = true) {
        applyConsent(context, hasConsent)
        if (facebookEnabled) {
            initializeMetaAudienceNetwork(context)
        } else {
            Log.i(TAG, "Meta Audience Network skipped (facebookEnabled=false)")
        }
    }

    /**
     * Re-propagate consent across networks after UMP changes. Call after
     * `gatherConsent()` completes or when a user updates their preferences.
     */
    @JvmStatic
    fun applyConsent(context: Context, hasConsent: Boolean) {
        Executors.newSingleThreadExecutor().execute {
            runCatching {
                VunglePrivacySettings.setGDPRStatus(hasConsent, "v1.0.0")
                VunglePrivacySettings.setCCPAStatus(hasConsent)
            }.onFailure { Log.w(TAG, "Vungle consent set failed: ${it.message}") }

            runCatching {
                val mbridge = MBridgeSDKFactory.getMBridgeSDK()
                mbridge.setConsentStatus(
                    context,
                    if (hasConsent) MBridgeConstans.IS_SWITCH_ON else MBridgeConstans.IS_SWITCH_OFF
                )
            }.onFailure { Log.w(TAG, "MBridge consent set failed: ${it.message}") }

            runCatching {
                MetaData(context).apply {
                    set("gdpr.consent", hasConsent)
                    commit()
                }
                MetaData(context).apply {
                    set("privacy.consent", hasConsent)
                    commit()
                }
            }.onFailure { Log.w(TAG, "Unity consent set failed: ${it.message}") }

            runCatching {
                val consent = JSONObject().apply {
                    put(InMobiSdk.IM_GDPR_CONSENT_AVAILABLE, hasConsent)
                    put("gdpr", "1")
                }
                InMobiSdk.updateGDPRConsent(consent)
            }.onFailure { Log.w(TAG, "InMobi consent set failed: ${it.message}") }

            runCatching {
                @Suppress("DEPRECATION")
                LevelPlay.setConsent(hasConsent) // global GDPR; per-network setGDPRConsents requires adapter keys
                LevelPlayPrivacySettings.setCCPA(!hasConsent) // setCCPA(true) = "do not sell"
            }.onFailure { Log.w(TAG, "ironSource/LevelPlay consent set failed: ${it.message}") }

            Log.i(TAG, "Mediation consent propagated (hasConsent=$hasConsent)")
        }
    }

    /**
     * Meta Audience Network requires an explicit init separate from the GMA
     * adapter init — invoked here on the main thread with a small delay to
     * avoid class-loader pressure during cold start, matching the legacy module.
     */
    private fun initializeMetaAudienceNetwork(context: Context) {
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching {
                if (!AudienceNetworkAds.isInitialized(context)) {
                    AudienceNetworkAds.buildInitSettings(context)
                        .withInitListener { result ->
                            Log.i(TAG, "Meta init result: ${result.message}")
                        }
                        .initialize()
                } else {
                    Log.d(TAG, "Meta Audience Network already initialized")
                }
            }.onFailure { Log.e(TAG, "Meta init failed", it) }
        }, 3000L)
    }
}
