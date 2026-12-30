package com.jamalmods.sor3

import android.content.Intent
import android.app.AlertDialog
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject
import android.os.Bundle
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        try {
            val root = window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content)
            val infoBtn = android.widget.Button(this).apply {
                text = "ℹ️ إنفو"
                tag = "btn_info_jamal"
                textSize = 14f
                setTextColor(android.graphics.Color.WHITE)
                setBackgroundResource(R.drawable.btn_modern_glow)
                minimumWidth = 0
                minWidth = 0
                minimumHeight = 0
                minHeight = 0
                setPadding(36, 16, 36, 16)
                setOnClickListener { showInfoLinksDialog() }
            }
            val lp = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.BOTTOM or android.view.Gravity.START
                bottomMargin = 20
                marginStart = 20
            }
            root.addView(infoBtn, lp)
        } catch (_: Exception) {}


        val btnResume = findViewById<Button>(R.id.btnResume)
        val btnNewGame = findViewById<Button>(R.id.btnNewGame)
        val btnStages = findViewById<Button>(R.id.btnStages)
        val btnCharacters = findViewById<Button>(R.id.btnCharacters)
        val btnCheats = findViewById<Button>(R.id.btnCheats)
        val btnSave = findViewById<Button>(R.id.btnSave)
        val btnExit = findViewById<Button>(R.id.btnExit)
        // Add Gamepad & Analog settings button to Main Menu
        (btnExit.parent as? android.view.ViewGroup)?.let { parent ->
            val btnGamepad = Button(this).apply {
                text = "إعداد يد التحكم (الأنالوج والأزرار)"
                layoutParams = btnExit.layoutParams
                background = btnExit.background?.constantState?.newDrawable()?.mutate()
                setTextColor(btnExit.currentTextColor)
                setOnClickListener { GamepadMapper.showMappingDialog(this@MainActivity) }
            }
            val exitIdx = parent.indexOfChild(btnExit)
            if (exitIdx >= 0) parent.addView(btnGamepad, exitIdx) else parent.addView(btnGamepad)
            // jamal_menu_scroll
            (parent.parent as? android.view.ViewGroup)?.let { grandParent ->
                val pIdx = grandParent.indexOfChild(parent)
                val pLp = parent.layoutParams
                grandParent.removeView(parent)
                val scroll = android.widget.ScrollView(this@MainActivity).apply {
                    layoutParams = pLp
                    isVerticalScrollBarEnabled = true
                    isFillViewport = true
                }
                parent.layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                )
                scroll.addView(parent)
                grandParent.addView(scroll, pIdx)
            }
        }

        btnResume.setOnClickListener {
            val i = android.content.Intent(this, GameActivity::class.java)
            i.putExtra("load_state", true)
            i.putExtra("open_saves_dialog", true)
            startActivity(i)
        }

        btnNewGame.setOnClickListener {
            startActivity(Intent(this, GameActivity::class.java))
        }

        btnStages.setOnClickListener {
            android.app.AlertDialog.Builder(this)
                .setTitle("طريقة فتح المراحل")
                .setMessage("عند وصولك لقائمة البداية (1P / 2P / OPTIONS / BATTLE):\n\nافتح «القائمة» واضغط على «فتح المراحل (فوري)»، ثم ادخل إلى OPTIONS وستجد المراحل مفتوحة.")
                .setPositiveButton("ابدأ اللعبة") { _, _ ->
                    startActivity(android.content.Intent(this, GameActivity::class.java))
                }
                .setNegativeButton("إغلاق", null)
                .show()
        }

        btnCharacters.setOnClickListener {
            val i = android.content.Intent(this, GameActivity::class.java)
            i.putExtra("load_state", true)
            i.putExtra("open_saves_dialog", true)
            startActivity(i)
        }

        btnCheats.setOnClickListener {
            showMainCheatsDialog()
        }

        btnSave.setOnClickListener {
            val i = android.content.Intent(this, GameActivity::class.java)
            i.putExtra("load_state", true)
            i.putExtra("open_saves_dialog", true)
            startActivity(i)
        }

        btnExit.setOnClickListener {
            finishAffinity()
        }
    }

    private fun showMainCheatsDialog() {
        try {
            val raw = assets.open("game_config.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).getJSONArray("cheats")
            val prefs = getSharedPreferences("jamal_saved_cheats", MODE_PRIVATE)
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(36, 20, 36, 20)
            }
            for (i in 0 until arr.length()) {
                val name = arr.getJSONObject(i).getString("name")
                val cb = CheckBox(this).apply {
                    text = name
                    textSize = 15f
                    setTextColor(0xFFFFFFFF.toInt())
                    isChecked = prefs.getBoolean("cheat_$i", false)
                    setPadding(12, 14, 12, 14)
                    setOnCheckedChangeListener { _, checked ->
                        prefs.edit().putBoolean("cheat_$i", checked).apply()
                    }
                }
                container.addView(cb)
            }
            val scroll = ScrollView(this).apply { addView(container) }
            AlertDialog.Builder(this)
                .setTitle("تفعيل أكواد الغش والشخصيات (${arr.length()})")
                .setView(scroll)
                .setPositiveButton("حفظ", null)
                .show()
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "تعذر قراءة الأكواد", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchResumeOrWarn() {
        val save1 = java.io.File(filesDir, "slot0.state")
        val save2 = java.io.File(filesDir, "auto.state")
        val save3 = java.io.File(filesDir, "save.state")
        val save4 = java.io.File(filesDir, "autosave.state")
            val hasQuickSaves = filesDir.listFiles { f -> f.name.startsWith("save_") && f.name.endsWith(".state") }?.isNotEmpty() == true
            if (save1.exists() || save2.exists() || save3.exists() || save4.exists() || hasQuickSaves) {
            val intent = android.content.Intent(this, GameActivity::class.java)
            intent.putExtra("open_saves_dialog", true)
            intent.putExtra("resume", true)
                intent.putExtra("open_saves_dialog", true)
            intent.putExtra("load_state", true)
            intent.putExtra("open_saves_dialog", true)
            startActivity(intent)
        } else {
            val t = android.widget.Toast.makeText(this, "لا يوجد حفظ قديم أو حالي", android.widget.Toast.LENGTH_SHORT)
            t.setGravity(android.view.Gravity.CENTER, 0, 0)
            t.show()
        }
    }


    private fun showInfoLinksDialog() {
        val items = arrayOf("تلغرام (Telegram)", "يوتيوب (YouTube)", "فيسبوك (Facebook)")
        val urls = arrayOf(
            "https://t.me/kaizen_jamal",
            "https://youtube.com/@jamalmods?si=leYrbfFulOCTpWcs",
            "https://www.facebook.com/share/1DCejkftNL/"
        )
        android.app.AlertDialog.Builder(this)
            .setTitle("للمزيد من المعلومات تابعنا على:")
            .setItems(items) { _, which ->
                try {
                    val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(urls[which]))
                    startActivity(i)
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this, "تعذر فتح الرابط", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

}
