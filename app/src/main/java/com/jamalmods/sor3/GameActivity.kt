package com.jamalmods.sor3

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class GameActivity : AppCompatActivity(), SurfaceHolder.Callback {

    companion object {
        init {
            System.loadLibrary("retro_bridge")
        }
        private const val MASK_B = 1 shl 0
        private const val MASK_A = 1 shl 1
        private const val MASK_MODE = 1 shl 2
        private const val MASK_START = 1 shl 3
        private const val MASK_UP = 1 shl 4
        private const val MASK_DOWN = 1 shl 5
        private const val MASK_LEFT = 1 shl 6
        private const val MASK_RIGHT = 1 shl 7
        private const val MASK_C = 1 shl 8
        private const val MASK_X = 1 shl 9
        private const val MASK_Y = 1 shl 10
        private const val MASK_Z = 1 shl 11
        private const val DPAD_ALL_MASK = MASK_UP or MASK_DOWN or MASK_LEFT or MASK_RIGHT
    }

    private external fun nativeLoadCore(corePath: String, filesDir: String): Boolean
    private external fun nativeLoadRom(romPath: String): Int
    private external fun nativeRunFrame()
    private external fun nativeSetSurface(surface: Surface?)
    private external fun nativeSetInput(mask: Int)
    private external fun nativeSetCheat(index: Int, enabled: Boolean, code: String)
    private external fun nativeResetCheats()
    private external fun nativeWriteRam(offset: Int, value: Int, isWord: Boolean): Boolean
    private external fun nativeReadRamByte(offset: Int): Int
    private external fun nativeSetRamFreeze(slot: Int, active: Boolean, offset: Int, value: Int, isWord: Boolean)
    private external fun nativeClearRamFreezes()
    private external fun nativeSaveState(path: String): Boolean
    private external fun nativeLoadState(path: String): Boolean
    private external fun nativeRelease()

    private var gameThread: Thread? = null
    private var isRunning = false
    private var isPaused = false
    private var inputMask = 0
    private var dpadMask = 0
    private var gamepadKeyMask = 0
    private var gamepadAxisMask = 0
    private var audioTrack: AudioTrack? = null

    private data class CheatItem(val name: String, val code: String, var enabled: Boolean = false)
    private val cheatsList = mutableListOf<CheatItem>()
    private var lastDirBit = 128
    private var isDashing = false
    @Volatile
    private var isFastForward = false
     // RIGHT default
    private var isEditingLayout = false
    private val defaultPositions = mutableMapOf<String, Pair<Float, Float>>()
    private var pendingPreEnabled: BooleanArray? = null
    private var pendingStateAsset: String? = null
    private var frameCounter = 0
    private var pendingCheatSync = false

    // متغيرات فاحص الذاكرة (GameGuardian مدمج)
    private var ramSnapshot1: ByteArray? = null
    private var lastHealthValue = 104

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_game)
        addFloatingQuickSaveButton()
        findViewById<Button>(R.id.btnDash)?.setOnTouchListener { _, event ->
            if (isEditingLayout) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { startDashHold(); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { stopDashHold(); true }
                else -> false
            }
        }
        findViewById<Button>(R.id.btnEditLayout)?.setOnClickListener { toggleLayoutEditMode() }
        findViewById<Button>(R.id.btnResetLayout)?.setOnClickListener { resetButtonPositions() }
        findViewById<Button>(R.id.btnFastForward)?.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isFastForward = true
                    v.setBackgroundColor(0xCCD32F2F.toInt())
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isFastForward = false
                    v.setBackgroundColor(0x88161E35.toInt())
                    true
                }
                else -> false
            }
        }
        loadSavedButtonPositions()

        // تحميل آخر حفظ تلقائياً إذا ضغط المستخدم "استئناف اللعب" من الرئيسية
        if (intent.getBooleanExtra("load_state", false) || intent.getBooleanExtra("resume", false)) {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                val s1 = java.io.File(filesDir, "slot0.state")
                val s2 = java.io.File(filesDir, "auto.state")
                val s3 = java.io.File(filesDir, "save.state")
                val target = when {
                    s1.exists() -> s1.absolutePath
                    s2.exists() -> s2.absolutePath
                    s3.exists() -> s3.absolutePath
                    else -> null
                }
                if (target != null) {
                    try {
                        nativeLoadState(target)
                        Toast.makeText(this, "تم استئناف آخر حفظ بنجاح!", Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {
                        Toast.makeText(this, "تعذر تحميل ملف الحفظ", Toast.LENGTH_SHORT).show()
                    }
                }
            }, 600)
        }
        // تنفيذ كومبو فتح المراحل (B + Up + Start) تلقائياً عند القدوم من زر المراحل
        if (intent.getBooleanExtra("open_saves_dialog", false)) {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                isPaused = true
                showLoadSavesDialog()
            }, 1600)
        }
        if (intent.getBooleanExtra("auto_stage_combo", false)) {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                triggerStageSelectCombo()
            }, 2500)
        }



        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ applySavedCheatsOnStart() }, 1600)
        findViewById<Button>(R.id.btnDash)?.setOnTouchListener { _, event ->
            if (isEditingLayout) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { startDashHold(); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { stopDashHold(); true }
                else -> false
            }
        }
        findViewById<Button>(R.id.btnEditLayout)?.setOnClickListener { toggleLayoutEditMode() }
        loadSavedButtonPositions()


        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ applySavedCheatsOnStart() }, 1600)

        val surfaceView = findViewById<SurfaceView>(R.id.gameSurface)
        surfaceView.holder.addCallback(this)

        loadCheatsFromConfig()

        // تفعيل السحب الحر على الأسهم
        listOf(R.id.btnUp, R.id.btnDown, R.id.btnLeft, R.id.btnRight).forEach { id ->
            findViewById<View>(id).apply {
                isClickable = false
                isFocusable = false
                isEnabled = false
            }
        }
        setupDpadSlide(findViewById(R.id.dpadContainer))

        // أزرار سيجا 6-button
        setupButton(R.id.btnB, MASK_B)
        setupButton(R.id.btnA, MASK_A)
        setupButton(R.id.btnC, MASK_C)
        setupButton(R.id.btnX, MASK_X)
        setupButton(R.id.btnY, MASK_Y)
        setupButton(R.id.btnZ, MASK_Z)
        setupButton(R.id.btnMode, MASK_MODE)
        setupButton(R.id.btnStart, MASK_START)
        setupRoundActionButtons()
        disableUiFocusRecursive(findViewById(android.R.id.content))

        // زر الغش (ظاهر دائماً إذا وجدت أكواد في game_config.json)
        val btnCheat = findViewById<Button>(R.id.btnCheat)
        btnCheat.visibility = if (cheatsList.isNotEmpty()) View.VISIBLE else View.GONE
        btnCheat.setOnClickListener { showCheatsDialog() }

        findViewById<Button>(R.id.btnMenu).setOnClickListener { showQuickMenu() }

        val romFile = copyRomIfNeeded()
        val corePath = "${applicationInfo.nativeLibraryDir}/libgenesis_plus_gx.so"
        if (!nativeLoadCore(corePath, filesDir.absolutePath)) {
            Toast.makeText(this, "تعذر تشغيل النواة", Toast.LENGTH_LONG).show()
            return
        }

        val sampleRate = nativeLoadRom(romFile.absolutePath)
        if (sampleRate <= 0) {
            Toast.makeText(this, "تعذر تشغيل الروم", Toast.LENGTH_LONG).show()
            return
        }
        initAudio(sampleRate)

        // تأجيل تطبيق أكواد الغش حتى تجتاز اللعبة فحص البداية (Checksum) وتظهر الصورة
        pendingPreEnabled = intent.getBooleanArrayExtra("cheats_enabled")
    }

    private fun loadCheatsFromConfig() {
        cheatsList.clear()
        try {
            val jsonStr = assets.open("game_config.json").bufferedReader().use { it.readText() }
            val cfg = JSONObject(jsonStr)
            if (!cfg.optBoolean("show_cheats", true)) return
            val arr = cfg.optJSONArray("cheats") ?: return
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("name", "")
                val code = obj.optString("code", "")
                if (name.isNotEmpty()) {
                    cheatsList.add(CheatItem(name, code, false))
                }
            }
        } catch (_: Exception) {}
    }



    private fun captureRamSnapshot(): ByteArray? {
        val ramSize = 65536 // 64KB System RAM for Genesis
        val arr = ByteArray(ramSize)
        for (i in 0 until ramSize) {
            val b = nativeReadRamByte(i)
            if (b < 0) return null
            arr[i] = b.toByte()
        }
        return arr
    }

    private fun searchRamForHealth() {
        if (ramSnapshot1 == null) {
            ramSnapshot1 = captureRamSnapshot()
            Toast.makeText(this, "تم تسجيل لقطة 1 (الدم كامل). دع العدو يضربك ثم اضغط مجدداً!", Toast.LENGTH_LONG).show()
        } else {
            val snap2 = captureRamSnapshot()
            if (snap2 == null) {
                Toast.makeText(this, "فشل في قراءة الذاكرة", Toast.LENGTH_SHORT).show()
                return
            }
            val snap1 = ramSnapshot1!!
            val foundOffsets = mutableListOf<Int>()
            // نبحث عن بايت نقص بمقدار ضربة (بين 2 و 40) في نطاق الـ RAM
            for (i in 0x0000 until 65535) {
                val v1 = snap1[i].toInt() and 0xFF
                val v2 = snap2[i].toInt() and 0xFF
                if (v1 in 50..110 && v2 in 20..105 && v1 > v2) {
                    foundOffsets.add(i)
                }
            }
            ramSnapshot1 = null // ريست
            if (foundOffsets.isNotEmpty()) {
                val hexList = foundOffsets.take(5).map { String.format("0x%04X", it) }.joinToString(", ")
                AlertDialog.Builder(this)
                    .setTitle("تم العثور على عنوان الدم!")
                    .setMessage("العناوين المحتملة للدم (الأول هو الأرجح):\n$hexList\n\nالعنوان الحقيقي للحيوات غالباً قبله أو بعده بـ 4-10 بايت.")
                    .setPositiveButton("حسناً", null)
                    .show()
            } else {
                Toast.makeText(this, "لم يتم رصد تغير دقيق، كرر المحاولة", Toast.LENGTH_SHORT).show()
            }
        }
    }













    private fun startDashHold() {
        if (isDashing) return
        isDashing = true
        val dir = if (lastDirBit == (1 shl 6) || lastDirBit == MASK_LEFT) MASK_LEFT else MASK_RIGHT
        Thread {
            try {
                inputMask = inputMask or dir
                nativeSetInput(inputMask)
                Thread.sleep(55)
                inputMask = inputMask and dir.inv()
                nativeSetInput(inputMask)
                Thread.sleep(45)
                inputMask = inputMask or dir
                nativeSetInput(inputMask)
                while (isDashing) {
                    Thread.sleep(20)
                }
                inputMask = inputMask and dir.inv()
                nativeSetInput(inputMask)
            } catch (_: Exception) {
                isDashing = false
            }
        }.start()
    }

    private fun stopDashHold() {
        isDashing = false
    }


    private fun unclipParents(view: View?) {
        var p = view?.parent
        while (p is ViewGroup) {
            p.clipChildren = false
            p.clipToPadding = false
            p = p.parent
        }
    }

    private fun getMovableButtons(): List<Pair<String, View?>> {
        return listOf(
            "btnA" to findViewById<View>(R.id.btnA),
            "btnB" to findViewById<View>(R.id.btnB),
            "btnC" to findViewById<View>(R.id.btnC),
            "btnX" to findViewById<View>(R.id.btnX),
            "btnY" to findViewById<View>(R.id.btnY),
            "btnZ" to findViewById<View>(R.id.btnZ),
            "btnStart" to findViewById<View>(R.id.btnStart),
            "btnMode" to findViewById<View>(R.id.btnMode),
            "btnDash" to findViewById<View>(R.id.btnDash)
        ).filter { it.second != null }
    }










    private fun loadSavedButtonPositions() {
        val prefs = getSharedPreferences("jamal_btn_layout", MODE_PRIVATE)
        for ((key, view) in getMovableButtons()) {
            unclipParents(view)
            view?.post {
                if (!defaultPositions.containsKey(key)) {
                    defaultPositions[key] = Pair(view.x, view.y)
                }
                if (prefs.contains("${key}_x") && prefs.contains("${key}_y")) {
                    view.x = prefs.getFloat("${key}_x", view.x)
                    view.y = prefs.getFloat("${key}_y", view.y)
                }
            }
        }
    }

    private fun saveButtonPositions() {
        val editor = getSharedPreferences("jamal_btn_layout", MODE_PRIVATE).edit()
        val dm = resources.displayMetrics
        val maxW = dm.widthPixels.toFloat()
        val maxH = dm.heightPixels.toFloat()
        for ((key, view) in getMovableButtons()) {
            unclipParents(view)
            if (view != null) {
                editor.putFloat("${key}_x", view.x)
                editor.putFloat("${key}_y", view.y)
            }
        }
        editor.apply()
    }

    private fun resetButtonPositions() {
        getSharedPreferences("jamal_btn_layout", MODE_PRIVATE).edit().clear().apply()
        for ((key, view) in getMovableButtons()) {
            unclipParents(view)
            val def = defaultPositions[key]
            if (view != null && def != null) {
                val def = defaultPositions[key]; if (def != null) { view.x = def.first; view.y = def.second }
            }
        }
        Toast.makeText(this, "تمت إعادة الأزرار لمكانها الافتراضي بدون إعادة اللعبة!", Toast.LENGTH_SHORT).show()
    }

    private fun toggleLayoutEditMode() {
        val btnEdit = findViewById<Button>(R.id.btnEditLayout)
        if (!isEditingLayout) {
            isEditingLayout = true
            isPaused = true
            btnEdit?.text = "حفظ الأماكن ✓"
            btnEdit?.setBackgroundColor(0xCCD32F2F.toInt())
            Toast.makeText(this, "اسحب أي زر لأي مكان في الشاشة، ثم اضغط (حفظ الأماكن ✓)", Toast.LENGTH_SHORT).show()

            for ((_, view) in getMovableButtons()) {
                unclipParents(view)
                view?.bringToFront()
                var lastX = 0f
                var lastY = 0f
                view?.setOnTouchListener { v, event ->
                    if (!isEditingLayout) return@setOnTouchListener false
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            lastX = v.x - event.rawX
                            lastY = v.y - event.rawY
                            v.bringToFront()
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            v.x = event.rawX + lastX
                            v.y = event.rawY + lastY
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            true
                        }
                        else -> true
                    }
                }
            }
        } else {
            isEditingLayout = false
            saveButtonPositions()
            btnEdit?.text = "ضبط الأزرار"
            btnEdit?.setBackgroundColor(0x880B1020.toInt())
            // إعادة ربط أزرار اللعب (خصوصاً START وزر الجري) فور الحفظ
            bindAllGameControls()
            isPaused = false
            Toast.makeText(this, "تم حفظ الأماكن! تابع اللعب الآن.", Toast.LENGTH_SHORT).show()
        }
    }


    private fun applySavedCheatsOnStart() {
        val prefs = getSharedPreferences("jamal_saved_cheats", MODE_PRIVATE)
        cheatsList.forEachIndexed { idx, cheat ->
            // تخطي أكواد الشخصيات (0xDF0C) أثناء الإقلاع لمنع إعادة تشغيل اللعبة
            if (cheat.code.startsWith("FFDF0C", ignoreCase = true)) return@forEachIndexed
            if (prefs.getBoolean("cheat_$idx", false)) {
                cheat.enabled = true
                applyCheatSmart(idx, true, cheat.code)
            }
        }
    }


    private fun bindAllGameControls() {
        findViewById<View>(R.id.btnStart)?.setOnTouchListener { _, event ->
            if (isEditingLayout) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    inputMask = inputMask or (1 shl 3) // RETRO_DEVICE_ID_JOYPAD_START = 8
                    nativeSetInput(inputMask)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    inputMask = inputMask and (1 shl 3).inv()
                    nativeSetInput(inputMask)
                    true
                }
                else -> false
            }
        }
        findViewById<Button>(R.id.btnDash)?.setOnTouchListener { _, event ->
            if (isEditingLayout) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { startDashHold(); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { stopDashHold(); true }
                else -> false
            }
        }
    }


    private fun bindSingleBtn(id: Int, bit: Int, isLeft: Boolean = false, isRight: Boolean = false) {
        findViewById<View>(id)?.setOnTouchListener { _, event ->
            if (isEditingLayout) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (isLeft || bit == (1 shl 6)) lastDirBit = (1 shl 6)
                    if (isRight || bit == (1 shl 7)) lastDirBit = (1 shl 7)
                    inputMask = inputMask or bit
                    nativeSetInput(inputMask)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    inputMask = inputMask and bit.inv()
                    nativeSetInput(inputMask)
                    true
                }
                else -> false
            }
        }
    }




    private fun triggerStageSelectCombo() {
        isPaused = false
        nativeWriteRam(0xF524, 1, false)
        Toast.makeText(this, "✅ تم فتح المراحل فوراً! ادخل على OPTIONS الآن", Toast.LENGTH_LONG).show()
    }

    
    private fun saveAutoState() {
        try {
            nativeSaveState(File(filesDir, "autosave.state").absolutePath)
            nativeSaveState(File(filesDir, "auto.state").absolutePath)
        } catch (_: Exception) {}
    }

    private fun performQuickSave(): Boolean {
        val prefs = getSharedPreferences("jamal_saves", MODE_PRIVATE)
        val nextNum = prefs.getInt("last_save_num", 0) + 1
        val saveFile = File(filesDir, "save_${nextNum}.state")
        val ok = nativeSaveState(saveFile.absolutePath)
        if (ok) {
            val timeStr = java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
            prefs.edit()
                .putInt("last_save_num", nextNum)
                .putString("save_time_$nextNum", timeStr)
                .apply()
            Toast.makeText(this, "💾 تم الحفظ في: حفظ #$nextNum ($timeStr)", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "فشل الحفظ السريع", Toast.LENGTH_SHORT).show()
        }
        return ok
    }

    private var lastDeletedBytes: ByteArray? = null
    private var lastDeletedName: String? = null
    private var lastDeletedTime: Long = 0L

    private fun makeRoundedBg(fillHex: String, strokeHex: String, radiusDp: Float, strokeDp: Int): android.graphics.drawable.GradientDrawable {
        val d = resources.displayMetrics.density
        return android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * d
            setColor(android.graphics.Color.parseColor(fillHex))
            setStroke((strokeDp * d).toInt(), android.graphics.Color.parseColor(strokeHex))
        }
    }

    private fun showLoadSavesDialog() {
        val files = filesDir.listFiles { f ->
            f.name == "autosave.state" || f.name == "auto.state" || (f.name.startsWith("save_") && f.name.endsWith(".state")) || f.name == "slot1.state"
        }?.sortedByDescending { it.lastModified() } ?: emptyList()

        if (files.isEmpty() && lastDeletedBytes == null) {
            Toast.makeText(this, "لا يوجد أي حفظ حتى الآن", Toast.LENGTH_SHORT).show()
            isPaused = false
            return
        }

        val prefs = getSharedPreferences("jamal_saves", MODE_PRIVATE)
        val sdf = java.text.SimpleDateFormat("yyyy/MM/dd - HH:mm", java.util.Locale.getDefault())

        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = makeRoundedBg("#F20B1020", "#FFFFA000", 16f, 2)
            setPadding(28, 24, 28, 24)
        }

        val header = android.widget.TextView(this).apply {
            text = "✨ المحفوظات (${files.size})"
            textSize = 18f
            setTextColor(android.graphics.Color.parseColor("#FFFFCA28"))
            gravity = android.view.Gravity.CENTER
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 18)
        }
        root.addView(header)

        val scroll = android.widget.ScrollView(this)
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        scroll.addView(container)
        val maxScrollH = (resources.displayMetrics.heightPixels * 0.55).toInt()
        root.addView(scroll, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            maxScrollH
        ))

        var dialog: AlertDialog? = null

        files.forEach { file ->
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                background = makeRoundedBg("#CC1A2442", "#99FFB300", 12f, 1)
                setPadding(20, 16, 14, 16)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 14 }
            }

            val dateStr = sdf.format(java.util.Date(file.lastModified()))
            val titleText = when (file.name) {
                "autosave.state", "auto.state" -> "⏱ آخر خروج (تلقائي)\n$dateStr"
                "slot1.state" -> "📌 الخانة 1 (يدوي)\n$dateStr"
                else -> {
                    val num = file.name.removePrefix("save_").removeSuffix(".state")
                    val savedTime = prefs.getString("save_time_$num", dateStr) ?: dateStr
                    "💾 حفظ #$num\n$savedTime"
                }
            }

            val tv = android.widget.TextView(this).apply {
                text = titleText
                textSize = 14f
                setTextColor(android.graphics.Color.parseColor("#FFFFFFFF"))
                setLineSpacing(6f, 1.0f)
                layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    val ok = nativeLoadState(file.absolutePath)
                    Toast.makeText(this@GameActivity, if (ok) "✅ تم تحميل الحفظ بنجاح!" else "تعذر تحميل الحفظ", Toast.LENGTH_SHORT).show()
                    isPaused = false
                    dialog?.dismiss()
                }
            }

            val delBtn = android.widget.Button(this).apply {
                text = "🗑️"
                textSize = 16f
                background = makeRoundedBg("#9926324A", "#CCFFB74D", 10f, 1)
                setTextColor(android.graphics.Color.WHITE)
                minimumWidth = 0
                minWidth = 0
                setPadding(22, 12, 22, 12)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = 14 }
                setOnClickListener {
                    try {
                        lastDeletedBytes = file.readBytes()
                        lastDeletedName = file.name
                        lastDeletedTime = file.lastModified()
                    } catch (_: Exception) {}
                    if (file.delete()) {
                        Toast.makeText(this@GameActivity, "تم الحذف (اضغط ↩️ تراجع للاستعادة)", Toast.LENGTH_SHORT).show()
                    }
                    dialog?.dismiss()
                    showLoadSavesDialog()
                }
            }

            row.addView(tv)
            row.addView(delBtn)
            container.addView(row)
        }

        val btnBar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(0, 18, 0, 0)
        }

        if (lastDeletedBytes != null && lastDeletedName != null) {
            val undoBtn = android.widget.Button(this).apply {
                text = "↩️ تراجع عن الحذف"
                textSize = 13f
                setTextColor(android.graphics.Color.WHITE)
                background = makeRoundedBg("#CC00897B", "#FF64FFDA", 10f, 1)
                setPadding(24, 12, 24, 12)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 16 }
                setOnClickListener {
                    try {
                        val restoreFile = File(filesDir, lastDeletedName!!)
                        restoreFile.writeBytes(lastDeletedBytes!!)
                        restoreFile.setLastModified(lastDeletedTime)
                        lastDeletedBytes = null
                        lastDeletedName = null
                        Toast.makeText(this@GameActivity, "✅ تم استعادة الحفظ!", Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {
                        Toast.makeText(this@GameActivity, "تعذر الاستعادة", Toast.LENGTH_SHORT).show()
                    }
                    dialog?.dismiss()
                    showLoadSavesDialog()
                }
            }
            btnBar.addView(undoBtn)
        }

        val closeBtn = android.widget.Button(this).apply {
            text = "إغلاق"
            textSize = 13f
            setTextColor(android.graphics.Color.WHITE)
            background = makeRoundedBg("#CC263238", "#FFFFB300", 10f, 1)
            setPadding(32, 12, 32, 12)
            setOnClickListener {
                isPaused = false
                dialog?.dismiss()
            }
        }
        btnBar.addView(closeBtn)
        root.addView(btnBar)

        dialog = AlertDialog.Builder(this)
            .setView(root)
            .setOnCancelListener { isPaused = false }
            .create()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.show()
    }
    private fun addFloatingQuickSaveButton() {
        try {
            val root = window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content)
            val btn = Button(this).apply {
                text = "💾 حفظ"
                textSize = 11f
                setTextColor(android.graphics.Color.WHITE)
                setBackgroundColor(android.graphics.Color.parseColor("#AA1E88E5"))
                setPadding(22, 10, 22, 10)
                setOnClickListener {
                    performQuickSave()
                }
            }
            val params = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.END
                topMargin = 140
                marginEnd = 24
            }
            root.addView(btn, params)
        } catch (_: Exception) {}
    }

    override fun onPause() {
        saveAutoState()
        super.onPause()
    }

    private fun showQuickMenu() {
        isPaused = true
        val statePath = File(filesDir, "slot1.state").absolutePath
        val items = arrayOf(
            "إعداد يد التحكم (الأنالوج والأزرار)",
            "حفظ اللعبة (Save State)",
            "استئناف الحفظ (Load State)",
            "أكواد الغش والشخصيات",
            "فتح المراحل (فوري)",
            "إيقاف جميع أكواد الغش",
            "العودة للقائمة الرئيسية"
        )
        AlertDialog.Builder(this)
            .setTitle("القائمة السريعة")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openGamepadSettings()
                    1 -> {
                        performQuickSave()
                        isPaused = false
                    }
                    2 -> showLoadSavesDialog()
                    3 -> showCheatsDialog()
                    4 -> triggerStageSelectCombo()
                    5 -> {
                        cheatsList.forEach { it.enabled = false }
                        nativeResetCheats()
                        nativeClearRamFreezes()
                        try {
                            getSharedPreferences("cheats_prefs", MODE_PRIVATE).edit().clear().apply()
                            getSharedPreferences("jamal_cheats", MODE_PRIVATE).edit().clear().apply()
                            getSharedPreferences("cheats", MODE_PRIVATE).edit().clear().apply()
                            getSharedPreferences("sor3_cheats", MODE_PRIVATE).edit().clear().apply()
                            getSharedPreferences("game_prefs", MODE_PRIVATE).edit().clear().apply()
                            val p2 = getSharedPreferences("jamal_prefs", MODE_PRIVATE).edit()
                            cheatsList.forEachIndexed { idx, _ -> p2.putBoolean("cheat_$idx", false) }
                            p2.apply()
                        } catch (_: Exception) {}
                        Toast.makeText(this, "تم إيقاف جميع أكواد الغش", Toast.LENGTH_SHORT).show()
                        isPaused = false
                    }
                    6 -> {
                        saveAutoState()
                        isPaused = false
                        finish()
                    }
                }
            }
            .setOnCancelListener { isPaused = false }
            .show()
    }

    private fun applyCheatSmart(index: Int, enabled: Boolean, code: String) {
        if (enabled && code.startsWith("FFDF0C", ignoreCase = true)) {
            // تطبيق كود الشخصية المخفية (Ash / Shiva / Roo) كنبضة آمنة لتجنب إعادة تشغيل اللعبة (Reset)
            nativeSetCheat(index, true, code)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                nativeSetCheat(index, false, code)
            }, 600)
        } else {
            nativeSetCheat(index, enabled, code)
        }
    }

    // محرك إرسال الحركات المتتابعة (Macros / Combos / Fatalities)
    private fun playMacro(steps: List<Pair<Int, Int>>) {
        Thread {
            for ((mask, frames) in steps) {
                inputMask = inputMask or mask
                nativeSetInput(inputMask)
                Thread.sleep((frames * 16L).coerceAtLeast(16L))
                inputMask = inputMask and mask.inv()
                nativeSetInput(inputMask)
                Thread.sleep(32L)
            }
        }.start()
    }

    private fun showCheatsDialog() {
        val prefs = getSharedPreferences("jamal_saved_cheats", MODE_PRIVATE)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 20, 36, 20)
        }
        cheatsList.forEachIndexed { idx, cheat ->
            val cb = CheckBox(this).apply {
                text = cheat.name
                textSize = 15f
                setTextColor(0xFFFFFFFF.toInt())
                isChecked = cheat.enabled || prefs.getBoolean("cheat_$idx", false)
                setPadding(12, 14, 12, 14)
                setOnCheckedChangeListener { _, checked ->
                    if (checked && cheat.code.startsWith("FFDF0C", ignoreCase = true)) {
                        // إلغاء أي كود شخصية آخر تلقائياً لمنع تعارض الذاكرة وإعادة تشغيل اللعبة
                        cheatsList.forEachIndexed { otherIdx, otherCheat ->
                            if (otherIdx != idx && otherCheat.code.startsWith("FFDF0C", ignoreCase = true)) {
                                otherCheat.enabled = false
                                prefs.edit().putBoolean("cheat_$otherIdx", false).apply()
                                nativeSetCheat(otherIdx, false, otherCheat.code)
                            }
                        }
                    }
                    cheat.enabled = checked
                    prefs.edit().putBoolean("cheat_$idx", checked).apply()
                    applyCheatSmart(idx, checked, cheat.code)
                }
            }
            container.addView(cb)
        }
        val scroll = ScrollView(this).apply { addView(container) }
        AlertDialog.Builder(this)
            .setTitle("أكواد الغش والشخصيات (${cheatsList.size})")
            .setView(scroll)
            .setPositiveButton("متابعة اللعب") { _, _ -> isPaused = false }
            .setOnDismissListener { isPaused = false }
            .show()
    }

    private fun initAudio(sampleRate: Int) {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }

        audioTrack = builder.build()
        audioTrack?.play()
    }

    fun writeAudio(samples: ShortArray, count: Int) {
        if (isPaused) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            audioTrack?.write(samples, 0, count, AudioTrack.WRITE_NON_BLOCKING)
        } else {
            audioTrack?.write(samples, 0, count)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDpadSlide(dpadView: View) {
        dpadView.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN -> {
                    val cx = v.width / 2f
                    val cy = v.height / 2f
                    val dx = event.x - cx
                    val dy = event.y - cy
                    val deadZone = v.width * 0.12f

                    var newDpad = 0
                    if (dx < -deadZone) newDpad = newDpad or MASK_LEFT.also { lastDirBit = MASK_LEFT }
                    if (dx > deadZone) newDpad = newDpad or MASK_RIGHT.also { lastDirBit = MASK_RIGHT }
                    if (dy < -deadZone) newDpad = newDpad or MASK_UP
                    if (dy > deadZone) newDpad = newDpad or MASK_DOWN

                    if (newDpad != dpadMask) {
                        dpadMask = newDpad
                        inputMask = (inputMask and DPAD_ALL_MASK.inv()) or dpadMask
                        nativeSetInput(inputMask)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dpadMask = 0
                    inputMask = inputMask and DPAD_ALL_MASK.inv()
                    nativeSetInput(inputMask)
                }
            }
            true
        }
    }

    private fun copyRomIfNeeded(): File {
        val romFile = File(filesDir, "game.md")
        if (!romFile.exists()) {
            assets.open("game.md").use { input ->
                FileOutputStream(romFile).use { output ->
                    input.copyTo(output)
                }
            }
        }
        return romFile
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupButton(buttonId: Int, bitMask: Int) {
        val btn = findViewById<Button>(buttonId)
        btn.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    inputMask = inputMask or bitMask
                    nativeSetInput(inputMask)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> {
                    inputMask = inputMask and bitMask.inv()
                    nativeSetInput(inputMask)
                }
            }
            false
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        nativeSetSurface(holder.surface)
        if (!isRunning) {
            isRunning = true
            gameThread = Thread {
                val frameTimeNs = 16_666_667L
                while (isRunning) {
                    val start = System.nanoTime()
                    if (!isPaused) {
                        nativeRunFrame()
                        if (isFastForward) {
                            nativeRunFrame()
                            nativeRunFrame()
                        }
                        frameCounter++
                        if (frameCounter == 90 && pendingPreEnabled != null) {
                            val pre = pendingPreEnabled!!
                            pendingPreEnabled = null
                            cheatsList.forEachIndexed { idx, item ->
                                if (idx < pre.size && pre[idx]) {
                                    item.enabled = true
                                    if (item.code.isNotEmpty()) {
                                        nativeSetCheat(idx, true, item.code)
                                    }
                                }
                            }
                        }
                    }
                    val elapsed = System.nanoTime() - start
                    val sleepMs = (frameTimeNs - elapsed) / 1_000_000L
                    if (sleepMs > 0) {
                        try { Thread.sleep(sleepMs) } catch (_: InterruptedException) {}
                    }
                }
            }.apply { start() }
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        nativeSetSurface(holder.surface)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        isRunning = false
        nativeSetSurface(null)
    }

    override fun onDestroy() {
        isRunning = false
        gameThread?.join(500)
        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null
        nativeRelease()
        super.onDestroy()
    }

    private fun syncGamepadInput() {
        val combined = inputMask or gamepadKeyMask or gamepadAxisMask
        nativeSetInput(combined)
    }

    fun openGamepadSettings() {
        isPaused = true
        GamepadMapper.showMappingDialog(this) {
            gamepadKeyMask = 0
            gamepadAxisMask = 0
            syncGamepadInput()
            isPaused = false
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK ||
            event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
            event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.dispatchKeyEvent(event)
        }
        val mask = GamepadMapper.extractKeyMask(this, event.keyCode)
        if (mask != 0) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                gamepadKeyMask = gamepadKeyMask or mask
                syncGamepadInput()
            } else if (event.action == android.view.KeyEvent.ACTION_UP) {
                gamepadKeyMask = gamepadKeyMask and mask.inv()
                syncGamepadInput()
            }
            return true
        }
        if (GamepadMapper.isGamepadSource(event.source)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        if (GamepadMapper.isGamepadSource(event.source) && event.action == android.view.MotionEvent.ACTION_MOVE) {
            gamepadAxisMask = GamepadMapper.extractMotionMask(this, event)
            syncGamepadInput()
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun setupRoundActionButtons() {
        val oldIds = intArrayOf(R.id.btnA, R.id.btnB, R.id.btnC, R.id.btnX, R.id.btnY, R.id.btnZ)
        val rootView = findViewById<android.view.View>(android.R.id.content) as? android.view.ViewGroup ?: return

        for (id in oldIds) {
            findViewById<android.view.View>(id)?.visibility = android.view.View.GONE
        }

        val dm = resources.displayMetrics
        val sizePx = (58f * dm.density).toInt()
        val prefs = getSharedPreferences("jamal_round_btns", MODE_PRIVATE)

        data class RoundBtnSpec(val label: String, val mask: Int, val colorHex: String, val defX: Float, val defY: Float)
        val specs = listOf(
            RoundBtnSpec("X", MASK_X, "#9C27B0", 0.72f, 0.62f),
            RoundBtnSpec("Y", MASK_Y, "#009688", 0.81f, 0.62f),
            RoundBtnSpec("Z", MASK_Z, "#FF5722", 0.90f, 0.62f),
            RoundBtnSpec("A", MASK_A, "#E53935", 0.72f, 0.78f),
            RoundBtnSpec("B", MASK_B, "#43A047", 0.81f, 0.78f),
            RoundBtnSpec("C", MASK_C, "#1E88E5", 0.90f, 0.78f)
        )

        for (spec in specs) {
            val btn = android.widget.TextView(this).apply {
                text = spec.label
                textSize = 18f
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                setTypeface(null, android.graphics.Typeface.BOLD)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(android.graphics.Color.parseColor("#66000000"))
                    setStroke((2f * dm.density).toInt(), android.graphics.Color.parseColor(spec.colorHex))
                }
            }

            btn.layoutParams = android.widget.FrameLayout.LayoutParams(sizePx, sizePx)
            btn.x = prefs.getFloat("pos_x_${spec.label}", dm.widthPixels * spec.defX)
            btn.y = prefs.getFloat("pos_y_${spec.label}", dm.heightPixels * spec.defY)

            var dragOffsetX = 0f
            var dragOffsetY = 0f

            btn.setOnTouchListener { v, event ->
                val isEditing = isEditingLayout
                if (isEditing) {
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            dragOffsetX = v.x - event.rawX
                            dragOffsetY = v.y - event.rawY
                            true
                        }
                        android.view.MotionEvent.ACTION_MOVE -> {
                            v.x = event.rawX + dragOffsetX
                            v.y = event.rawY + dragOffsetY
                            true
                        }
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                            prefs.edit()
                                .putFloat("pos_x_${spec.label}", v.x)
                                .putFloat("pos_y_${spec.label}", v.y)
                                .apply()
                            true
                        }
                        else -> false
                    }
                } else {
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                            v.alpha = 0.65f
                            inputMask = inputMask or spec.mask
                            syncGamepadInput()
                            true
                        }
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_POINTER_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                            v.alpha = 1.0f
                            inputMask = inputMask and spec.mask.inv()
                            syncGamepadInput()
                            true
                        }
                        else -> false
                    }
                }
            }

            rootView.addView(btn)
        }
    }

    private fun disableUiFocusRecursive(view: android.view.View?) {
        if (view == null) return
        view.isFocusable = false
        view.isFocusableInTouchMode = false
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                disableUiFocusRecursive(view.getChildAt(i))
            }
        }
    }
}
