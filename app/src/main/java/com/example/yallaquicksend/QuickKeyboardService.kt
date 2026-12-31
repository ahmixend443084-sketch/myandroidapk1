
package com.example.yallaquicksend

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import java.util.ArrayDeque

class QuickKeyboardService : InputMethodService() {

    companion object {
        @Volatile
        var instance: QuickKeyboardService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())

    private var numbersMode = false
    private var uppercaseMode = false
    private var autoDrop = false
    private var speedBased = true
    private var enterSend = true
    private var turboMode = true
    private var stopped = true

    private var keyboardSize = 100
    private var delayMs = 0
    private var alphabetCount = 3
    private var duplicateFireCount = 1

    private lateinit var keyboardRoot: LinearLayout
    private var keyboardRows: LinearLayout? = null

    private var autoDropCount = 0
    private var autoSendInProgress = false

    private val pendingMessages = ArrayDeque<String>()
    private val deferredText = ArrayDeque<String>()
    private val duplicateQueue = ArrayDeque<String>()

    private var duplicateSendInProgress = false

    private val maxPendingAutoSends = 20
    private val maxDeferredTextItems = 500
    private val maxDuplicateQueueItems = 100

    private var deletePressed = false

    private val deleteInitialDelay = 50L
    private val deleteRepeatDelay = 50L
    private val minimumCommitSettleMs = 0L

    // Har separate drop ke darmiyan chhota gap.
    private val duplicateInterSendDelayMs = 100L

    private val prefs: SharedPreferences by lazy {
        getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    private val surfaceColor = Color.rgb(248, 249, 253)
    private val keyColor = Color.WHITE
    private val functionColor = Color.rgb(229, 233, 243)
    private val textColor = Color.rgb(32, 33, 38)
    private val purpleColor = Color.rgb(111, 54, 220)
    private val purpleLight = Color.rgb(239, 230, 255)
    private val sendBlue = Color.rgb(30, 112, 242)
    private val borderColor = Color.rgb(224, 228, 237)

    private val deleteRepeatRunnable = object : Runnable {
        override fun run() {
            if (stopped || !deletePressed) return

            deleteCharacter()

            if (!stopped && deletePressed) {
                handler.postDelayed(this, deleteRepeatDelay)
            }
        }
    }

    private val autoSendRunnable = object : Runnable {
        override fun run() {
            if (stopped || !autoDrop || pendingMessages.isEmpty()) {
                autoSendInProgress = false
                return
            }

            sendAutomaticAction { success ->
                handler.post {
                    if (stopped || !autoDrop) {
                        autoSendInProgress = false
                        return@post
                    }

                    if (success) {
                        if (pendingMessages.isNotEmpty()) {
                            pendingMessages.removeFirst()
                        }

                        autoSendInProgress = false
                        processDeferredText()
                        processAutoSendQueue()
                        processDuplicateQueue()
                    } else {
                        autoSendInProgress = false
                        pendingMessages.clear()
                        deferredText.clear()
                        autoDropCount = 0

                        showToast(
                            "Auto Send fail: Yalla screen aur Send position check karo"
                        )

                        processDuplicateQueue()
                    }
                }
            }
        }
    }

    private val queueRetryRunnable = object : Runnable {
        override fun run() {
            if (!stopped && autoDrop) {
                processAutoSendQueue()
            }
        }
    }

    private val settingsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->

            val supportedKey = key in setOf(
                "keyboardSize",
                "autoDrop",
                "speedBased",
                "enterSend",
                "delay",
                "alphabetCount",
                "autoDropQuantity",
                "uppercaseMode",
                "turboMode",
                "duplicateFireCount"
            )

            if (supportedKey) {
                handler.post {
                    if (stopped) return@post

                    val previousAutoDrop = autoDrop
                    loadSettings()

                    if (previousAutoDrop && !autoDrop) {
                        stopAutoSendActions()
                    }

                    val needsRedraw =
                        key == "keyboardSize" ||
                        key == "uppercaseMode" ||
                        key == "turboMode"

                    if (needsRedraw && ::keyboardRoot.isInitialized) {
                        renderKeys()
                    }

                    if (autoDrop) {
                        processAutoSendQueue()
                    }

                    processDuplicateQueue()
                }
            }
        }

