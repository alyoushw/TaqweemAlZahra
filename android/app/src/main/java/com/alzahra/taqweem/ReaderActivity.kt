package com.alzahra.taqweem

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.MediaPlayer
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Full-screen reader for a dua or ziyarat, laid out like a prayer book: a light header with the title
 * in the middle and «عودة», then the text as justified flowing paragraphs. Size, colours and font are
 * chosen from the «Aa» button; the reading position is remembered.
 */
class ReaderActivity : Activity() {

    private lateinit var ui: Ui
    private lateinit var web: WebView
    private lateinit var header: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var backView: TextView
    private lateinit var aaView: TextView
    /** The shared player (keeps playing in the background), when it belongs to this dua. */
    private var player: MediaPlayer?
        get() = if (DuaAudio.prayerId == item.id) DuaAudio.player else null
        set(v) { if (v == null && DuaAudio.prayerId == item.id) DuaAudio.release(this) }
    private lateinit var item: Prayers.Item
    private var recs: List<Recitations.Rec> = emptyList()
    private var rec: Recitations.Rec? = null
    private var prepared: Boolean
        get() = DuaAudio.prayerId == item.id && DuaAudio.prepared
        set(v) { if (DuaAudio.prayerId == item.id) DuaAudio.prepared = v }
    private val tick = android.os.Handler(android.os.Looper.getMainLooper())
    private var playBtn: TextView? = null
    private var reciterBtn: TextView? = null
    private var timeView: TextView? = null
    private var seekBar: android.widget.SeekBar? = null
    private var lastHl = -2

    private fun sp() = getSharedPreferences("zahra_prefs", Context.MODE_PRIVATE)
    private var size: Int
        get() = sp().getInt("reader_size2", 24)
        set(v) = sp().edit().putInt("reader_size2", v).apply()
    private var scheme: String
        get() = sp().getString("reader_scheme", if (Themes.current(this).dark) "night" else "paper") ?: "paper"
        set(v) = sp().edit().putString("reader_scheme", v).apply()
    private var font: String
        get() = sp().getString("reader_font", "sans") ?: "sans"
        set(v) = sp().edit().putString("reader_font", v).apply()

