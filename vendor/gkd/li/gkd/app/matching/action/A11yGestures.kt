// GKD v1.13.2 | GPL-3.0-only | 2026-12-27: standalone clock, bounded callback wait.
package li.gkd.app.matching.action

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The system owns a submitted gesture. Cancelling its caller cannot retract it: keep the input lane
 * occupied until the completion/cancellation callback arrives.
 */
suspend fun AccessibilityService.awaitGesture(gesture: GestureDescription): Boolean {
    currentCoroutineContext().ensureActive()
    val result = withContext(NonCancellable) { dispatchAndAwaitGesture(gesture) }
    currentCoroutineContext().ensureActive()
    return result == GestureSegmentResult.Completed
}

private suspend fun AccessibilityService.dispatchAndAwaitGesture(
    gesture: GestureDescription,
): GestureSegmentResult {
    val capabilities = serviceInfo?.capabilities ?: 0
    if (capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES == 0) {
        return GestureSegmentResult.Rejected
    }
    val finished = CompletableDeferred<GestureSegmentResult>()
    val submitted =
        run {
            dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) {
                        finished.complete(GestureSegmentResult.Completed)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription) {
                        finished.complete(GestureSegmentResult.Cancelled)
                    }
                },
                null,
            )
        }
    if (!submitted) return GestureSegmentResult.Rejected
    // The outer swipe deliberately shields each segment from cancellation. Bound the
    // inner wait so a lost system callback cannot stop the whole recognition loop.
    return withTimeoutOrNull(2500L) { finished.await() } ?: GestureSegmentResult.Cancelled
}

suspend fun AccessibilityService.awaitSwipe(
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    durationMillis: Long,
): Boolean =
    continuousSwipe<GestureDescription.StrokeDescription>(
        startX,
        startY,
        endX,
        endY,
        durationMillis,
        create = { previous, segment ->
            val path =
                Path().apply {
                    moveTo(segment.start.x.toFloat(), segment.start.y.toFloat())
                    if (segment.start != segment.end)
                        lineTo(segment.end.x.toFloat(), segment.end.y.toFloat())
                }
            previous?.continueStroke(path, 0, segment.durationMillis, segment.continues)
                ?: GestureDescription.StrokeDescription(
                    path,
                    0,
                    segment.durationMillis,
                    segment.continues,
                )
        },
        dispatch = { dispatchAndAwaitGesture(GestureDescription.Builder().addStroke(it).build()) },
    )