    override fun onCreate() {
        super.onCreate()
        loadSettings()
        prefs.registerOnSharedPreferenceChangeListener(settingsListener)
    }

    private fun loadSettings() {
        autoDrop = prefs.getBoolean("autoDrop", false)
        speedBased = prefs.getBoolean("speedBased", true)
        enterSend = prefs.getBoolean("enterSend", true)
        turboMode = prefs.getBoolean("turboMode", true)

        keyboardSize = prefs.getInt("keyboardSize", 100)
            .coerceIn(50, 200)

        delayMs = prefs.getInt("delay", 0)
            .coerceIn(0, 5000)

        alphabetCount = prefs.getInt(
            "alphabetCount",
            prefs.getInt("autoDropQuantity", 3)
        ).coerceIn(1, 10)

        duplicateFireCount = prefs.getInt(
            "duplicateFireCount",
            1
        ).coerceIn(1, 5)

        uppercaseMode = prefs.getBoolean("uppercaseMode", false)
    }

    override fun onCreateInputView(): View {
        loadSettings()
        stopped = false
        instance = this
        return buildKeyboard()
    }

    override fun onStartInputView(
        info: EditorInfo?,
        restarting: Boolean
    ) {
        super.onStartInputView(info, restarting)

        loadSettings()
        stopped = false
        instance = this

        if (::keyboardRoot.isInitialized) {
            renderKeys()
        }

        handler.post {
            if (!stopped && autoDrop) {
                processAutoSendQueue()
            }

            processDuplicateQueue()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        stopped = true

        if (instance === this) {
            instance = null
        }

        stopPendingActions()
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        stopped = true

        if (instance === this) {
            instance = null
        }

        stopPendingActions()
        prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        super.onDestroy()
    }

    fun typeVoiceText(value: String) {
        if (value.isEmpty()) return

        handler.post {
            if (!stopped && instance === this) {
                typeText(value)
            }
        }
    }

    fun insertVoiceText(value: String) {
        typeVoiceText(value)
    }

    private fun stopAutoSendActions() {
        handler.removeCallbacks(autoSendRunnable)
        handler.removeCallbacks(queueRetryRunnable)

        autoSendInProgress = false
        pendingMessages.clear()
        deferredText.clear()
    }

    private fun stopPendingActions() {
        deletePressed = false
        handler.removeCallbacks(deleteRepeatRunnable)

        handler.removeCallbacksAndMessages(null)

        stopAutoSendActions()

        duplicateQueue.clear()
        duplicateSendInProgress = false
        autoDropCount = 0
    }

    private fun buildKeyboard(): View {
        keyboardRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))

