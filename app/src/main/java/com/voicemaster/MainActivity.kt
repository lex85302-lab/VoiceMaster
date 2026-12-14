package com.voicemaster

import android.app.Activity
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.*

class MainActivity : Activity() {
    private val s = Settings()
    private var voices: List<Uri> = emptyList()
    private var music: Uri? = null
    private var lastFinal: Uri? = null
    private var player: MediaPlayer? = null
    private lateinit var status: TextView
    private lateinit var info: TextView
    private val setters = HashMap<String, (Double) -> Unit>()
    @Volatile private var busy = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 64)
        }
        setContentView(ScrollView(this).apply { addView(root) })

        fun btn(t: String, a: () -> Unit) {
            root.addView(Button(this).apply { text = t; setOnClickListener { a() } })
        }

        root.addView(TextView(this).apply { text = "🎙 Voice Master"; textSize = 24f })
        info = TextView(this).apply { text = "ဖိုင် မရွေးရသေးပါ" }
        root.addView(info)
        btn("1) Voice ဖိုင်များ ရွေးမယ် (01, 02, 03… နာမည်အစဉ်)") { pick(1, true) }
        btn("2) Music ရွေးမယ် (မလုပ်လည်းရ)") { pick(2, false) }

        root.addView(TextView(this).apply { text = "\nPreset"; textSize = 16f })
        btn("Documentary") { preset(-0.8, 1.5, 2.5, 0.5, 0.4) }
        btn("Deep (နိမ့်ပြီးထူ)") { preset(-1.5, 3.0, 3.0, 0.6, 0.4) }
        btn("Bright (ပြတ်သား)") { preset(0.0, 0.0, 4.0, 0.4, 0.5) }

        addSlider(root, "pitch", "အသံနိမ့်(-)/မြင့်(+)", -4.0, 4.0, 0.1, s.pitch, "semitone") { s.pitch = it }
        addSlider(root, "bass", "Bass (အသံထူ)", -4.0, 6.0, 0.5, s.bass, "dB") { s.bass = it }
        addSlider(root, "clarity", "Clarity (ပြတ်သား)", 0.0, 6.0, 0.5, s.clarity, "dB") { s.clarity = it }
        addSlider(root, "comp", "Compressor (အသံညီ)", 0.0, 1.0, 0.05, s.comp, "") { s.comp = it }
        addSlider(root, "deess", "De-esser (စ/ဆ လျှော့)", 0.0, 1.0, 0.05, s.deess, "") { s.deess = it }
        addSlider(root, "lufs", "Loudness target", -20.0, -10.0, 1.0, s.lufs, "LUFS") { s.lufs = it }
        addSlider(root, "gap", "Clip အကြား pause", 0.0, 1.5, 0.1, s.gap, "စက္ကန့်") { s.gap = it }
        addSlider(root, "music", "Music volume (voice ထက်)", -35.0, -10.0, 1.0, s.musicDb, "dB") { s.musicDb = it }
        addSlider(root, "pause", "Clip ထဲက တိတ်ဆိတ်ချိန် ဖြတ် (0=ပိတ်)", 0.0, 1.5, 0.1, s.maxPause, "စက္ကန့်") { s.maxPause = it }

        root.addView(TextView(this).apply { text = "" })
        btn("▶ နမူနာ ၂၀ စက္ကန့် နားထောင်") { start(true) }
        btn("⚙ အပြည့်အစုံ ထုတ်မယ်") { start(false) }
        btn("▶ နောက်ဆုံးထွက်ဖိုင် ပြန်နားထောင်") { lastFinal?.let { play(it) } }
        btn("📤 Share (CapCut/VN သို့)") { share() }
        btn("⏹ ရပ်") { Processor.cancel = true; player?.stop() }
        status = TextView(this).apply { text = "အဆင်သင့်" ; textSize = 16f }
        root.addView(status)
    }

    private fun preset(p: Double, b: Double, c: Double, comp: Double, de: Double) {
        setters["pitch"]?.invoke(p); setters["bass"]?.invoke(b); setters["clarity"]?.invoke(c)
        setters["comp"]?.invoke(comp); setters["deess"]?.invoke(de)
    }

    private fun addSlider(
        root: LinearLayout, key: String, title: String, min: Double, max: Double,
        step: Double, init: Double, unit: String, set: (Double) -> Unit
    ) {
        val label = TextView(this)
        val sb = SeekBar(this)
        sb.max = Math.round((max - min) / step).toInt()
        fun upd(v: Double) { set(v); label.text = "$title: ${"%.2f".format(v)} $unit" }
        sb.progress = Math.round((init - min) / step).toInt()
        upd(init)
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(p0: SeekBar?, p: Int, user: Boolean) { upd(min + p * step) }
            override fun onStartTrackingTouch(p0: SeekBar?) {}
            override fun onStopTrackingTouch(p0: SeekBar?) {}
        })
        setters[key] = { v -> sb.progress = Math.round((v - min) / step).toInt(); upd(v) }
        root.addView(label)
        root.addView(sb)
    }

    private fun pick(code: Int, multi: Boolean) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "audio/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multi)
        }
        startActivityForResult(i, code)
    }

    private fun nameOf(u: Uri): String {
        var n: String? = null
        try {
            contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ix >= 0) n = c.getString(ix)
                }
            }
        } catch (e: Exception) { }
        return n ?: u.toString()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, d: Intent?) {
        if (res != RESULT_OK || d == null) return
        val list = ArrayList<Uri>()
        val cd = d.clipData
        if (cd != null) {
            for (i in 0 until cd.itemCount) list.add(cd.getItemAt(i).uri)
        } else {
            d.data?.let { list.add(it) }
        }
        if (req == 1) voices = list.sortedBy { nameOf(it) }
        if (req == 2) music = list.firstOrNull()
        info.text = "Voice: ${voices.size} ဖိုင်" +
                (if (voices.isNotEmpty()) " (${nameOf(voices.first())} …)" else "") +
                "\nMusic: ${music?.let { nameOf(it) } ?: "မရှိ"}"
    }

    private fun say(m: String) = runOnUiThread { status.text = m }

    private fun start(preview: Boolean) {
        if (busy) return
        if (voices.isEmpty()) { say("Voice ဖိုင် အရင်ရွေးပါ"); return }
        busy = true
        player?.release(); player = null
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val snap = s.copy()
        val v = voices
        val mu = music
        Thread {
            try {
                val out = Processor.run(this, v, mu, snap, preview) { m -> say(m) }
                if (!preview) lastFinal = out
                runOnUiThread {
                    status.text = if (preview) "နမူနာ ပြီးပါပြီ ▶ (ပြန်ဖွင့်နေပါတယ်)"
                    else "ပြီးပါပြီ ✅  Music/VoiceMaster folder ထဲမှာ ရှိပါတယ်"
                    play(out)
                }
            } catch (e: Throwable) {
                say("Error: ${e.message}")
            } finally {
                busy = false
                runOnUiThread { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
        }.start()
    }

    private fun play(u: Uri) {
        try {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(this@MainActivity, u)
                prepare()
                start()
            }
        } catch (e: Exception) { say("Play error: ${e.message}") }
    }

    private fun share() {
        val u = lastFinal ?: run { say("အပြည့်အစုံ အရင်ထုတ်ပါ"); return }
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "audio/*"
            putExtra(Intent.EXTRA_STREAM, u)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "Share"))
    }

    override fun onDestroy() { player?.release(); super.onDestroy() }
}