    /** background, text, notes, header background, header text */
    private data class Scheme(val name: String, val bg: String, val fg: String, val mu: String, val bar: String, val barFg: String)
    private val schemes = linkedMapOf(
        "paper" to Scheme("ورقي", "#F8F4EA", "#1B1B1B", "#8A6D3B", "#FAEBC8", "#2B2B2B"),
        "white" to Scheme("أبيض", "#FFFFFF", "#000000", "#7A7A7A", "#F1F1F1", "#222222"),
        "sepia" to Scheme("بني فاتح", "#F1E3C6", "#3B2A14", "#7A6447", "#E6D3AA", "#3B2A14"),
        "green" to Scheme("أخضر", "#EAF4EC", "#123B1E", "#4E7A58", "#D6EBDB", "#123B1E"),
        "night" to Scheme("ليلي", "#12181E", "#E9EDF1", "#B9A06A", "#1B242C", "#E9EDF1"),
        "black" to Scheme("أسود وذهبي", "#000000", "#F3D77A", "#B8A06A", "#121212", "#F3D77A"),
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        item = Prayers.find(this, intent.getStringExtra(EXTRA_ID) ?: "") ?: run { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Header: «Aa» (settings) on the right, title in the middle, «عودة» on the left.
        header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(10), ui.dp(12), ui.dp(10), ui.dp(12))
        }
        aaView = ui.text("Aa", 18f, Color.BLACK, bold = true).apply {
            gravity = Gravity.CENTER
            setOnClickListener { settings() }
        }
        titleView = ui.text(item.title, 19f, Color.BLACK, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        backView = ui.text("عودة", 18f, Color.BLACK).apply {
            gravity = Gravity.CENTER
            setOnClickListener { finish() }
        }
        header.addView(aaView, LinearLayout.LayoutParams(ui.dp(64), ui.dp(40)))
        header.addView(titleView, ui.weight())
        header.addView(backView, LinearLayout.LayoutParams(ui.dp(64), ui.dp(40)))
        root.addView(header)
        root.addView(View(this).apply { setBackgroundColor(Color.parseColor("#E8761E")) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(2)))

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = true
            settings.builtInZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    apply()
                    // Always open at the beginning of the dua.
                    view.evaluateJavascript("window.scrollTo(0,0)", null)
                    syncPlayerUi() // a recitation already playing for this dua: show where it is
                }
            }
        }
        // Two-finger pinch changes the text size (the text re-wraps), not the page zoom.
        var pinchBase = 0f
        val pinch = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: android.view.ScaleGestureDetector): Boolean { pinchBase = size.toFloat(); return true }
            override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                pinchBase = (pinchBase * d.scaleFactor).coerceIn(16f, 56f)
                val n = pinchBase.toInt()
                if (n != size) { size = n; apply() }
                return true
            }
        })
        // No text selection: a long press (or the first finger of a pinch) must not select words.
        web.isLongClickable = false
        web.isHapticFeedbackEnabled = false
        web.setOnLongClickListener { true }
        web.setOnTouchListener { v, ev ->
            pinch.onTouchEvent(ev)
            if (ev.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN) {
                // Second finger down: cancel the first finger's touch inside the page (no long-press, no tap).
                val c = android.view.MotionEvent.obtain(ev); c.action = android.view.MotionEvent.ACTION_CANCEL
                (v as WebView).onTouchEvent(c); c.recycle()
            }
            // While two fingers are down, keep the page still so only the text size changes.
            ev.pointerCount > 1 || pinch.isInProgress
        }
        web.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface fun seek(line: Int) { runOnUiThread { seekToLine(line) } }
        }, "Z")
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (TvFocus.isTv(this)) {
            // Remote: the text is one stop of its own; ▲▼ walk the phrases, OK jumps the recitation to the chosen one.
            web.id = View.generateViewId()
            web.isFocusable = true
            web.isFocusableInTouchMode = false
            web.setOnFocusChangeListener { _, has -> web.evaluateJavascript(if (has) "tvStart()" else "tvClear()", null) }
            aaView.nextFocusDownId = web.id; backView.nextFocusDownId = web.id
        }
        recs = Recitations.forPrayer(this, item.id)
        if (recs.isNotEmpty()) {
            val playingHere = if (DuaAudio.prayerId == item.id) DuaAudio.reciter else null
            rec = recs.firstOrNull { it.reciter == (playingHere ?: intent.getStringExtra(EXTRA_RECITER)) } ?: Recitations.preferred(this, item.id)
            root.addView(playerBar().also { bar ->
                Immersive.padBottom(bar)
                // Remote: ▲ from the top row of the player goes up into the text.
                if (TvFocus.isTv(this)) ((bar as ViewGroup).getChildAt(0) as ViewGroup).let { r -> for (i in 0 until r.childCount) r.getChildAt(i).nextFocusUpId = web.id }
            })
        }
        if (recs.isEmpty()) Immersive.padBottom(root)
        setContentView(root)
        Immersive.apply(window)
        load()
        // On a TV start with the cursor on the play button, so OK starts the recitation.
        if (TvFocus.isTv(this)) web.postDelayed({ playBtn?.let { it.isFocusable = true; it.requestFocus() } }, 400)
        if (intent.getStringExtra(EXTRA_RECITER) != null && player == null) web.postDelayed({ startPlayback() }, 400)
    }

    // ---------------- reciter player ----------------

    private fun playerBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(ui.theme.primaryDark)
            setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(10))
        }
        val row = ui.row()
        playBtn = ui.text("▶", 22f, Color.parseColor("#2A1A00"), bold = true).apply {
            gravity = Gravity.CENTER
            background = ui.rounded(ui.theme.accent, 26)
            setOnClickListener { togglePlay() }
        }
        fun skipBtn(label: String, dir: Int) = ui.text(label, 12.5f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6))
            background = ui.rounded(Color.parseColor("#26FFFFFF"), 14, Color.parseColor("#80FFFFFF"), 1)
            val has = DuaAudio.neighbour(this@ReaderActivity, item.id, rec?.reciter, dir) != null
            alpha = if (has) 1f else 0.35f
            setOnClickListener {
                // Keeps the same reciter; the new page opens by itself once its recitation starts.
                if (!DuaAudio.skipFrom(this@ReaderActivity, item.id, rec?.reciter, dir))
                    Toast.makeText(this@ReaderActivity, "لا يوجد دعاء ${if (dir > 0) "بعد" else "قبل"} هذا بصوت ${rec?.name ?: "هذا القارئ"}", Toast.LENGTH_SHORT).show()
            }
        }
        row.addView(skipBtn("السابق", -1), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)).apply { setMargins(0, 0, ui.dp(6), 0) })
        row.addView(playBtn, LinearLayout.LayoutParams(ui.dp(52), ui.dp(52)))
        row.addView(skipBtn("التالي", 1), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)).apply { setMargins(ui.dp(6), 0, 0, 0) })
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(10), 0, ui.dp(8), 0) }
        info.addView(ui.text("القارئ", 11.5f, Color.parseColor("#B3FFFFFF")))
        reciterBtn = ui.text(rec?.name ?: "", 16f, Color.WHITE, bold = true).apply { maxLines = 1 }
        info.addView(reciterBtn)
        row.addView(info, ui.weight())
        row.addView(ui.text("🎙 اختر القارئ", 14f, ui.theme.accent, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9))
            background = ui.rounded(Color.parseColor("#26FFFFFF"), 14, ui.theme.accent, 1)
            setOnClickListener { chooseReciter() }
        })
        bar.addView(row)
        val prog = ui.row().apply { setPadding(0, ui.dp(6), 0, 0) }
        timeView = ui.text("0:00", 12f, Color.parseColor("#CCFFFFFF"))
        seekBar = android.widget.SeekBar(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, fromUser: Boolean) { if (fromUser && prepared) player?.seekTo(v) }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }
        prog.addView(timeView, ui.wrap())
        prog.addView(seekBar, ui.weight())
        autoBtn = ui.text("", 12.5f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6))
            setOnClickListener {
                val on = !DuaAudio.autoplay(this@ReaderActivity)
                DuaAudio.setAutoplay(this@ReaderActivity, on)
                paintAuto()
                val next = DuaAudio.nextAfter(this@ReaderActivity, item.id)
                Toast.makeText(this@ReaderActivity,
                    if (!on) "التشغيل التلقائي متوقف" else if (next != null) "بعد هذا الدعاء يبدأ تلقائياً: ${next.title}" else "هذا آخر دعاء في القائمة",
                    Toast.LENGTH_SHORT).show()
            }
        }
        paintAuto()
        prog.addView(autoBtn, ui.wrap())
        bar.addView(prog)
        return bar
    }

    private var autoBtn: TextView? = null
    private fun paintAuto() {
        val on = DuaAudio.autoplay(this)
        autoBtn?.text = if (on) "⏭ تلقائي ✓" else "⏭ تلقائي"
        autoBtn?.setTextColor(if (on) Color.parseColor("#2A1A00") else Color.WHITE)
        autoBtn?.background = if (on) ui.rounded(ui.theme.accent, 14) else ui.rounded(Color.parseColor("#26FFFFFF"), 14, Color.parseColor("#80FFFFFF"), 1)
    }

    private fun fmt(ms: Int): String { val s = ms / 1000; return "%d:%02d".format(java.util.Locale.US, s / 60, s % 60) }

    private data class SwitchPosition(val line: Int?, val withinLine: Double, val fraction: Double, val playing: Boolean)
    private var pendingSwitch: SwitchPosition? = null

    private fun chooseReciter() {
        Dialogs.sheet(this, "🎙", "اختر القارئ", item.title) { col, dialog ->
            recs.forEach { r ->
                val sel = r.reciter == rec?.reciter
                col.addView(ui.text((if (sel) "◉  " else "○  ") + r.label, 17f, Colors.TEXT, bold = true).apply {
                    setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
                    background = ui.rounded(if (sel) Colors.SELECTED else Colors.CARD, 14, if (sel) ui.fill else Colors.STROKE, if (sel) 2 else 1)
                    setOnClickListener {
                        dialog.dismiss()
                        if (r.reciter == rec?.reciter) {
                            if (player == null) startPlayback()
                        } else {
                            val previous = rec
                            val active = player
                            if (previous != null && active != null && prepared) {
                                val ms = active.currentPosition
                                val sec = ms / 1000.0
                                val segment = previous.sync.getOrNull(Recitations.current(previous, sec))
                                val within = segment?.let {
                                    ((sec - it.start) / (it.end - it.start).coerceAtLeast(0.001)).coerceIn(0.0, 1.0)
                                } ?: 0.0
                                pendingSwitch = SwitchPosition(segment?.line, within, ms.toDouble() / active.duration.coerceAtLeast(1), active.isPlaying)
                            }
                            rec = r
                            reciterBtn?.text = r.name
                            releasePlayer()
                            startPlayback()
                        }
                    }
                }, ui.match(0, 4, 0, 4))
            }
            col.addView(ui.text("التلاوة تُشغَّل عبر الإنترنت، ويتم تظليل العبارة التي يقرؤها القارئ. اضغط على أي عبارة للانتقال إليها. «صوت فقط»: تلاوة بدون تظليل لأن توقيتها لم يجتز فحص الدقة.", 12.5f, Colors.MUTED).apply { setPadding(0, ui.dp(8), 0, 0) })
        }
    }

    private fun releasePlayer() {
        tick.removeCallbacksAndMessages(null)
        if (DuaAudio.prayerId == item.id) DuaAudio.release(this)
        playBtn?.text = "▶"; seekBar?.progress = 0; timeView?.text = "0:00"
        web.evaluateJavascript("hl(-1)", null); lastHl = -2
    }

    private fun startPlayback(seekMs: Int = -1, source: Int = 0) {
        val r = rec ?: return
        Recitations.remember(this, item.id, r.reciter)
        val p = player
        if (p != null && prepared) { if (seekMs >= 0) p.seekTo(seekMs); p.start(); playBtn?.text = "⏸"; loop(); DuaAudio.update(this); return }
        if (p != null) return // still preparing
        playBtn?.text = "…"
        DuaAudio.newPlayer(this, item.id, item.title, r.reciter, r.name).apply {
            setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            setOnPreparedListener {
                if (it !== player) return@setOnPreparedListener
                prepared = true
                seekBar?.max = it.duration
                // Skip any introduction: start where the dua itself begins (unless a phrase was tapped).
                val introSkip = ((r.sync.firstOrNull()?.start ?: 0.0) - 0.4).coerceAtLeast(0.0)
                val resume = pendingSwitch
                pendingSwitch = null
                val matching = resume?.line?.let { line -> r.sync.firstOrNull { it.line == line } }
                val target = when {
                    seekMs >= 0 -> seekMs
                    resume == null -> (introSkip * 1000).toInt()
                    matching != null -> ((matching.start + resume.withinLine * (matching.end - matching.start)) * 1000).toInt()
                    else -> (resume.fraction * it.duration).toInt()
                }
                it.seekTo(target.coerceIn(0, it.duration.coerceAtLeast(0)))
                if (resume?.playing != false) it.start()
                playBtn?.text = if (it.isPlaying) "⏸" else "▶"
                loop()
                DuaAudio.update(this@ReaderActivity)
            }
            setOnCompletionListener {
                if (it !== player) return@setOnCompletionListener
                playBtn?.text = "▶"; tick.removeCallbacksAndMessages(null)
                DuaAudio.completed(this@ReaderActivity)
            }
            setOnErrorListener { failed, _, _ ->
                if (failed !== player) return@setOnErrorListener true
                tryNextSource(r, seekMs, source); true
            }
            runCatching { setDataSource(r.urls[source]); prepareAsync() }.onFailure { tryNextSource(r, seekMs, source) }
        }
    }

    /** The recording failed to load from one address: try the next copy, or tell the user. */
    private fun tryNextSource(r: Recitations.Rec, seekMs: Int, source: Int) {
        releasePlayer()
        if (r != rec) return
        if (source + 1 < r.urls.size) startPlayback(seekMs, source + 1)
        else Toast.makeText(this, "تعذر تشغيل التلاوة — تأكد من اتصال الإنترنت", Toast.LENGTH_LONG).show()
    }

    private fun togglePlay() {
        val p = player
        if (p != null && prepared && p.isPlaying) { p.pause(); playBtn?.text = "▶"; tick.removeCallbacksAndMessages(null); DuaAudio.update(this) }
        else startPlayback()
    }

    private fun seekToLine(line: Int) {
        val r = rec ?: return
        val seg = r.sync.firstOrNull { it.line == line } ?: return
        val ms = (seg.start * 1000).toInt()
        if (player != null && prepared) { player?.seekTo(ms); if (player?.isPlaying != true) startPlayback() }
        else startPlayback(ms)
    }

    /** Every 100 ms: highlight the phrase being recited and move the progress bar. */
    private fun loop() {
        tick.removeCallbacksAndMessages(null)
        tick.post(object : Runnable {
            override fun run() {
                val p = player ?: return
                if (!prepared) return
                val ms = p.currentPosition
                seekBar?.progress = ms; timeView?.text = fmt(ms)
                rec?.let { r ->
                    val k = Recitations.current(r, ms / 1000.0)
                    val line = if (k >= 0) r.sync[k].line else -1
                    if (line != lastHl) { lastHl = line; web.evaluateJavascript("hl($line)", null) }
                }
                if (p.isPlaying) tick.postDelayed(this, 100)
            }
        })
    }

    /** Seek the recitation by [ms] (remote: ±10 s). */
    private fun seekBy(ms: Int) {
        val p = player ?: return
        if (!prepared) return
        p.seekTo((p.currentPosition + ms).coerceIn(0, p.duration))
    }

    /**
     * Remote control: media keys always work; with the text in focus the arrows scroll it, OK plays/pauses
     * and ◀ ▶ jump 10 s. Past the end of the text the arrow moves down to the player buttons.
     */
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean {
        if (e.action == android.view.KeyEvent.ACTION_DOWN) {
            when (e.keyCode) {
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (rec != null) togglePlay(); return true }
                android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(10_000); return true }
                android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10_000); return true }
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> { DuaAudio.skipFrom(this, item.id, rec?.reciter, 1); return true }
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { DuaAudio.skipFrom(this, item.id, rec?.reciter, -1); return true }
            }
            if (TvFocus.isTv(this)) {
                if (e.keyCode == android.view.KeyEvent.KEYCODE_MENU) { if (recs.isNotEmpty()) chooseReciter(); return true }
                if (currentFocus == null || currentFocus === web) {
                    when (e.keyCode) {
                        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-10_000); return true }
                        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(10_000); return true }
                        android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                        android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> {
                            if (currentFocus == null) web.requestFocus()
                            val code = if (e.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) 38 else if (e.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) 40 else 13
                            web.evaluateJavascript("tvKey($code)") { r ->
                                if (r != null && r.contains("leave")) {
                                    if (code == 40) (playBtn ?: backView).requestFocus() else aaView.requestFocus()
                                }
                            }
                            return true
                        }
                        android.view.KeyEvent.KEYCODE_BACK -> if (playBtn != null) { playBtn?.requestFocus(); return true }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Immersive.apply(window)
    }

    override fun onPause() {
        super.onPause()
        // The recitation keeps playing in the background; only the on-screen updates stop.
        tick.removeCallbacksAndMessages(null)
        if (DuaAudio.onChange != null) DuaAudio.onChange = null
    }

    override fun onResume() {
        super.onResume()
        DuaAudio.onChange = { onAudioChanged() }
        paintAuto()
        onAudioChanged()
    }

    /** Autoplay moved on to another dua: show its page (which attaches to the playing recitation). */
    private fun onAudioChanged() {
        val other = DuaAudio.prayerId
        if (other != null && other != item.id && DuaAudio.reciter != null && Prayers.find(this, other) != null) {
            DuaAudio.onChange = null
            ReaderActivity.open(this, other)
            overridePendingTransition(0, 0)
            finish()
            return
        }
        syncPlayerUi()
    }

    /** Match the bar to the shared player (it may have been paused or stopped from the notification). */
    private fun syncPlayerUi() {
        if (playBtn == null) return
        val p = player
        if (p == null) {
            playBtn?.text = "▶"; seekBar?.progress = 0; timeView?.text = "0:00"
            if (lastHl != -2) { web.evaluateJavascript("hl(-1)", null); lastHl = -2 }
            return
        }
        if (!prepared) { playBtn?.text = "…"; return }
        seekBar?.max = p.duration
        playBtn?.text = if (p.isPlaying) "⏸" else "▶"
        lastHl = -2
        loop()
    }

    override fun onDestroy() {
        tick.removeCallbacksAndMessages(null)
        // Leaving the dua page («عودة» / back) ends its recitation.
        if (isFinishing && DuaAudio.prayerId == item.id) DuaAudio.release(this)
        super.onDestroy()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** Starts of a new thought in a dua (checked without tashkeel). */
    private val paragraphStarts = listOf("اللهم", "الهي", "إلهي", "يا رب", "السلام", "سبحانك", "يا من", "اسالك", "أسألك")
    private val harakat = Regex("[\u064B-\u065F\u0670\u06D6-\u06ED\u0640]")
    private fun startsThought(s: String): Boolean {
        val plain = harakat.replace(s.trim(), "").replace("ٱ", "ا").replace("أ", "ا").replace("إ", "ا").replace("آ", "ا")
        return paragraphStarts.any { plain.startsWith(it.replace("أ", "ا").replace("إ", "ا")) }
    }

    /** Joins the short source phrases into book-style paragraphs: «phrase ، phrase ، … .» */
    private fun paragraphs(): String {
        val out = StringBuilder()
        val cur = ArrayList<String>()
        val curIdx = ArrayList<Int>()
        fun flush() {
            if (cur.isEmpty()) return
            out.append("<p class='ar'>")
            cur.forEachIndexed { k, t ->
                val clean = esc(t.trim().trimEnd('،', ',', '.', '؛', ' '))
                out.append("<span class='ph' id='l${curIdx[k]}' onclick='Z.seek(${curIdx[k]})'>").append(clean).append("</span>")
                out.append(if (k < cur.size - 1) "\u00A0، " else "\u00A0.")
            }
            out.append("</p>")
            cur.clear(); curIdx.clear()
        }
        for ((li, l) in item.lines.withIndex()) {
            when {
                l.isHeading -> { flush(); out.append(if (l.text == "❖") "<div class='sep'>❖</div>" else "<h3>${esc(l.text)}</h3>") }
                l.isNote -> { flush(); out.append("<p class='note'>${esc(l.text)}</p>") }
                else -> {
                    val len = cur.sumOf { it.length }
                    if (cur.isNotEmpty() && len > 220 && startsThought(l.text)) flush()
                    if (cur.isNotEmpty() && len > 700) flush()
                    cur += l.text; curIdx += li
                }
            }
        }
        flush()
        return out.toString()
    }

    private fun load() {
        val html = """<!doctype html><html dir="rtl"><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>
@font-face{font-family:'ZSans';src:url('fonts/sans-400.woff2') format('woff2');font-weight:400}
@font-face{font-family:'ZSans';src:url('fonts/sans-700.woff2') format('woff2');font-weight:700}
@font-face{font-family:'ZNaskh';src:url('fonts/naskh-400.woff2') format('woff2');font-weight:400}
@font-face{font-family:'ZNaskh';src:url('fonts/naskh-700.woff2') format('woff2');font-weight:700}
:root{--hl:rgba(212,169,47,.35);--bg:#F8F4EA;--fg:#1B1B1B;--mu:#8A6D3B;--sz:24px;--ff:'ZSans'}
html,body{background:var(--bg);-webkit-user-select:none;user-select:none;-webkit-touch-callout:none}
body{margin:0;padding:22px 20px 90px;color:var(--fg);font-family:var(--ff),serif}
.ar{font-size:var(--sz);line-height:1.95;margin:0 0 1.6em;text-align:justify;text-align-last:right;word-spacing:.04em}
.note{font-size:calc(var(--sz)*.68);line-height:1.8;color:var(--mu);text-align:center;margin:.2em 0 1.2em;font-weight:700}
h3{font-size:calc(var(--sz)*.8);color:var(--mu);text-align:center;margin:1.4em 0 .8em}
.sep{text-align:center;color:var(--mu);margin:.4em 0 1.2em;font-size:calc(var(--sz)*.7)}
.ph{border-radius:6px;transition:background .25s}
.ph.cur{background:var(--hl);box-shadow:0 0 0 3px var(--hl)}
.ph.tv{outline:4px solid #FFC94D;outline-offset:2px;border-radius:8px}
.src{font-size:13px;color:var(--mu);text-align:center;margin-top:2.4em;opacity:.8}
</style></head><body style="padding-bottom:${if (recs.isNotEmpty()) 150 else 90}px">${paragraphs()}<div class='src'>${esc(item.source)}</div>
<script>var curEl=null,follow=true,lastTouch=0;
window.addEventListener('touchstart',function(){lastTouch=Date.now();},{passive:true});
function hl(i){var e=document.getElementById('l'+i);if(e===curEl)return;if(curEl)curEl.classList.remove('cur');curEl=e;if(!e)return;e.classList.add('cur');
 if(Date.now()-lastTouch>4000){var r=e.getBoundingClientRect();if(r.top<90||r.bottom>window.innerHeight-60){window.scrollTo({top:window.scrollY+r.top-window.innerHeight*0.33,behavior:'smooth'});}}}
var tvEl=null,tvCur=-1,phs=null;
function tvList(){if(!phs)phs=[].slice.call(document.querySelectorAll('.ph'));}
function tvSet(i){tvList();if(i<0||i>=phs.length)return false;if(tvEl)tvEl.classList.remove('tv');tvEl=phs[i];tvCur=i;tvEl.classList.add('tv');tvEl.scrollIntoView({block:'center',behavior:'smooth'});lastTouch=Date.now();return true;}
function tvStart(){tvList();var i=curEl?phs.indexOf(curEl):-1;tvSet(i>=0?i:(tvCur>=0?tvCur:0));}
function tvClear(){if(tvEl){tvEl.classList.remove('tv');tvEl=null;}}
function tvKey(c){tvList();if(!tvEl)tvStart();
 if(c==40)return tvSet(tvCur+1)?'ok':'leave';
 if(c==38)return tvSet(tvCur-1)?'ok':'leave';
 if(tvEl){Z.seek(parseInt(tvEl.id.slice(1)));}return 'ok';}
function setStyle(bg,fg,mu,sz,ff){var r=document.documentElement.style;r.setProperty('--bg',bg);r.setProperty('--fg',fg);r.setProperty('--mu',mu);r.setProperty('--sz',sz+'px');r.setProperty('--ff',ff);}</script>
</body></html>"""
        web.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "utf-8", null)
        apply()
    }

    private fun apply() {
        val c = schemes[scheme] ?: schemes.getValue("paper")
        web.setBackgroundColor(Color.parseColor(c.bg))
        header.setBackgroundColor(Color.parseColor(c.bar))
        listOf(titleView, aaView).forEach { it.setTextColor(Color.parseColor(c.barFg)) }
        backView.setTextColor(Color.parseColor(c.mu))
        window.decorView.setBackgroundColor(Color.parseColor(c.bg))
        val ff = if (font == "naskh") "'ZNaskh'" else "'ZSans'"
        web.evaluateJavascript("setStyle('${c.bg}','${c.fg}','${c.mu}',$size,\"$ff\")", null)
    }

    /** «Aa»: text size, font, colours, audio. */
    private fun settings() {
        Dialogs.sheet(this, "Aa", "إعدادات القراءة", null) { col, dialog ->
            col.addView(ui.text("حجم الخط", 15f, Colors.TEXT, bold = true), ui.match(0, 4, 0, 4))
            val sizeRow = ui.row()
            val sizeLabel = ui.text("$size", 18f, Colors.TEXT, bold = true).apply { gravity = Gravity.CENTER }
            fun sbtn(label: String, d: Int) = ui.text(label, 20f, ui.onFill, bold = true).apply {
                gravity = Gravity.CENTER
                background = ui.rounded(ui.fill, 14)
                setOnClickListener { size = (size + d).coerceIn(16, 56); sizeLabel.text = "$size"; apply() }
            }
            sizeRow.addView(sbtn("أ−", -2), LinearLayout.LayoutParams(0, ui.dp(50), 1f))
            sizeRow.addView(sizeLabel, LinearLayout.LayoutParams(0, ui.dp(50), 1f))
            sizeRow.addView(sbtn("أ+", 2), LinearLayout.LayoutParams(0, ui.dp(50), 1f))
            col.addView(sizeRow)

            col.addView(ui.text("نوع الخط", 15f, Colors.TEXT, bold = true), ui.match(0, 14, 0, 4))
            val fontRow = ui.row()
            val fontViews = ArrayList<Pair<String, TextView>>()
            fun paintFonts() = fontViews.forEach { (id, v) ->
                v.background = ui.rounded(Colors.CARD, 14, if (id == font) ui.theme.accent else Colors.STROKE, if (id == font) 3 else 1)
            }
            listOf("sans" to "عصري واضح", "naskh" to "نسخ تقليدي").forEach { (id, name) ->
                val v = ui.text("بِسْمِ اللَّهِ — $name", 15f, Colors.TEXT, bold = true).apply {
                    gravity = Gravity.CENTER
                    setPadding(ui.dp(6), ui.dp(14), ui.dp(6), ui.dp(14))
                    setOnClickListener { font = id; paintFonts(); apply() }
                }
                fontViews += id to v
                fontRow.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(ui.dp(4), 0, ui.dp(4), 0) })
            }
            paintFonts()
            col.addView(fontRow)

            col.addView(ui.text("الألوان", 15f, Colors.TEXT, bold = true), ui.match(0, 14, 0, 4))
            val schemeViews = ArrayList<Pair<String, TextView>>()
            fun paintSchemes() = schemeViews.forEach { (id, v) ->
                val c = schemes.getValue(id)
                v.background = ui.rounded(Color.parseColor(c.bg), 14, if (id == scheme) ui.theme.accent else Color.parseColor("#C8C2B4"), if (id == scheme) 3 else 1)
            }
            schemes.entries.chunked(3).forEach { chunk ->
                val r = ui.row()
                chunk.forEach { (id, c) ->
                    val v = ui.text(c.name, 14f, Color.parseColor(c.fg), bold = true).apply {
                        gravity = Gravity.CENTER
                        setPadding(ui.dp(4), ui.dp(14), ui.dp(4), ui.dp(14))
                        setOnClickListener { scheme = id; paintSchemes(); apply() }
                    }
                    schemeViews += id to v
                    r.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) })
                }
                col.addView(r)
            }
            paintSchemes()

            if (item.audio != null && hasAudio(item.audio!!)) {
                val play = ui.outlineButton(if (player?.isPlaying == true) "⏸ إيقاف الصوت" else "▶ استماع للدعاء") {}
                play.setOnClickListener { toggleAudio(play) }
                col.addView(play, ui.match(0, 14, 0, 0))
            }
            col.addView(ui.primaryButton("تم") { dialog.dismiss() }, ui.match(0, 10, 0, 0))
        }
    }

    private fun hasAudio(file: String) = runCatching { assets.list("audio")?.contains(file) == true }.getOrDefault(false)

    private fun toggleAudio(btn: TextView) {
        val p = player
        when {
            p != null && p.isPlaying -> { p.pause(); btn.text = "▶ استماع للدعاء" }
            p != null -> { p.start(); btn.text = "⏸ إيقاف الصوت" }
            else -> runCatching {
                val afd = assets.openFd("audio/${item.audio}")
                DuaAudio.newPlayer(this, item.id, item.title, null, "").apply {
                    setDataSource(afd.fileDescriptor, afd.startOffset, afd.length); afd.close()
                    setOnCompletionListener { btn.text = "▶ استماع للدعاء" }
                    prepare(); start()
                    DuaAudio.prepared = true
                }
                DuaAudio.update(this)
                btn.text = "⏸ إيقاف الصوت"
            }.onFailure { Toast.makeText(this, "تعذر تشغيل الصوت", Toast.LENGTH_LONG).show() }
        }
    }

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_RECITER = "reciter"
        fun open(ctx: Context, id: String, reciter: String? = null) =
            ctx.startActivity(Intent(ctx, ReaderActivity::class.java).putExtra(EXTRA_ID, id).apply { if (reciter != null) putExtra(EXTRA_RECITER, reciter) })
    }
}

