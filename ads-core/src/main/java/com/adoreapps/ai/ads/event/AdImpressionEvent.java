package com.adoreapps.ai.ads.event;

/**
 * SDK-neutral representation of an ad impression / paid event.
 *
 * <p>Both {@code :ads} (legacy GMA) and {@code :ads-nextgen} (GMA Next-Gen)
 * convert their SDK-specific impression payloads ({@code AdValue}/{@code ResponseInfo}
 * in legacy; the next-gen equivalents) into this type before forwarding to
 * shared analytics sinks ({@link AdAnalytics}).
 *
 * <p>This keeps the {@code :ads-core} module free of any GMA dependency.
 */
public final class AdImpressionEvent {

    private final AdType adType;
    private final String adUnitId;
    private final String mediationAdapter;

    /** Revenue value in micros (1_000_000 = 1.0 of currency). 0 if not paid. */
    private final long valueMicros;

    /** ISO 4217 currency code (e.g. "USD"). Empty if not paid. */
    private final String currencyCode;

    /** Precision: "PUBLISHER_PROVIDED", "ESTIMATED", "PRECISE", or empty. */
    private final String precision;

    private AdImpressionEvent(Builder b) {
        this.adType = b.adType;
        this.adUnitId = b.adUnitId != null ? b.adUnitId : "";
        this.mediationAdapter = b.mediationAdapter != null ? b.mediationAdapter : "";
        this.valueMicros = b.valueMicros;
        this.currencyCode = b.currencyCode != null ? b.currencyCode : "";
        this.precision = b.precision != null ? b.precision : "";
    }

    public AdType getAdType() { return adType; }
    public String getAdUnitId() { return adUnitId; }
    public String getMediationAdapter() { return mediationAdapter; }
    public long getValueMicros() { return valueMicros; }
    public String getCurrencyCode() { return currencyCode; }
    public String getPrecision() { return precision; }

    /** Convenience: revenue as a double in the configured currency. */
    public double getValue() {
        return valueMicros / 1_000_000.0;
    }

    public static class Builder {
        private AdType adType;
        private String adUnitId;
        private String mediationAdapter;
        private long valueMicros;
        private String currencyCode;
        private String precision;

        public Builder setAdType(AdType type) { this.adType = type; return this; }
        public Builder setAdUnitId(String id) { this.adUnitId = id; return this; }
        public Builder setMediationAdapter(String adapter) { this.mediationAdapter = adapter; return this; }
        public Builder setValueMicros(long micros) { this.valueMicros = micros; return this; }
        public Builder setCurrencyCode(String code) { this.currencyCode = code; return this; }
        public Builder setPrecision(String precision) { this.precision = precision; return this; }

        public AdImpressionEvent build() {
            return new AdImpressionEvent(this);
        }
    }
}
