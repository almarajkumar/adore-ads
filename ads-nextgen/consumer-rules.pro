# Keep public API surface so consumers can call into AdoreAds reflectively if needed.
-keep class com.adoreapps.ai.ads.AdoreAds { *; }
-keep class com.adoreapps.ai.ads.AdCallback { *; }
-keep class com.adoreapps.ai.ads.nextgen.wrapper.** { *; }