            background = GradientDrawable().apply {
                cornerRadius = dp(17).toFloat()
                setColor(surfaceColor)
                setStroke(dp(1), borderColor)
            }
        }

        keyboardRows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        keyboardRoot.addView(
            keyboardRows,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        renderKeys()
        return keyboardRoot
    }

    private fun renderKeys() {
        if (!::keyboardRoot.isInitialized || stopped) return

        loadSettings()

        val rows = keyboardRows ?: return
        rows.removeAllViews()

        if (numbersMode) {
            addReservedToolbarSpace(rows)
            renderNumberPad(rows)
        } else {
            addToolbar(rows)
            renderAlphabetKeys(rows)
        }

        keyboardRoot.requestLayout()
        keyboardRoot.invalidate()
    }

    private fun addReservedToolbarSpace(parent: LinearLayout) {
        parent.addView(
            View(this),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(keyHeight() + 4)
            )
        )
    }

    private fun addToolbar(parent: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        addToolbarButton(row, "ABC", !numbersMode, 1f) {
            numbersMode = false
            renderKeys()
        }

        addToolbarButton(row, "123", numbersMode, 1f) {
            numbersMode = true
            renderKeys()
        }

        addToolbarButton(row, "⚡", turboMode, 0.8f) {
            turboMode = !turboMode

            prefs.edit()
                .putBoolean("turboMode", turboMode)
                .apply()

            loadSettings()
            renderKeys()

            showToast(
                if (turboMode) {
                    "⚡ Turbo ON"
                } else {
                    "Turbo OFF: configured delay"
                }
            )
        }

        addToolbarButton(row, "😊", false, 0.8f) {
            typeText("😊")
        }

        addToolbarButton(row, "⚙", false, 0.8f) {
            showToast("FLASH settings app mein kholen")
        }

        addToolbarButton(row, "🌐", false, 0.8f) {
            showToast("Language settings abhi configure karni hain")
        }

        parent.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(keyHeight() + 4)
            )
        )
    }

    private fun addToolbarButton(
        row: LinearLayout,
        label: String,
        active: Boolean,
        weight: Float,
        action: () -> Unit
    ) {
        val size = if (label.length > 2) {
            scaledTextSize(12f)
        } else {
            scaledTextSize(18f)
        }

        row.addView(
            makeButton(
                label,
                size,
                highlighted = active,
                functionKey = true,
                action = action
            ),
            LinearLayout.LayoutParams(
                0,
                dp(keyHeight()),
                weight
            ).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
        )
    }

    private fun renderAlphabetKeys(rows: LinearLayout) {
        addKeyRow(
            rows,
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
        )

        addKeyRow(
            rows,
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
        )

        addKeyRow(
            rows,
            listOf("SHIFT", "z", "x", "c", "v", "b", "n", "m", "⌫"),
            listOf(1.35f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1.25f)
        ) { key ->
            when (key) {
                "SHIFT" -> {
                    uppercaseMode = !uppercaseMode
                    prefs.edit()
                        .putBoolean("uppercaseMode", uppercaseMode)
                        .apply()
                    renderKeys()
                }

                "⌫" -> deleteCharacter()

                else -> typeKeyboardKey(
                    if (uppercaseMode) key.uppercase() else key
                )
            }
        }

        addKeyRow(
            rows,
            listOf("?123", ",", "SPACE", ".", "SEND"),
            listOf(1.35f, 0.75f, 3.5f, 0.7f, 1.5f)
        ) { key ->
            when (key) {
                "?123" -> {
                    numbersMode = true
                    renderKeys()
                }

                "," -> typeText(",")
                "SPACE" -> typeText(" ")
                "." -> typeText(".")
                "SEND" -> handleEnter()
            }
        }
    }

    private fun renderNumberPad(rows: LinearLayout) {
        val totalHeight = totalKeyRowsHeight()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        listOf("ABC", "+", "-", "*", "/").forEach { label ->
            addWeightedSideKey(left, label) {
                when (label) {
                    "ABC" -> {
                        numbersMode = false
                        renderKeys()
                    }

                    else -> typeText(label)
                }
            }
        }

        content.addView(
            left,
            LinearLayout.LayoutParams(0, dp(totalHeight), 0.85f)
        )

        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf(",", "0", ".")
        ).forEach { keys ->
            addKeyRow(grid, keys) { key ->
                if (key.length == 1 && key[0].isDigit()) {
                    typeKeyboardKey(key)
                } else {
                    typeText(key)
                }
            }
        }

        content.addView(
            grid,
            LinearLayout.LayoutParams(0, dp(totalHeight), 3f)
        )

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        actions.addView(
            makeButton(
                "⌫",
                scaledTextSize(21f),
                functionKey = true
            ) {
                deleteCharacter()
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
        )

        actions.addView(
            makeButton(
                "➤\nSend",
                scaledTextSize(16f),
                highlighted = true,
                functionKey = true
            ) {
                handleEnter()
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                3f
            ).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
        )

        content.addView(
            actions,
            LinearLayout.LayoutParams(0, dp(totalHeight), 0.85f)
        )

        rows.addView(
            content,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(totalHeight)
            )
        )
    }

    private fun addWeightedSideKey(
        parent: LinearLayout,
        label: String,
        highlighted: Boolean = false,
        action: () -> Unit
    ) {
        parent.addView(
            makeButton(
                label,
                scaledTextSize(if (label == "ABC") 13f else 21f),
                highlighted = highlighted,
                functionKey = true,
                action = action
            ),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
        )
    }

    private fun addKeyRow(
        parent: LinearLayout,
        keys: List<String>,
        weights: List<Float> = List(keys.size) { 1f },
        customAction: ((String) -> Unit)? = null
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        keys.forEachIndexed { index, key ->
            val display = when (key) {
                "SHIFT" -> if (uppercaseMode) "⬆" else "⇧"
                "SPACE" -> "English"
                else -> if (key.length == 1 && key[0].isLetter()) {
                    if (uppercaseMode) key.uppercase() else key
                } else {
                    key
                }
            }

            val size = when (key) {
                "SPACE" -> scaledTextSize(11f)
                "SEND", "?123" -> scaledTextSize(12f)
                "SHIFT", "⌫" -> scaledTextSize(19f)
                else -> keyTextSize()
            }

            val isFunction =
                key in listOf("SHIFT", "⌫", "?123", "SEND")

            row.addView(
                makeButton(
                    display,
                    size,
                    highlighted = key == "SEND",
                    functionKey = isFunction
                ) {
                    if (customAction != null) {
                        customAction(key)
                    } else {
                        if (
                            key.length == 1 &&
                            key[0].isLetterOrDigit()
                        ) {
                            typeKeyboardKey(display)
                        } else {
                            typeText(display)
                        }
                    }
                },
                LinearLayout.LayoutParams(
                    0,
                    dp(keyHeight()),
                    weights.getOrElse(index) { 1f }
                ).apply {
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
            )
        }

        parent.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(keyHeight() + 4)
            )
        )
    }

    private fun makeButton(
        label: String,
        textSize: Float,
        highlighted: Boolean = false,
        functionKey: Boolean = false,
        action: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            this.textSize = textSize
            isAllCaps = false
            typeface = Typeface.create(
                "sans-serif-medium",
                Typeface.NORMAL
            )
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0

            setTextColor(
                when {
                    highlighted -> Color.WHITE
                    label == "SEND" -> purpleColor
                    else -> textColor
                }
            )

            setPadding(dp(1), dp(1), dp(1), dp(1))
            stateListAnimator = null
            isHapticFeedbackEnabled = false

            background = GradientDrawable().apply {
                cornerRadius = dp(9).toFloat()

                setColor(
                    when {
                        highlighted -> sendBlue
                        label == "ABC" -> purpleLight
                        label == "SEND" -> purpleLight
                        functionKey -> functionColor
                        else -> keyColor
                    }
                )

                if (!highlighted && !functionKey) {
                    setStroke(dp(1), borderColor)
                }
            }

            if (label == "⌫") {
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            if (!stopped) {
                                deletePressed = true
                                handler.removeCallbacks(
                                    deleteRepeatRunnable
                                )
                                deleteCharacter()
                                handler.postDelayed(
                                    deleteRepeatRunnable,
                                    deleteInitialDelay
                                )
                                view.isPressed = true
                            }
                            true
                        }

                        MotionEvent.ACTION_UP,
                        MotionEvent.ACTION_CANCEL -> {
                            deletePressed = false
                            handler.removeCallbacks(
                                deleteRepeatRunnable
                            )
                            view.isPressed = false
                            true
                        }

                        MotionEvent.ACTION_MOVE -> {
                            val inside =
                                event.x >= 0 &&
                                event.x < view.width &&
                                event.y >= 0 &&
                                event.y < view.height

                            if (!inside && deletePressed) {
                                deletePressed = false
                                handler.removeCallbacks(
                                    deleteRepeatRunnable
                                )
                            }
                            true
                        }

                        else -> true
                    }
                }
            } else {
                setOnClickListener {
                    if (!stopped) action()
                }
            }
        }
    }

    // Quantity ke mutabiq har character ko separate queue mein rakhta hai.
    private fun typeKeyboardKey(value: String) {
        if (stopped || value.isEmpty()) return

        val isSingleLetterOrDigit =
            value.length == 1 && value[0].isLetterOrDigit()

        if (!isSingleLetterOrDigit || duplicateFireCount <= 1) {
            typeText(value)
            return
        }

        if (
            duplicateQueue.size + duplicateFireCount >
            maxDuplicateQueueItems
        ) {
            showToast("FLASH: Duplicate queue full")
            return
        }

        repeat(duplicateFireCount) {
            duplicateQueue.addLast(value)
        }

        processDuplicateQueue()
    }

    // Ek character commit, phir uska send action complete hone ka wait.
    // Uske baad hi agla repeated character commit hota hai.
    private fun processDuplicateQueue() {
        if (
            stopped ||
            duplicateSendInProgress ||
            autoSendInProgress ||
            duplicateQueue.isEmpty()
        ) {
            return
        }

        if (autoDrop && pendingMessages.isNotEmpty()) {
            processAutoSendQueue()
            return
        }

        val connection = currentInputConnection ?: return
        val nextText = duplicateQueue.peekFirst() ?: return

        duplicateSendInProgress = true

        val committed = try {
            connection.commitText(nextText, 1)
        } catch (_: Exception) {
            false
        }

        if (!committed) {
            duplicateSendInProgress = false
            duplicateQueue.clear()
            showToast("FLASH: Text commit fail")
            processDeferredText()
            processAutoSendQueue()
            return
        }

        try {
            connection.finishComposingText()
        } catch (_: Exception) {
        }

        sendDuplicateAction { success ->
            handler.post {
                if (stopped) return@post

                if (success) {
                    if (duplicateQueue.isNotEmpty()) {
                        duplicateQueue.removeFirst()
                    }

                    if (duplicateQueue.isNotEmpty()) {
                        handler.postDelayed(
                            {
                                if (!stopped) {
                                    duplicateSendInProgress = false
                                    processDuplicateQueue()
                                }
                            },
                            duplicateInterSendDelayMs
                        )
                    } else {
                        duplicateSendInProgress = false
                        processDeferredText()
                        processAutoSendQueue()
                    }
                } else {
                    duplicateSendInProgress = false
                    duplicateQueue.clear()

                    showToast(
                        "Duplicate Fire fail: Yalla Send position check karo"
                    )

                    processDeferredText()
                    processAutoSendQueue()
                }
            }
        }
    }

    private fun sendDuplicateAction(
        onComplete: (Boolean) -> Unit
    ) {
        if (stopped) {
            onComplete(false)
            return
        }

        val service = YallaAccessibilityService.instance

        if (service == null) {
            showToast("FLASH: Accessibility Service ON karo")
            onComplete(false)
            return
        }

        if (service.hasSavedSendPosition()) {
            val accepted = service.tapSavedSendPosition { success ->
                onComplete(success)
            }

            if (accepted) return
        }

        onComplete(service.clickVisibleSend())
    }

    private fun typeText(value: String) {
        if (stopped || value.isEmpty()) return

        if (
            duplicateSendInProgress ||
            (autoDrop && autoSendInProgress)
        ) {
            if (deferredText.size < maxDeferredTextItems) {
                deferredText.addLast(value)
            } else {
                showToast("FLASH: Text queue full")
            }
            return
        }

        val connection = currentInputConnection ?: return

        val committed = try {
            connection.commitText(value, 1)
        } catch (_: Exception) {
            false
        }

        if (!committed || !autoDrop) return

        val threshold = alphabetCount.coerceIn(1, 10)
        autoDropCount += value.count { it.isLetterOrDigit() }

        while (autoDropCount >= threshold) {
            if (pendingMessages.size >= maxPendingAutoSends) {
                showToast("FLASH: Send queue full")
                autoDropCount = 0
                return
            }

            autoDropCount -= threshold
            pendingMessages.addLast("SEND")
        }

        processAutoSendQueue()
    }

    private fun processDeferredText() {
        if (
            stopped ||
            duplicateSendInProgress ||
            autoSendInProgress
        ) {
            return
        }

        while (
            deferredText.isNotEmpty() &&
            !duplicateSendInProgress &&
            !autoSendInProgress
        ) {
            val nextText = deferredText.removeFirst()
            typeText(nextText)
        }
    }

    private fun queueAutomaticSend(message: String) {
        if (stopped || !autoDrop || message.isEmpty()) return

        if (pendingMessages.size >= maxPendingAutoSends) {
            showToast("FLASH: Send queue full")
            return
        }

        pendingMessages.addLast(message)
        processAutoSendQueue()
    }

    private fun processAutoSendQueue() {
        if (
            stopped ||
            !autoDrop ||
            autoSendInProgress ||
            duplicateSendInProgress ||
            pendingMessages.isEmpty()
        ) {
            return
        }

        val connection = currentInputConnection ?: return

        autoSendInProgress = true

        try {
            connection.finishComposingText()
        } catch (_: Exception) {
        }

        val configuredWait = when {
            turboMode -> 0L
            speedBased -> delayMs.toLong()
            else -> 0L
        }

        val actualWait = maxOf(
            configuredWait,
            minimumCommitSettleMs
        )

        handler.removeCallbacks(autoSendRunnable)
        handler.postDelayed(autoSendRunnable, actualWait)
    }

    private fun deleteCharacter() {
        if (stopped) return

        val connection = currentInputConnection ?: return

        try {
            val deleted = connection.deleteSurroundingText(1, 0)

            if (!deleted) {
                connection.sendKeyEvent(
                    KeyEvent(
                        KeyEvent.ACTION_DOWN,
                        KeyEvent.KEYCODE_DEL
                    )
                )
                connection.sendKeyEvent(
                    KeyEvent(
                        KeyEvent.ACTION_UP,
                        KeyEvent.KEYCODE_DEL
                    )
                )
            }

            if (autoDropCount > 0) {
                autoDropCount = (autoDropCount - 1).coerceAtLeast(0)
            }
        } catch (_: Exception) {
        }
    }

    private fun handleEnter() {
        if (stopped) return

        loadSettings()

        if (enterSend) {
            sendManualAction()
        } else {
            sendEnterKey()
        }
    }

    private fun sendEnterKey() {
        val connection = currentInputConnection ?: return

        try {
            connection.sendKeyEvent(
                KeyEvent(
                    KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_ENTER
                )
            )
            connection.sendKeyEvent(
                KeyEvent(
                    KeyEvent.ACTION_UP,
                    KeyEvent.KEYCODE_ENTER
                )
            )
        } catch (_: Exception) {
        }
    }

    private fun sendManualAction() {
        val service = YallaAccessibilityService.instance

        if (service == null) {
            showToast("FLASH: Accessibility Service ON karo")
            return
        }

        val sent = if (service.hasSavedSendPosition()) {
            service.tapSavedSendPosition() ||
                service.clickVisibleSend()
        } else {
            service.clickVisibleSend()
        }

        if (!sent) {
            showToast(
                "Send nahi hua: Yalla screen aur saved position check karo"
            )
        }
    }

    private fun sendAutomaticAction(
        onComplete: (Boolean) -> Unit
    ) {
        if (stopped || !autoDrop) {
            onComplete(false)
            return
        }

        val service = YallaAccessibilityService.instance

        if (service == null) {
            showToast("FLASH: Accessibility Service ON karo")
            onComplete(false)
            return
        }

        if (service.hasSavedSendPosition()) {
            val accepted = service.tapSavedSendPosition { success ->
                onComplete(success)
            }

            if (accepted) return
        }

        onComplete(service.clickVisibleSend())
    }

    private fun keyHeight(): Int {
        return (42f * keyboardSize / 100f)
            .toInt()
            .coerceIn(28, 70)
    }

    private fun totalKeyRowsHeight(): Int {
        return (keyHeight() + 4) * 4
    }

    private fun scaledTextSize(baseSize: Float): Float {
        return (baseSize * keyboardSize / 100f)
            .coerceIn(9f, 30f)
    }

    private fun keyTextSize(): Float {
        return scaledTextSize(16f)
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int {
        return (
            value * resources.displayMetrics.density
        ).toInt()
    }
}
