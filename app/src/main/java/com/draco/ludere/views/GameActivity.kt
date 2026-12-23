package com.draco.ludere.views

import android.annotation.SuppressLint
import android.app.Service
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.draco.ludere.R
import com.draco.ludere.databinding.ActivityGameBinding
import com.draco.ludere.viewmodels.GameActivityViewModel
import java.io.File

class GameActivity : AppCompatActivity() {
    private lateinit var binding: ActivityGameBinding
    private val viewModel: GameActivityViewModel by viewModels()

    private fun clearSavedStates() {
        listOfNotNull(filesDir, cacheDir, getExternalFilesDir(null)).forEach { dir ->
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.contains("state", ignoreCase = true)) {
                    file.delete()
                }
            }
        }
    }

    private fun resetCore() {
        val retro = binding.retroviewContainer.getChildAt(0) ?: return
        retro.javaClass.methods.firstOrNull {
            it.name == "reset" && it.parameterTypes.isEmpty()
        }?.invoke(retro)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun dispatchPadKey(action: Int, keyCode: Int) {
        val event = KeyEvent(
            0L,
            0L,
            action,
            keyCode,
            0,
            0,
            0,
            0,
            KeyEvent.FLAG_FROM_SYSTEM,
            InputDevice.SOURCE_GAMEPAD
        )
        viewModel.processKeyEvent(keyCode, event)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createPadButton(
        label: String,
        keyCode: Int,
        sizeDp: Int,
        pill: Boolean = false,
        longPressReset: Boolean = false
    ): TextView {
        val normalColor = ContextCompat.getColor(this, R.color.gamepad_button_color)
        val pressedColor = ContextCompat.getColor(this, R.color.gamepad_pressed_color)
        val textColor = ContextCompat.getColor(this, R.color.gamepad_icon_color)

        val bg = GradientDrawable().apply {
            shape = if (pill) GradientDrawable.RECTANGLE else GradientDrawable.OVAL
            if (pill) cornerRadius = dp(18).toFloat()
            setColor(normalColor)
        }

        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            textSize = if (pill) 11f else 15f
            gravity = Gravity.CENTER
            background = bg
            layoutParams = LinearLayout.LayoutParams(
                if (pill) dp(64) else dp(sizeDp),
                if (pill) dp(30) else dp(sizeDp)
            ).apply {
                val m = dp(5)
                setMargins(m, m, m, m)
            }
            var isDown = false
            val resetRunnable = Runnable {
                if (isDown && longPressReset) {
                    resetCore()
                }
            }
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                        if (!isDown) {
                            isDown = true
                            bg.setColor(pressedColor)
                            dispatchPadKey(KeyEvent.ACTION_DOWN, keyCode)
                            if (longPressReset) {
                                v.postDelayed(resetRunnable, 1500L)
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                        if (isDown) {
                            isDown = false
                            v.removeCallbacks(resetRunnable)
                            bg.setColor(normalColor)
                            dispatchPadKey(KeyEvent.ACTION_UP, keyCode)
                        }
                        true
                    }
                    else -> true
                }
            }
        }
    }

    private fun installSegaSixButtonPad() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            setPadding(dp(4), dp(4), dp(8), dp(4))
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(createPadButton("X", KeyEvent.KEYCODE_BUTTON_L1, 46))
            addView(createPadButton("Y", KeyEvent.KEYCODE_BUTTON_X, 46))
            addView(createPadButton("Z", KeyEvent.KEYCODE_BUTTON_R1, 46))
        }

        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(createPadButton("A", KeyEvent.KEYCODE_BUTTON_Y, 54))
            addView(createPadButton("B", KeyEvent.KEYCODE_BUTTON_B, 54))
            addView(createPadButton("C", KeyEvent.KEYCODE_BUTTON_A, 54))
        }

        root.addView(topRow)
        root.addView(bottomRow)

        binding.rightContainer.removeAllViews()
        binding.rightContainer.addView(root)

        val startBtn = createPadButton(
            "START",
            KeyEvent.KEYCODE_BUTTON_START,
            30,
            pill = true,
            longPressReset = true
        ).apply {
            tag = "corner_service_btn"
            layoutParams = RelativeLayout.LayoutParams(dp(64), dp(30)).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                addRule(RelativeLayout.ALIGN_PARENT_LEFT)
                setMargins(dp(18), dp(14), 0, 0)
            }
        }

        val modeBtn = createPadButton("MODE", KeyEvent.KEYCODE_BUTTON_SELECT, 30, pill = true).apply {
            tag = "corner_service_btn"
            layoutParams = RelativeLayout.LayoutParams(dp(64), dp(30)).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                addRule(RelativeLayout.ALIGN_PARENT_RIGHT)
                setMargins(0, dp(14), dp(18), 0)
            }
        }

        val rootLayout = binding.root as RelativeLayout
        for (i in rootLayout.childCount - 1 downTo 0) {
            if (rootLayout.getChildAt(i).tag == "corner_service_btn") {
                rootLayout.removeViewAt(i)
            }
        }
        rootLayout.addView(startBtn)
        rootLayout.addView(modeBtn)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            clearSavedStates()
        }
        binding = ActivityGameBinding.inflate(layoutInflater)
        setContentView(binding.root)

        /* Use immersive mode when we change the window insets */
        window.decorView.setOnApplyWindowInsetsListener { view, windowInsets ->
            view.post { viewModel.immersive(window) }
            return@setOnApplyWindowInsetsListener windowInsets
        }

        registerInputListener()
        viewModel.setConfigOrientation(this)
        viewModel.updateGamePadVisibility(this, binding.leftContainer, binding.rightContainer)
        viewModel.prepareMenu(this)
        viewModel.setupRetroView(this, binding.retroviewContainer)
        viewModel.setupGamePads(binding.leftContainer, binding.rightContainer)
        installSegaSixButtonPad()

        val resetMarker = File(filesDir, "paprium/.reset_done")
        if (!resetMarker.exists()) {
            binding.retroviewContainer.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    resetCore()
                    resetMarker.parentFile?.mkdirs()
                    resetMarker.writeText("ok")
                }
            }, 7000L)
        }
    }

    /**
     * Listen for new controller additions and removals
     */
    private fun registerInputListener() {
        val inputManager = getSystemService(Service.INPUT_SERVICE) as InputManager
        inputManager.registerInputDeviceListener(object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) {
                viewModel.updateGamePadVisibility(this@GameActivity, binding.leftContainer, binding.rightContainer)
            }
            override fun onInputDeviceRemoved(deviceId: Int) {
                viewModel.updateGamePadVisibility(this@GameActivity, binding.leftContainer, binding.rightContainer)
            }
            override fun onInputDeviceChanged(deviceId: Int) {
                viewModel.updateGamePadVisibility(this@GameActivity, binding.leftContainer, binding.rightContainer)
            }
        }, null)
    }

    override fun onBackPressed() = viewModel.showMenu()

    override fun onDestroy() {
        viewModel.dismissMenu()
        viewModel.dispose()
        viewModel.detachRetroView(this)
        if (isFinishing) {
            clearSavedStates()
        }
        super.onDestroy()
    }

    override fun onPause() {
        viewModel.preserveState()
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        return viewModel.processKeyEvent(keyCode, event) ?: super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        return viewModel.processKeyEvent(keyCode, event) ?: super.onKeyUp(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        return viewModel.processMotionEvent(event) ?: super.onGenericMotionEvent(event)
    }
}
