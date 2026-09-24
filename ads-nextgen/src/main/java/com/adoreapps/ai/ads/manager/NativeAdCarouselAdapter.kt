package com.adoreapps.ai.ads.manager

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.LayoutRes
import androidx.recyclerview.widget.RecyclerView
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd

/**
 * RecyclerView adapter backing the native-ad carousel (Next-Gen).
 *
 * Each page inflates [layoutId] and binds a [NativeAd] via the supplied
 * [NativeAdManager.NativeAdBinder] (next-gen has no `NativeAdView`, so asset
 * binding is app-supplied). Supports a "circular" mode that reports a very
 * large item count and maps positions modulo the real ad count, so the pager
 * can scroll endlessly in both directions.
 */
class NativeAdCarouselAdapter(
    @param:LayoutRes private val layoutId: Int,
    private val binder: NativeAdManager.NativeAdBinder?,
) : RecyclerView.Adapter<NativeAdCarouselAdapter.CarouselViewHolder>() {

    private val ads = ArrayList<NativeAd>()
    private var circular = true
    private var labelShow = false
    private var labelText: String? = null

    /** The resolved Sponsored-label decision for this placement, applied to every page. */
    fun setSponsoredLabel(show: Boolean, text: String?) {
        labelShow = show
        labelText = text
    }

    companion object {
        private const val VIRTUAL_COUNT = 1_000_000
    }

    fun setCircular(circular: Boolean) { this.circular = circular }
    fun isCircular(): Boolean = circular

    /** A start index near the middle of the virtual range, aligned to page 0. */
    fun getStartPosition(): Int {
        if (!circular || ads.isEmpty()) return 0
        val mid = VIRTUAL_COUNT / 2
        return mid - (mid % ads.size)
    }

    fun setAds(newAds: List<NativeAd>) {
        // Destroy outgoing ads that aren't being reused so their resources aren't leaked
        // (e.g. the default-pool ad when the real carousel ads replace it).
        for (old in ads) if (old !in newAds) runCatching { old.destroy() }
        ads.clear()
        ads.addAll(newAds)
        notifyDataSetChanged()
    }

    fun getAdsCount(): Int = ads.size

    /**
     * Snapshot of the ads currently held. A copy, so a caller can build `currentAds() + newAd`
     * and hand it back to [setAds] without the reused ads appearing to be missing from the new
     * list — [setAds] destroys anything absent from it.
     */
    fun currentAds(): List<NativeAd> = ArrayList(ads)

    fun destroy() {
        for (ad in ads) runCatching { ad.destroy() }
        ads.clear()
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CarouselViewHolder {
        // ViewPager2 strict-checks that pages fill BOTH dimensions with
        // match_parent. The page itself hosts the inflated ad layout; the
        // outer ViewPager2 (in adore_native_carousel.xml) is wrap_content so
        // the carousel sizes to the inflated layout's natural height.
        val page = FrameLayout(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        return CarouselViewHolder(page)
    }

    override fun onBindViewHolder(holder: CarouselViewHolder, position: Int) {
        if (ads.isEmpty()) return
        val realIndex = if (circular) position % ads.size else position
        val ad = ads[realIndex]
        val container = holder.itemView as FrameLayout
        container.removeAllViews()
        val inflated: View = LayoutInflater.from(container.context).inflate(layoutId, container, false)
        try {
            binder?.bind(ad, inflated)
        } catch (t: Throwable) {
            // Never let a binder error crash the carousel.
        }
        // Apply the resolved Sponsored-label decision to this page's own label (styled by the
        // page XML). Looked up by name to stay app-agnostic: a no-op when the layout has no such
        // view. Kept inside the page — not pinned — so the AdChoices badge stays at the card corner.
        runCatching {
            val id = inflated.resources.getIdentifier(
                "native_ad_sponsored_label", "id", inflated.context.packageName)
            if (id != 0) {
                val lbl = inflated.findViewById<android.widget.TextView?>(id)
                if (lbl != null) {
                    if (labelShow) {
                        if (!labelText.isNullOrEmpty()) lbl.text = labelText
                        lbl.visibility = View.VISIBLE
                    } else {
                        lbl.visibility = View.GONE
                    }
                }
            }
        }
        container.addView(inflated)
    }

    override fun getItemCount(): Int =
        if (ads.isEmpty()) 0 else if (circular) VIRTUAL_COUNT else ads.size

    class CarouselViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView)
}
