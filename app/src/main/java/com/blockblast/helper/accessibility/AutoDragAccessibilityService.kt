package com.blockblast.helper.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * AccessibilityService 기반 화면 캡처 및 무결점 원자적 3단계 드래그 실행기.
 * One UI에서 코루틴 대기 중 continueStroke가 취소(드래그취소)되는 현상을 막기 위해
 * 65ms 픽업 -> 240ms 이동 -> 65ms 안착을 onCompleted 콜백 내부에서 0ms 간격으로 동기 연결한다.
 */
class AutoDragAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 제스처 및 폴백 스크린샷 전용
    }

    override fun onInterrupt() {
        // 서비스 중단 시 호출
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
    }

    suspend fun captureScreenBitmap(): Pair<Bitmap?, Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null to -1
        }
        return suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    ContextCompat.getMainExecutor(this),
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            try {
                                val hwBuffer = screenshot.hardwareBuffer
                                val colorSpace = screenshot.colorSpace
                                val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                                hwBuffer.close()
                                val softBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap?.recycle()
                                if (cont.isActive) cont.resume(softBitmap to 0)
                            } catch (e: Exception) {
                                if (cont.isActive) cont.resume(null to -2)
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null to errorCode)
                        }
                    }
                )
            } catch (e: Exception) {
                if (cont.isActive) cont.resume(null to -3)
            }
        }
    }

    suspend fun performAtomicDrag(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        holdStartMs: Long = 65L,
        moveDurationMs: Long = 240L,
        holdEndMs: Long = 65L
    ): Boolean = suspendCancellableCoroutine { cont ->
        val downPath = Path().apply {
            moveTo(startX, startY)
            lineTo(startX, startY - 1f)
        }
        val stroke1 = GestureDescription.StrokeDescription(downPath, 0L, holdStartMs, true)
        val gesture1 = GestureDescription.Builder().addStroke(stroke1).build()

        val ok1 = dispatchGesture(
            gesture1,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (!cont.isActive) return
                    val movePath = Path().apply {
                        moveTo(startX, startY - 1f)
                        lineTo(endX, endY)
                    }
                    val stroke2 = stroke1.continueStroke(movePath, 0L, moveDurationMs, true)
                    val gesture2 = GestureDescription.Builder().addStroke(stroke2).build()

                    val ok2 = dispatchGesture(
                        gesture2,
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (!cont.isActive) return
                                val holdPath = Path().apply {
                                    moveTo(endX, endY)
                                    lineTo(endX, endY)
                                }
                                val stroke3 = stroke2.continueStroke(holdPath, 0L, holdEndMs, false)
                                val gesture3 = GestureDescription.Builder().addStroke(stroke3).build()

                                val ok3 = dispatchGesture(
                                    gesture3,
                                    object : GestureResultCallback() {
                                        override fun onCompleted(gestureDescription: GestureDescription?) {
                                            if (cont.isActive) cont.resume(true)
                                        }

                                        override fun onCancelled(gestureDescription: GestureDescription?) {
                                            if (cont.isActive) cont.resume(false)
                                        }
                                    },
                                    null
                                )
                                if (!ok3 && cont.isActive) cont.resume(false)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(false)
                            }
                        },
                        null
                    )
                    if (!ok2 && cont.isActive) cont.resume(false)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )

        if (!ok1 && cont.isActive) {
            cont.resume(false)
        }
    }

    companion object {
        @Volatile
        var instance: AutoDragAccessibilityService? = null
            private set
    }
}
