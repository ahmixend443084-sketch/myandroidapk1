package com.example.yallaquicksend

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

object KeyboardBridge {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastMessage = ""

    @Volatile
    private var lastMessageTime = 0L

    fun insert(context: Context, value: String): Boolean {
        val service = YallaAccessibilityService.instance

        if (service == null) {
            showMessageOnce(
                context,
                "FLASH Accessibility enable karo"
            )
            return false
        }

        val success = try {
            service.insertText(value)
        } catch (_: Exception) {
            false
        }

        if (!success) {
            showMessageOnce(
                context,
                "Yalla ka message field select karo"
            )
        }

        return success
    }

    private fun showMessageOnce(
        context: Context,
        message: String
    ) {
        val now = System.currentTimeMillis()

        synchronized(this) {
            if (
                lastMessage == message &&
                now - lastMessageTime < 2000L
            ) {
                return
            }

            lastMessage = message
            lastMessageTime = now
        }

        mainHandler.post {
            Toast.makeText(
                context.applicationContext,
                message,
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
