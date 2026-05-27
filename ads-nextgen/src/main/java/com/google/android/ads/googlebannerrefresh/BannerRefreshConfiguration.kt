package com.google.android.ads.googlebannerrefresh

import android.util.Log

/**
 * Configuration for banner refresh — API-compatible with the legacy `:ads`
 * module's type so app code that builds a `BannerRefreshConfiguration` and
 * passes it to {@code BannerAdManager.setSmartRefreshConfiguration(...)}
 * compiles unchanged.
 *
 * On the Next-Gen SDK, banner `AdView`s refresh internally, so this config is
 * accepted best-effort: [defaultRefreshRateInSeconds] / [adsBufferSize] are
 * retained for parity but the SDK manages the actual refresh cadence.
 */
class BannerRefreshConfiguration
private constructor(
    val adsBufferSize: Int,
    val defaultRefreshRateInSeconds: Int,
    val adSourceRefreshRatesInSeconds: Map<String, Int>,
) {
    class Builder {
        internal var adsBufferSize: Int = DEFAULT_ADS_BUFFER_SIZE
        internal var defaultRefreshRateInSeconds: Int = DEFAULT_REFRESH_RATE
        internal var adSourceRefreshRatesInSeconds: Map<String, Int> = emptyMap()

        fun setAdsBufferSize(adsBufferSize: Int): Builder {
            val clamped = adsBufferSize.coerceIn(MIN_ADS_BUFFER_SIZE, MAX_ADS_BUFFER_SIZE)
            if (clamped != adsBufferSize) Log.w(TAG, "ads buffer $adsBufferSize -> $clamped")
            this.adsBufferSize = clamped
            return this
        }

        fun setDefaultRefreshRateInSeconds(defaultRefreshRateInSeconds: Int): Builder {
            this.defaultRefreshRateInSeconds = clampRate(defaultRefreshRateInSeconds)
            return this
        }

        fun setAdSourceRefreshRatesInSeconds(rates: Map<String, Int>): Builder {
            val clamped = mutableMapOf<String, Int>()
            rates.forEach { (id, rate) -> clamped[id] = clampRate(rate) }
            this.adSourceRefreshRatesInSeconds = clamped
            return this
        }

        private fun clampRate(value: Int): Int {
            val clamped = value.coerceIn(MIN_REFRESH_RATE, MAX_REFRESH_RATE)
            if (clamped != value) Log.w(TAG, "refresh rate ${value}s -> ${clamped}s")
            return clamped
        }

        fun build(): BannerRefreshConfiguration =
            BannerRefreshConfiguration(adsBufferSize, defaultRefreshRateInSeconds, adSourceRefreshRatesInSeconds)
    }

    private companion object {
        const val TAG = "BannerRefreshConfig"
        const val MIN_ADS_BUFFER_SIZE = 1
        const val MAX_ADS_BUFFER_SIZE = 10
        const val MIN_REFRESH_RATE = 5
        const val MAX_REFRESH_RATE = 150
        const val DEFAULT_ADS_BUFFER_SIZE = 3
        const val DEFAULT_REFRESH_RATE = 120
    }
}
