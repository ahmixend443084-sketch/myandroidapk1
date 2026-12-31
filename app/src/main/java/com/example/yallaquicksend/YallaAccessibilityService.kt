
package com.example.yallaquicksend

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicBoolean

class YallaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: YallaAccessibilityService? = null
            private set

        private const val SEND_TAP_DURATION_MS = 40L
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private val prefs by lazy {
        getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    private val gestureInProgress = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No unnecessary event processing.
    }

    override fun onInterrupt() {
        // Active gesture callback handles its own state.
    }

    override fun onDestroy() {
        gestureInProgress.set(false)

        if (instance === this) {
            instance = null
        }

        super.onDestroy()
    }

    fun hasSavedSendPosition(): Boolean {
        return prefs.getBoolean("sendPositionSaved", false) &&
            prefs.getInt("sendPositionX", -1) >= 0 &&
            prefs.getInt("sendPositionY", -1) >= 0
    }

    fun tapSavedSendPosition(
        onComplete: ((Boolean) -> Unit)? = null
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        if (!hasSavedSendPosition()) return false

        if (!gestureInProgress.compareAndSet(false, true)) {
            return false
        }

        val x = prefs.getInt("sendPositionX", -1)
        val y = prefs.getInt("sendPositionY", -1)

        if (x < 0 || y < 0) {
            gestureInProgress.set(false)
            return false
        }

        val path = Path().apply {
            moveTo(x.toFloat(), y.toFloat())
            lineTo(x.toFloat(), y.toFloat())
        }

        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    path,
                    0L,
                    SEND_TAP_DURATION_MS
                )
            )
            .build()

        return try {
            val accepted = dispatchGesture(
                gesture,
                object : GestureResultCallback() {

                    override fun onCompleted(
                        gestureDescription: GestureDescription
                    ) {
                        gestureInProgress.set(false)
                        mainHandler.post {
                            onComplete?.invoke(true)
                        }
                    }

                    override fun onCancelled(
                        gestureDescription: GestureDescription
                    ) {
                        gestureInProgress.set(false)
                        mainHandler.post {
                            onComplete?.invoke(false)
                        }
                    }
                },
                mainHandler
            )

            if (!accepted) {
                gestureInProgress.set(false)
            }

            accepted
        } catch (_: Exception) {
            gestureInProgress.set(false)
            false
        }
    }

    fun clickVisibleSend(): Boolean {
        val root = rootInActiveWindow ?: return false

        return try {
            findAndClickSend(root)
        } catch (_: Exception) {
            false
        } finally {
            root.recycle()
        }
    }

    private fun findAndClickSend(
        node: AccessibilityNodeInfo
    ): Boolean {
        val text = node.text?.toString()
            ?.trim()
            ?.lowercase()
            .orEmpty()

        val description = node.contentDescription
            ?.toString()
            ?.trim()
            ?.lowercase()
            .orEmpty()

        val viewId = node.viewIdResourceName
            ?.lowercase()
            .orEmpty()

        val matchesSend =
            text == "send" ||
            description == "send" ||
            viewId.contains("send")

        if (
            matchesSend &&
            node.isVisibleToUser &&
            node.isEnabled
        ) {
            if (
                node.isClickable &&
                node.performAction(
                    AccessibilityNodeInfo.ACTION_CLICK
                )
            ) {
                return true
            }

            val parent = node.parent

            if (parent != null) {
                try {
                    if (
                        parent.isVisibleToUser &&
                        parent.isEnabled &&
                        parent.isClickable &&
                        parent.performAction(
                            AccessibilityNodeInfo.ACTION_CLICK
                        )
                    ) {
                        return true
                    }
                } finally {
                    parent.recycle()
                }
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue

            val clicked = try {
                findAndClickSend(child)
            } finally {
                child.recycle()
            }

            if (clicked) return true
        }

        return false
    }

    fun insertText(value: String): Boolean {
        if (value.isEmpty()) return false

        val root = rootInActiveWindow ?: return false

        return try {
            val editable = findFocusedEditable(root)
                ?: return false

            try {
                val arguments = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        value
                    )
                }

                editable.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    arguments
                )
            } finally {
                editable.recycle()
            }
        } catch (_: Exception) {
            false
        } finally {
            root.recycle()
        }
    }

    fun deleteCharacter(): Boolean {
        val root = rootInActiveWindow ?: return false

        return try {
            val editable = findFocusedEditable(root)
                ?: return false

            try {
                val text = editable.text?.toString().orEmpty()
                if (text.isEmpty()) return false

                val selectionStart =
                    editable.textSelectionStart.coerceIn(0, text.length)

                val selectionEnd =
                    editable.textSelectionEnd.coerceIn(0, text.length)

                val start: Int
                val end: Int

                if (selectionStart != selectionEnd) {
                    start = minOf(selectionStart, selectionEnd)
                    end = maxOf(selectionStart, selectionEnd)
                } else {
                    if (selectionStart <= 0) return false
                    start = selectionStart - 1
                    end = selectionStart
                }

                val updated = text.removeRange(start, end)

                val arguments = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        updated
                    )
                }

                val changed = editable.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    arguments
                )

                if (changed) {
                    val cursor = start.coerceAtMost(updated.length)

                    editable.performAction(
                        AccessibilityNodeInfo.ACTION_SET_SELECTION,
                        Bundle().apply {
                            putInt(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT,
                                cursor
                            )
                            putInt(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT,
                                cursor
                            )
                        }
                    )
                }

                changed
            } finally {
                editable.recycle()
            }
        } catch (_: Exception) {
            false
        } finally {
            root.recycle()
        }
    }

    private fun findFocusedEditable(
        node: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {
        if (
            node.isEditable &&
            node.isFocused &&
            node.isVisibleToUser
        ) {
            return AccessibilityNodeInfo.obtain(node)
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue

            val result = try {
                findFocusedEditable(child)
            } catch (_: Exception) {
                null
            } finally {
                child.recycle()
            }

            if (result != null) return result
        }

        return null
    }
}
