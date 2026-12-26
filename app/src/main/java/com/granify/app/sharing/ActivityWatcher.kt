package com.granify.app.sharing

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import java.util.concurrent.TimeUnit

/** Tells the recorder when the reader opens and leaves the app, and when the screen freezes for a moment. */
internal class ActivityWatcher(private val recorder: AppRecorder) : Application.ActivityLifecycleCallbacks {
    private var visibleActivities = 0

    override fun onActivityStarted(activity: Activity) {
        visibleActivities++
        if (visibleActivities == 1) {
            recorder.record { opened() }
            recorder.plan {
                cancelSessionEnd()
                daily()
            }
        }
        runCatching {
            activity.window.addOnFrameMetricsAvailableListener(frameListener, Handler(Looper.getMainLooper()))
        }
    }

    override fun onActivityStopped(activity: Activity) {
        runCatching { activity.window.removeOnFrameMetricsAvailableListener(frameListener) }
        visibleActivities--
        if (visibleActivities == 0 && !activity.isChangingConfigurations) {
            recorder.record { if (left()) recorder.plan { sessionEnd() } }
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    /** The very first frame includes starting up, which is slow on any phone and not a hiccup. */
    private val frameListener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        val isFirst = metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L
        val isFrozen = metrics.getMetric(FrameMetrics.TOTAL_DURATION) >= FROZEN_FRAME_NANOS
        if (isFrozen && !isFirst) recorder.record { count("frozen_frames") }
    }

    private companion object {
        val FROZEN_FRAME_NANOS = TimeUnit.MILLISECONDS.toNanos(700)
    }
}
