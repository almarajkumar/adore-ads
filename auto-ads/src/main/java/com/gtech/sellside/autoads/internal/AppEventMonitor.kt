package com.gtech.sellside.autoads.internal

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import com.google.android.libraries.ads.mobile.sdk.common.AdActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.fragment.NavHostFragment
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList

private const val TAG = "AppEventMonitor"

/**
 * Tracks user navigation across different Activities, Fragments, and Compose screens.
 *
 * @param application The `Application` instance, used to register for activity lifecycle events.
 * @param lifecycle The Lifecycle of the application to monitor.
 */
internal class AppEventMonitor(
  application: Application,
  lifecycle: Lifecycle
) {

  interface AppEventListener {
    fun onAppStart(activity: Activity?)

    /**
     * Called when a new screen is becoming visible (onStart).
     * @param activity The current visible Activity (context).
     */
    fun onScreenTransition(activity: Activity)
  }

  // Thread-safe list to prevent ConcurrentModificationException during iteration
  private val listeners = CopyOnWriteArrayList<AppEventListener>()

  fun addListener(listener: AppEventListener) {
    listeners.add(listener)
  }

  fun removeListener(listener: AppEventListener): Boolean {
    return listeners.remove(listener)
  }

  private val handler = Handler(Looper.getMainLooper())

  private var currentActivity: WeakReference<Activity>? = null

  // A Set backed by a WeakHashMap. Access is generally expected on the Main Thread.
  // Entries are automatically removed when the Activity is garbage collected.
  private val composeActivities = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

  // Holds a weak reference to the generic LifecycleOwner (Activity, Fragment, or Compose Entry)
  // to prevent memory leaks while allowing identity comparison (===).
  private var currentScreenRef: WeakReference<Any>? = null

  /**
   * Marks an [Activity] as one that is using Jetpack Compose for its UI.
   *
   * This suppresses the traditional Activity/Fragment lifecycle monitoring for this
   * specific activity to prevent double-counting events.
   */
  @MainThread
  fun markComposeActivity(activity: Activity) {
    composeActivities.add(activity)
  }

  /**
   * Registers a screen transition manually (e.g., from Jetpack Compose).
   * @param screenObject The object representing the new screen (e.g., a NavBackStackEntry).
   */
  @MainThread
  fun registerScreenTransition(screenObject: Any) {
    processScreenTransition(screenObject)
  }

  private fun processScreenTransition(screenObject: Any) {
    if (currentScreenRef?.get() === screenObject) {
      return
    }

    currentScreenRef = WeakReference(screenObject)

    val activityContext = currentActivity?.get()
    if (activityContext != null) {
      listeners.forEach { it.onScreenTransition(activityContext) }
    }
  }

  /**
   * Schedules a screen transition check with debouncing and race-condition handling.
   */
  private fun schedulePossibleScreenTransition(hostingActivity: Activity, screenObject: Any) {
    // Debounce: Remove pending transitions (e.g., Activity start that happened before Fragment
    // start). Every transition has multiple events that we could consider a screen transition
    // depending on the type of implementation. We only want the last one.
    handler.removeCallbacksAndMessages(null)

    val processTransitionRunnable = processTransitionRunnable@{
      // Compose Check: If the hosting activity is managed by Compose, ignore this lifecycle event.
      if (composeActivities.contains(hostingActivity)) {
        Log.d(TAG, "Compose tracker is active. Skipping traditional transition.")
        return@processTransitionRunnable
      }
      processScreenTransition(screenObject)
    }

    // Double-Post: Push to the end of the queue to allow 'markComposeActivity' to register
    // if it's being called inside a Composable's initial composition.
    handler.post {
      handler.post(processTransitionRunnable)
    }
  }

  private val lifecycleObserver = object : DefaultLifecycleObserver {
    override fun onStart(owner: LifecycleOwner) {
      Log.d(TAG, "onAppStart")
      listeners.forEach { it.onAppStart(currentActivity?.get()) }
    }
  }

  /** When false, fragment starts (e.g. bottom-tab / ViewPager switches) are NOT treated as screen
   *  transitions — only activity transitions count. Lets a host avoid an interstitial on every tab
   *  switch. Default true (AutoAds' normal fragment-aware behavior). */
  @Volatile
  var countFragmentTransitions: Boolean = true

  private val fragmentLifecycleCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
    override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
      if (!countFragmentTransitions) return
      if (f is NavHostFragment) return
      f.activity?.let { activity ->
        schedulePossibleScreenTransition(activity, f)
      }
    }
  }

  private val activityLifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
      if (activity is FragmentActivity) {
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
          fragmentLifecycleCallbacks,
          true
        )
      }
    }

    override fun onActivityStarted(activity: Activity) {
      if (activity is AdActivity) {
        Log.d(TAG, "AdActivity started, skipping screen transition tracking.")
        return
      }
      // Capture the activity reference immediately when it becomes visible
      currentActivity = WeakReference(activity)
      // For an Activity, the screen object IS the activity itself.
      schedulePossibleScreenTransition(activity, activity)
    }

    override fun onActivityResumed(activity: Activity) {
      if (activity is AdActivity) {
        return
      }
      // We also update the reference here to ensure we have the most up-to-date state
      // if accessed later, but the transition trigger happens in Started.
      currentActivity = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    override fun onActivityDestroyed(activity: Activity) {
      // Explicitly clean up the map to prevent stale bucket buildup
      composeActivities.remove(activity)

      if (activity is FragmentActivity) {
        activity.supportFragmentManager.unregisterFragmentLifecycleCallbacks(
          fragmentLifecycleCallbacks
        )
      }
    }
  }

  init {
    lifecycle.addObserver(lifecycleObserver)
    application.registerActivityLifecycleCallbacks(activityLifecycleCallbacks)
  }
}