/** Full-text duas and ziyarat, loaded from assets/prayers.json. */
object Prayers {
    data class Line(val text: String, val isHeading: Boolean = false, val isNote: Boolean = false)
    data class Item(val id: String, val kind: String, val title: String, val subtitle: String, val intro: String,
                    val lines: List<Line>, val source: String, val audio: String?)

    @Volatile private var cache: List<Item>? = null

    fun all(ctx: Context): List<Item> = cache ?: synchronized(this) {
        cache ?: run {
            val json = ctx.assets.open("prayers.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o: JSONObject = arr.getJSONObject(i)
                val ls = o.getJSONArray("lines")
                Item(
                    o.getString("id"), o.getString("kind"), o.getString("title"), o.optString("subtitle"), o.optString("intro"),
                    (0 until ls.length()).map { j ->
                        val l = ls.getJSONObject(j)
                        Line(l.getString("t"), l.optBoolean("h"), l.optBoolean("n"))
                    },
                    o.optString("source"), o.optString("audio").ifBlank { null },
                )
            }.also { cache = it }
        }
    }

    fun find(ctx: Context, id: String) = all(ctx).firstOrNull { it.id == id }
    /** The duas the user wants first, in this order; the others follow in their usual order. */
    private val DUA_FIRST = listOf("sabah", "ahd", "tawassul", "kumayl")
    fun duas(ctx: Context) = all(ctx).filter { it.kind == "dua" }
        .sortedBy { d -> DUA_FIRST.indexOf(d.id).let { if (it >= 0) it else DUA_FIRST.size } }
    /** The list a dua belongs to, in the order shown to the user. */
    fun forKind(ctx: Context, kind: String) = if (kind == "dua") duas(ctx) else ziyarat(ctx)
    fun ziyarat(ctx: Context) = all(ctx).filter { it.kind == "ziyarat" }
}
