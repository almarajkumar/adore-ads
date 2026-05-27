package com.adoreapps.ai.ads.nextgen.wrapper

import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError

/**
 * Wraps a GMA Next-Gen SDK error so consumer code does not need to import
 * the next-gen package directly.
 *
 * Construct from either a [LoadAdError] (load-time failure) or a
 * [FullScreenContentError] (show-time failure).
 *
 * `code` is the next-gen `ErrorCode` enum name (e.g. `"NETWORK_ERROR"`,
 * `"NO_FILL"`, `"INTERNAL_ERROR"`). The next-gen SDK no longer exposes a
 * stable integer code or domain like the legacy SDK did.
 */
class ApAdError private constructor(
    val code: String,
    val message: String,
) {

    override fun toString(): String =
        "ApAdError(code='$code', message='$message')"

    companion object {
        @JvmStatic
        fun from(error: LoadAdError): ApAdError =
            ApAdError(
                code = error.code.name,
                message = error.message ?: "",
            )

        @JvmStatic
        fun from(error: FullScreenContentError): ApAdError =
            ApAdError(
                code = error.code.name,
                message = error.message ?: "",
            )

        @JvmStatic
        fun unknown(message: String): ApAdError =
            ApAdError(code = "UNKNOWN", message = message)
    }
}
