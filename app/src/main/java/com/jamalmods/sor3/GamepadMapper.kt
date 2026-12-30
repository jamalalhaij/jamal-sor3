package com.jamalmods.sor3

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object GamepadMapper {
    private const val PREF_NAME = "jamal_gamepad_map"
    private const val DEADZONE_PLAY = 0.35f
    private const val DEADZONE_CAPTURE = 0.55f

    // Sega Genesis / Libretro RetroPad bitmasks
    const val MASK_B = 1 shl 0
    const val MASK_A = 1 shl 1
    const val MASK_SELECT = 1 shl 2   // Mode
    const val MASK_START = 1 shl 3
    const val MASK_UP = 1 shl 4
    const val MASK_DOWN = 1 shl 5
    const val MASK_LEFT = 1 shl 6
    const val MASK_RIGHT = 1 shl 7
    const val MASK_C = 1 shl 8
    const val MASK_X = 1 shl 9
    const val MASK_Y = 1 shl 10
    const val MASK_Z = 1 shl 11
    const val MASK_L = MASK_C
    const val MASK_R = MASK_Z

    data class SegaButton(val id: String, val label: String, val mask: Int, val defaultBinding: String)

    val BUTTONS = listOf(
        SegaButton("UP", "السهم فوق (UP)", MASK_UP, "AXIS:${MotionEvent.AXIS_Y}:-"),
        SegaButton("DOWN", "السهم تحت (DOWN)", MASK_DOWN, "AXIS:${MotionEvent.AXIS_Y}:+"),
        SegaButton("LEFT", "السهم يسار (LEFT)", MASK_LEFT, "AXIS:${MotionEvent.AXIS_X}:-"),
        SegaButton("RIGHT", "السهم يمين (RIGHT)", MASK_RIGHT, "AXIS:${MotionEvent.AXIS_X}:+"),
        SegaButton("A", "زر A", MASK_A, "KEY:${KeyEvent.KEYCODE_BUTTON_X}"),
        SegaButton("B", "زر B", MASK_B, "KEY:${KeyEvent.KEYCODE_BUTTON_A}"),
        SegaButton("C", "زر C", MASK_L, "KEY:${KeyEvent.KEYCODE_BUTTON_B}"),
        SegaButton("X", "زر X", MASK_X, "KEY:${KeyEvent.KEYCODE_BUTTON_L1}"),
        SegaButton("Y", "زر Y", MASK_Y, "KEY:${KeyEvent.KEYCODE_BUTTON_Y}"),
        SegaButton("Z", "زر Z", MASK_R, "KEY:${KeyEvent.KEYCODE_BUTTON_R1}"),
        SegaButton("START", "زر START", MASK_START, "KEY:${KeyEvent.KEYCODE_BUTTON_START}"),
        SegaButton("MODE", "زر MODE", MASK_SELECT, "KEY:${KeyEvent.KEYCODE_BUTTON_SELECT}")
    )

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getBinding(context: Context, btn: SegaButton): String =
        prefs(context).getString(btn.id, btn.defaultBinding) ?: btn.defaultBinding

    fun setBinding(context: Context, btn: SegaButton, binding: String) {
        prefs(context).edit().putString(btn.id, binding).apply()
    }

    fun resetDefaults(context: Context) {
        prefs(context).edit().clear().apply()
    }

    fun formatBinding(binding: String): String {
        if (binding.startsWith("KEY:")) {
            val code = binding.removePrefix("KEY:").toIntOrNull() ?: return binding
            return KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
        }
        if (binding.startsWith("AXIS:")) {
            val parts = binding.split(":")
            if (parts.size == 3) {
                val axis = parts[1].toIntOrNull() ?: return binding
                val dir = if (parts[2] == "+") "(+)" else "(-)"
                val name = when (axis) {
                    MotionEvent.AXIS_X -> "أنالوج أيسر X"
                    MotionEvent.AXIS_Y -> "أنالوج أيسر Y"
                    MotionEvent.AXIS_Z -> "أنالوج أيمن Z"
                    MotionEvent.AXIS_RZ -> "أنالوج أيمن RZ"
                    MotionEvent.AXIS_HAT_X -> "أسهم HAT X"
                    MotionEvent.AXIS_HAT_Y -> "أسهم HAT Y"
                    MotionEvent.AXIS_LTRIGGER -> "L2"
                    MotionEvent.AXIS_RTRIGGER -> "R2"
                    else -> "AXIS_$axis"
                }
                return "$name $dir"
            }
        }
        return binding
    }

    fun isGamepadSource(source: Int): Boolean {
        return (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
               (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
               (source and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD
    }

    private val axesToCheck = intArrayOf(
        MotionEvent.AXIS_X, MotionEvent.AXIS_Y,
        MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
        MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y,
        MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER
    )

    fun extractKeyMask(context: Context, keyCode: Int): Int {
        val target = "KEY:$keyCode"
        var mask = 0
        for (b in BUTTONS) {
            if (getBinding(context, b) == target) {
                mask = mask or b.mask
            }
        }
        return mask
    }

    fun extractMotionMask(context: Context, event: MotionEvent): Int {
        var mask = 0
        for (b in BUTTONS) {
            val bind = getBinding(context, b)
            if (bind.startsWith("AXIS:")) {
                val parts = bind.split(":")
                if (parts.size == 3) {
                    val axis = parts[1].toIntOrNull() ?: continue
                    val value = event.getAxisValue(axis)
                    val active = if (parts[2] == "+") value > DEADZONE_PLAY else value < -DEADZONE_PLAY
                    if (active) mask = mask or b.mask
                }
            }
        }
        // Always keep D-pad HAT working by default if not overridden
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        if (hatX < -DEADZONE_PLAY) mask = mask or MASK_LEFT
        if (hatX > DEADZONE_PLAY) mask = mask or MASK_RIGHT
        if (hatY < -DEADZONE_PLAY) mask = mask or MASK_UP
        if (hatY > DEADZONE_PLAY) mask = mask or MASK_DOWN
        return mask
    }

    fun showMappingDialog(context: Context, onDismiss: (() -> Unit)? = null) {
        val scroll = ScrollView(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
        }
        scroll.addView(container)

        val rows = mutableMapOf<String, TextView>()
        val dialogRef = arrayOfNulls<AlertDialog>(1)

        fun refreshLabels() {
            for (b in BUTTONS) {
                rows[b.id]?.text = "${b.label}   ⬅   ${formatBinding(getBinding(context, b))}"
            }
        }

        for (b in BUTTONS) {
            val tv = TextView(context).apply {
                textSize = 16f
                setTextColor(Color.WHITE)
                setPadding(24, 28, 24, 28)
                setBackgroundColor(Color.parseColor("#263238"))
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.setMargins(0, 8, 0, 8)
                layoutParams = lp
                setOnClickListener {
                    showCaptureDialog(context, b) {
                        refreshLabels()
                    }
                }
            }
            rows[b.id] = tv
            container.addView(tv)
        }

        refreshLabels()

        dialogRef[0] = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("إعدادات يد التحكم (الأنالوج والأزرار)")
            .setView(scroll)
            .setPositiveButton("حفظ وإغلاق") { d, _ ->
                d.dismiss()
                onDismiss?.invoke()
            }
            .setNeutralButton("استعادة الافتراضي") { _, _ ->
                resetDefaults(context)
                showMappingDialog(context, onDismiss)
            }
            .setOnCancelListener {
                onDismiss?.invoke()
            }
            .show()
    }

    private fun showCaptureDialog(context: Context, btn: SegaButton, onCaptured: () -> Unit) {
        val dlg = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("تعيين: ${btn.label}")
            .setMessage("اضغط أي زر في الجويستيك أو حرّك الأنالوج المطلوب الآن...")
            .setNegativeButton("إلغاء", null)
            .create()

        dlg.setOnKeyListener { d, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    d.dismiss()
                    return@setOnKeyListener true
                }
                setBinding(context, btn, "KEY:$keyCode")
                android.widget.Toast.makeText(context, "${btn.label} = KEY_$keyCode", android.widget.Toast.LENGTH_SHORT).show()
                onCaptured()
                d.dismiss()
                return@setOnKeyListener true
            }
            false
        }

        dlg.setOnShowListener {
            dlg.window?.decorView?.setOnGenericMotionListener { _, event ->
                if (event.action == MotionEvent.ACTION_MOVE) {
                    for (axis in axesToCheck) {
                        val v = event.getAxisValue(axis)
                        if (v > DEADZONE_CAPTURE) {
                            setBinding(context, btn, "AXIS:$axis:+")
                            android.widget.Toast.makeText(context, "${btn.label} = AXIS_$axis (+)", android.widget.Toast.LENGTH_SHORT).show()
                            onCaptured()
                            dlg.dismiss()
                            return@setOnGenericMotionListener true
                        } else if (v < -DEADZONE_CAPTURE) {
                            setBinding(context, btn, "AXIS:$axis:-")
                            android.widget.Toast.makeText(context, "${btn.label} = AXIS_$axis (-)", android.widget.Toast.LENGTH_SHORT).show()
                            onCaptured()
                            dlg.dismiss()
                            return@setOnGenericMotionListener true
                        }
                    }
                }
                false
            }
        }

        dlg.show()
    }
}
