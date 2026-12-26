package com.turktv.player

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class MainActivity : Activity() {

    companion object {
        private const val PREFS = "turktv"
        private const val KEY_LIVE = "last_live"
        private val ACCENT = Color.parseColor("#E11D48")
        private val GRAY = Color.parseColor("#9CA3AF")
    }

    private class EpRef(val series: Item, val season: Int, val episode: Int)

    private class Playable(
        val kind: Int,
        val key: String,
        val title: String,
        val sources: List<String>,
        val ep: EpRef?
    )

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private var unit = 10f
    private var screenW = 0
    private var screenH = 0
    private var isTv = false
    private var started = false
    private var destroyed = false
    private var initialDone = false
    private var seenVersion = -1
    private var lastFetch = 0L
    private var lastUpdateCheck = 0L
    private var lastVodPos = 0L

    // görünümler
    private lateinit var root: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var spinner: ProgressBar
    private lateinit var infoView: TextView
    private lateinit var msgView: TextView
    private lateinit var vodBar: LinearLayout
    private lateinit var vodTitle: TextView
    private lateinit var vodTime: TextView
    private lateinit var vodMenu: TextView
    private lateinit var seekBar: SeekBar
    private var userSeeking = false
    private lateinit var panel: FrameLayout
    private lateinit var sectionRow: LinearLayout
    private val sectionTabs = ArrayList<TextView>()
    private lateinit var editBtn: TextView
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var tabRow: LinearLayout
    private val subTabs = ArrayList<TextView>()
    private lateinit var crumb: TextView
    private lateinit var listView: ListView
    private lateinit var emptyView: TextView
    private val rowAdapter = RowAdapter()
    private lateinit var confirmBox: LinearLayout
    private lateinit var confirmText: TextView
    private lateinit var confirmYes: TextView
    private lateinit var confirmNo: TextView
    private var confirmSel = 0
    private var confirmAction: (() -> Unit)? = null
    private lateinit var gestures: GestureDetector

    // panel durumu
    private var secIdx = 0
    private var tabIdx = 0
    private var focusRow = 2
    private var selPos = 0
    private var drill = 0
    private var drillSeries: Item? = null
    private var drillSeason = 0
    private var rows: List<String> = emptyList()
    private var playingPos = -1

    // oynatma durumu
    private var player: ExoPlayer? = null
    private var cur: Playable? = null
    private var order: List<String> = emptyList()
    private var srcPos = 0
    private var failed = false
    private var pendingUrl = ""
    private var crashedLast = false
    private val markStable = Runnable {
        clearPending()
        val c = cur
        if (c != null && c.kind == 0) prefs.edit().putString("good_live", c.title).apply()
    }
    private var resumePos = 0L
    private var statusShown = false
    private var numberBuffer = ""
    private var lastBackAt = 0L
    private val swallowed = HashSet<Int>()

    private val hideInfo = Runnable { infoView.visibility = View.GONE }
    private val hideMsg = Runnable { msgView.visibility = View.GONE }
    private val commitNumber = Runnable { commitNumberNow() }
    private val nextSource = Runnable {
        if (cur != null && started) {
            releasePlayer()
            startSource()
        }
    }
    private val liveRetry = Runnable {
        if (cur != null && started) {
            srcPos = 0
            failed = false
            releasePlayer()
            startSource()
        }
    }
    private val watchdog = Runnable {
        val p = player
        if (cur != null && p != null && p.playbackState != Player.STATE_READY) onSourceFailed()
    }
    private val vodTick = object : Runnable {
        override fun run() {
            updateVodBar()
            if (vodBar.visibility == View.VISIBLE) handler.postDelayed(this, 500)
        }
    }
    private val hideVodBarRun = Runnable {
        val p = player
        if (p != null && p.playWhenReady) vodBar.visibility = View.GONE
    }

    private fun guard() = getSharedPreferences("crash", MODE_PRIVATE)

    private fun levelKey(url: String) = "lvl_" + currentVersionCode() + "_" + url

    private fun clearPending() {
        handler.removeCallbacks(markStable)
        guard().edit().remove("pending").commit()
    }

    /** Uygulama bir yayını açarken kapandıysa: o yayını işaretle, açılışta tekrar başlatma. */
    private fun checkLastCrash() {
        val url = guard().getString("pending", null) ?: return
        val level = guard().getInt(levelKey(url), 0) + 1
        guard().edit().putInt(levelKey(url), level).remove("pending").commit()
        crashedLast = true
        if (Build.VERSION.SDK_INT >= 30 && guard().getString("last", null) == null) {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val info = am.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()
            if (info != null) {
                guard().edit().putString("last", "kod ${info.reason} ${info.description ?: ""}").apply()
            }
        }
    }

    private fun lib(): Library = LibraryStore.current

    // ---------------------------------------------------------------- yaşam döngüsü

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)

        val dm = resources.displayMetrics
        screenW = max(dm.widthPixels, dm.heightPixels)
        screenH = min(dm.widthPixels, dm.heightPixels)
        unit = screenH / 100f

        val um = getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        isTv = um.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)

        checkLastCrash()
        buildUi()
        setupGestures()
        seenVersion = LibraryStore.version
        try {
            File(getExternalFilesDir(null) ?: cacheDir, "update.apk").delete()
        } catch (e: Exception) {
            // önemli değil
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        val crash = getSharedPreferences("crash", MODE_PRIVATE)
        val last = crash.getString("last", null)
        if (last != null) {
            crash.edit().remove("last").apply()
            handler.postDelayed({ showMessage("Son hata: $last", 15000) }, 500)
        }
        val now = System.currentTimeMillis()
        if (seenVersion != LibraryStore.version) {
            seenVersion = LibraryStore.version
            onLibraryChanged()
        }
        if (!initialDone) {
            initialDone = true
            startInitial()
        } else {
            val c = cur
            if (c != null) play(c, lastVodPos)
        }
        if (now - lastFetch > 60_000L) {
            lastFetch = now
            refreshRemote()
        }
        if (now - lastUpdateCheck > 6 * 3_600_000L) {
            lastUpdateCheck = now
            checkUpdate()
        }
    }

    override fun onStop() {
        started = false
        val c = cur
        lastVodPos = if (c != null && c.kind != 0) (player?.currentPosition ?: 0L) else 0L
        handler.removeCallbacks(nextSource)
        handler.removeCallbacks(liveRetry)
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(commitNumber)
        numberBuffer = ""
        hideVodBarNow()
        clearPending()
        releasePlayer()
        super.onStop()
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }

    private fun startInitial() {
        val ch = lib().sections[0]
        if (ch.isEmpty()) {
            openPanel()
            return
        }
        val last = prefs.getString(if (crashedLast) "good_live" else KEY_LIVE, null)
        val found = ch.firstOrNull { it.title == last }
        if (crashedLast && found == null) {
            openPanel()
            return
        }
        val item = found ?: ch[0]
        playLive(item)
        showMessage(getString(R.string.hint), 6000)
    }

    private fun refreshRemote() {
        val url = Config.listUrl
        if (url.isEmpty()) return
        if (System.currentTimeMillis() - LibraryStore.localEditAt < 10 * 60_000L) return
        LibraryStore.fetchRemote(applicationContext, url) {
            runOnUiThread {
                if (!destroyed) {
                    seenVersion = LibraryStore.version
                    onLibraryChanged()
                }
            }
        }
    }

    private fun onLibraryChanged() {
        if (secIdx !in 0..2) secIdx = 0
        if (tabIdx > cats().size) tabIdx = 0
        if (drill > 0) {
            drill = 0
            drillSeries = null
            applyDrillUi()
        }
        if (panelVisible()) {
            buildSubTabs()
            refreshList()
        }
        if (cur == null && lib().sections[0].isNotEmpty() && started && initialDone && !panelVisible()) {
            playLive(lib().sections[0][0])
        }
    }

    // ---------------------------------------------------------------- arayüz

    private fun px(u: Float): Int = (unit * u).toInt()

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    private fun rounded(color: Int, radiusUnits: Float = 2f): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = unit * radiusUnits
        }

    private fun overlayText(sizeUnits: Float): TextView = TextView(this).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, unit * sizeUnits)
        setShadowLayer(unit * 0.4f, 0f, 0f, Color.BLACK)
        setPadding(px(2.5f), px(1.5f), px(2.5f), px(1.5f))
        background = rounded(0xAA000000.toInt(), 1.5f)
        visibility = View.GONE
    }

    private fun tabView(label: String, sizeUnits: Float = 3.6f): TextView = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_PX, unit * sizeUnits)
        setPadding(px(2.4f), px(1f), px(2.4f), px(1f))
        setSingleLine(true)
    }

    private fun tabParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = px(1f) }

    private fun styleTab(tv: TextView, selected: Boolean, focused: Boolean) {
        tv.setTextColor(if (selected) Color.WHITE else GRAY)
        tv.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        tv.background = if (selected) rounded(if (focused) ACCENT else 0x44FFFFFF) else null
    }

    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        setContentView(root)

        playerView = PlayerView(this)
        playerView.useController = false
        playerView.isFocusable = false
        playerView.keepScreenOn = true
        root.addView(playerView, matchParent())

        spinner = ProgressBar(this)
        spinner.visibility = View.GONE
        root.addView(spinner, FrameLayout.LayoutParams(px(9f), px(9f), Gravity.CENTER))

        infoView = overlayText(5.5f)
        infoView.setTypeface(null, Typeface.BOLD)
        root.addView(
            infoView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { setMargins(px(4f), px(4f), 0, 0) }
        )

        msgView = overlayText(3.4f)
        msgView.gravity = Gravity.CENTER
        root.addView(
            msgView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { setMargins(px(4f), px(4f), px(4f), 0) }
        )

        buildVodBar()
        buildPanel()
        buildConfirm()
    }

    private fun buildVodBar() {
        vodBar = LinearLayout(this)
        vodBar.orientation = LinearLayout.VERTICAL
        vodBar.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x00000000, 0xCC000000.toInt(), 0xEE000000.toInt())
        )
        vodBar.setPadding(px(5f), px(6f), px(5f), px(3f))
        vodBar.visibility = View.GONE

        vodTitle = TextView(this)
        vodTitle.setTextColor(Color.WHITE)
        vodTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, unit * 3.8f)
        vodTitle.setSingleLine(true)
        vodTitle.ellipsize = TextUtils.TruncateAt.END
        vodBar.addView(
            vodTitle,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL

        vodMenu = tabView(getString(R.string.menu_btn), 3.4f)
        vodMenu.setTextColor(Color.WHITE)
        vodMenu.setOnClickListener { openPanel() }
        vodMenu.visibility = if (isTv) View.GONE else View.VISIBLE
        row.addView(vodMenu, tabParams())

        seekBar = SeekBar(this)
        seekBar.isFocusable = false
        seekBar.max = 1
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) player?.seekTo(progress * 1000L)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                userSeeking = true
                handler.removeCallbacks(hideVodBarRun)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                userSeeking = false
                handler.removeCallbacks(hideVodBarRun)
                handler.postDelayed(hideVodBarRun, 5000)
            }
        })
        row.addView(seekBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        vodTime = TextView(this)
        vodTime.setTextColor(Color.WHITE)
        vodTime.setTextSize(TypedValue.COMPLEX_UNIT_PX, unit * 3.2f)
        vodTime.setPadding(px(2f), 0, 0, 0)
        row.addView(vodTime)

        vodBar.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            vodBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
    }

    private fun buildPanel() {
        panel = FrameLayout(this)
        panel.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0xF5000000.toInt(), 0xEB000000.toInt(), 0xC0000000.toInt(), 0x00000000)
        )
        panel.isClickable = true
        panel.visibility = View.GONE

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(px(4f), px(4f), px(1f), px(2f))

        sectionRow = LinearLayout(this)
        sectionRow.orientation = LinearLayout.HORIZONTAL
        sectionRow.gravity = Gravity.CENTER_VERTICAL
        val names = intArrayOf(R.string.sec_channels, R.string.sec_movies, R.string.sec_series)
        for (i in 0..2) {
            val tv = tabView(getString(names[i]), 3.4f)
            tv.setOnClickListener { setSection(i) }
            sectionTabs.add(tv)
            sectionRow.addView(tv, tabParams())
        }
        sectionRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        editBtn = tabView(getString(R.string.edit_btn), 3.2f)
        editBtn.setTextColor(GRAY)
        editBtn.setOnClickListener { startActivity(Intent(this, EditorActivity::class.java)) }
        editBtn.visibility = if (isTv) View.GONE else View.VISIBLE
        sectionRow.addView(editBtn, tabParams())
        col.addView(
            sectionRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        tabScroll = HorizontalScrollView(this)
        tabScroll.isHorizontalScrollBarEnabled = false
        tabRow = LinearLayout(this)
        tabRow.orientation = LinearLayout.HORIZONTAL
        tabScroll.addView(tabRow)
        col.addView(
            tabScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(1f) }
        )

        crumb = TextView(this)
        crumb.setTextColor(Color.WHITE)
        crumb.setTextSize(TypedValue.COMPLEX_UNIT_PX, unit * 3.8f)
        crumb.setTypeface(null, Typeface.BOLD)
        crumb.setSingleLine(true)
        crumb.ellipsize = TextUtils.TruncateAt.END
        crumb.setPadding(px(2.4f), px(1f), px(2.4f), px(1f))
        crumb.visibility = View.GONE
        crumb.setOnClickListener { panelBack() }
        col.addView(
            crumb,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        listView = ListView(this)
        listView.adapter = rowAdapter
        listView.divider = null
        listView.dividerHeight = 0
        listView.selector = ColorDrawable(Color.TRANSPARENT)
        listView.isFocusable = false
        listView.isFocusableInTouchMode = false
        listView.overScrollMode = View.OVER_SCROLL_NEVER
        listView.isVerticalFadingEdgeEnabled = true
        listView.setFadingEdgeLength(px(5f))
        listView.setOnItemClickListener { _, _, position, _ ->
            selPos = position
            focusRow = 2
            activate(position)
        }
        col.addView(
            listView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = px(1.5f)
            }
        )

        emptyView = TextView(this)
        emptyView.setTextColor(GRAY)
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_PX, unit * 3.8f)
        emptyView.setPadding(px(2.4f), px(3f), px(2.4f), 0)
        emptyView.visibility = View.GONE
        col.addView(
            emptyView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        listView.emptyView = emptyView

        panel.addView(
            col,
            FrameLayout.LayoutParams(
                (screenW * 0.44f).toInt(),
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START
            )
        )
        root.addView(
            panel,
            FrameLayout.LayoutParams(
                (screenW * 0.56f).toInt(),
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START
            )
        )
    }

    private fun buildConfirm() {
        confirmBox = LinearLayout(this)
        confirmBox.orientation = LinearLayout.VERTICAL
        confirmBox.gravity = Gravity.CENTER_HORIZONTAL
        confirmBox.background = rounded(0xF2111827.toInt(), 2.5f)
        confirmBox.setPadding(px(6f), px(5f), px(6f), px(5f))
        confirmBox.isClickable = true
        confirmBox.visibility = View.GONE

        confirmText = TextView(this)
        confirmText.setTextColor(Color.WHITE)
        confirmText.setTextSize(TypedValue.COMPLEX_UNIT_PX, unit * 4f)
        confirmText.gravity = Gravity.CENTER
        confirmBox.addView(confirmText)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        confirmYes = tabView(getString(R.string.yes_btn), 4f)
        confirmNo = tabView(getString(R.string.no_btn), 4f)
        confirmYes.setOnClickListener {
            confirmSel = 0
            confirmDone(true)
        }
        confirmNo.setOnClickListener {
            confirmSel = 1
            confirmDone(false)
        }
        row.addView(confirmYes, tabParams())
        row.addView(confirmNo, tabParams())
        confirmBox.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(4f) }
        )
        root.addView(
            confirmBox,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
    }

    private fun showConfirm(message: String, action: () -> Unit) {
        confirmText.text = message
        confirmAction = action
        confirmSel = 0
        styleConfirm()
        confirmBox.visibility = View.VISIBLE
    }

    private fun styleConfirm() {
        styleTab(confirmYes, confirmSel == 0, true)
        styleTab(confirmNo, confirmSel == 1, true)
    }

    private fun confirmDone(yes: Boolean) {
        confirmBox.visibility = View.GONE
        val a = confirmAction
        confirmAction = null
        if (yes && a != null) a()
    }

    private inner class RowAdapter : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView as? TextView) ?: TextView(this@MainActivity).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, unit * 4.2f)
                setPadding(px(2.5f), px(1.6f), px(2.5f), px(1.6f))
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
            }
            val selected = position == selPos
            val playing = position == playingPos
            tv.text = rows[position]
            tv.setTextColor(if (playing) ACCENT else Color.WHITE)
            tv.setTypeface(null, if (playing || selected) Typeface.BOLD else Typeface.NORMAL)
            tv.background = if (selected) {
                rounded(if (focusRow == 2) 0x66E11D48 else 0x22FFFFFF)
            } else {
                null
            }
            return tv
        }
    }

    // ---------------------------------------------------------------- panel mantığı

    private fun panelVisible(): Boolean = panel.visibility == View.VISIBLE

    private fun cats(): List<String> = lib().categories(secIdx)

    private fun items(): List<Item> {
        val all = lib().sections[secIdx]
        if (tabIdx <= 0) return all
        val c = cats()
        if (tabIdx > c.size) return all
        val cat = c[tabIdx - 1]
        return all.filter { it.categories.contains(cat) }
    }

    private fun buildSubTabs() {
        tabRow.removeAllViews()
        subTabs.clear()
        val names = ArrayList<String>()
        names.add(getString(R.string.tab_all))
        names.addAll(cats())
        for (i in names.indices) {
            val tv = tabView(names[i], 3.4f)
            tv.setOnClickListener { setTab(i) }
            subTabs.add(tv)
            tabRow.addView(tv, tabParams())
        }
        styleTabs()
    }

    private fun styleTabs() {
        for (i in sectionTabs.indices) styleTab(sectionTabs[i], i == secIdx, focusRow == 0)
        for (i in subTabs.indices) styleTab(subTabs[i], i == tabIdx, focusRow == 1)
        val v = subTabs.getOrNull(tabIdx)
        if (v != null) tabScroll.post { tabScroll.smoothScrollTo(max(0, v.left - px(6f)), 0) }
    }

    private fun setSection(i: Int) {
        secIdx = i
        tabIdx = 0
        selPos = 0
        drill = 0
        drillSeries = null
        buildSubTabs()
        applyDrillUi()
        refreshList()
        listView.setSelection(0)
    }

    private fun setTab(i: Int) {
        tabIdx = i
        selPos = 0
        styleTabs()
        refreshList()
        listView.setSelection(0)
    }

    private fun setFocusRow(r: Int) {
        focusRow = r
        styleTabs()
        rowAdapter.notifyDataSetChanged()
    }

    private fun applyDrillUi() {
        val s = drillSeries
        if (drill > 0 && s != null) {
            sectionRow.visibility = View.GONE
            tabScroll.visibility = View.GONE
            crumb.visibility = View.VISIBLE
            crumb.text = if (drill == 1 || s.seasons.size == 1) {
                "‹  " + s.title
            } else {
                "‹  " + s.title + "  ·  " + s.seasons[drillSeason].name
            }
            focusRow = 2
        } else {
            sectionRow.visibility = View.VISIBLE
            tabScroll.visibility = View.VISIBLE
            crumb.visibility = View.GONE
        }
    }

    private fun refreshList() {
        val s = drillSeries
        rows = when {
            drill == 1 && s != null -> s.seasons.map { it.name }
            drill == 2 && s != null -> s.seasons[drillSeason].episodes.map { it.title }
            else -> {
                val list = items()
                if (secIdx == 0) {
                    val all = lib().sections[0]
                    list.map { (all.indexOf(it) + 1).toString() + "    " + it.title }
                } else {
                    list.map { it.title }
                }
            }
        }
        if (selPos >= rows.size) selPos = max(0, rows.size - 1)
        playingPos = computePlayingPos()
        emptyView.text = when (secIdx) {
            1 -> "Henüz film eklenmedi"
            2 -> "Henüz dizi eklenmedi"
            else -> "Liste boş"
        }
        rowAdapter.notifyDataSetChanged()
    }

    private fun computePlayingPos(): Int {
        val c = cur ?: return -1
        val s = drillSeries
        if (drill == 2 && s != null) {
            val ep = c.ep ?: return -1
            return if (ep.series === s && ep.season == drillSeason) ep.episode else -1
        }
        if (drill == 1) return -1
        if (c.kind != secIdx) return -1
        val title = c.ep?.series?.title ?: c.title
        return items().indexOfFirst { it.title == title }
    }

    private fun moveSel(d: Int) {
        selPos = (selPos + d).coerceIn(0, max(0, rows.size - 1))
        rowAdapter.notifyDataSetChanged()
        val rowH = listView.getChildAt(0)?.height ?: 0
        val first = listView.firstVisiblePosition
        val view = listView.getChildAt(selPos - first)
        if (view == null || view.top < 0 || view.bottom > listView.height) {
            val top = if (d < 0) 0 else max(0, listView.height - rowH)
            listView.setSelectionFromTop(selPos, top)
        }
    }

    private fun openPanel() {
        val c = cur
        drill = 0
        drillSeries = null
        secIdx = 0
        tabIdx = 0
        focusRow = 2
        buildSubTabs()
        applyDrillUi()
        for (t in sectionTabs) t.visibility = View.GONE
        tabScroll.visibility = View.GONE
        refreshList()
        selPos = if (playingPos >= 0) playingPos else 0
        rowAdapter.notifyDataSetChanged()
        hideVodBarNow()
        hideMessageNow()
        panel.visibility = View.VISIBLE
        val target = selPos
        listView.post { listView.setSelection(target) }
    }

    private fun closePanel() {
        panel.visibility = View.GONE
        drill = 0
        drillSeries = null
    }

    private fun activate(pos: Int) {
        when (drill) {
            0 -> {
                val list = items()
                if (pos !in list.indices) return
                val item = list[pos]
                when (secIdx) {
                    0 -> {
                        playLive(item)
                        closePanel()
                    }
                    1 -> {
                        closePanel()
                        val next = moviePlayable(item)
                        if (isAlreadyPlaying(next)) showVodBar() else play(next, 0L)
                    }
                    else -> openSeries(item)
                }
            }
            1 -> {
                drillSeason = pos
                drill = 2
                selPos = 0
                applyDrillUi()
                refreshList()
                listView.setSelection(0)
            }
            else -> {
                val s = drillSeries ?: return
                val season = s.seasons[drillSeason]
                if (pos in season.episodes.indices) {
                    closePanel()
                    val next = episodePlayable(s, drillSeason, pos)
                    if (isAlreadyPlaying(next)) showVodBar() else play(next, 0L)
                }
            }
        }
    }

    private fun openSeries(item: Item) {
        drillSeries = item
        if (item.seasons.size == 1) {
            drillSeason = 0
            drill = 2
        } else {
            drill = 1
        }
        selPos = 0
        applyDrillUi()
        refreshList()
        listView.setSelection(0)
    }

    private fun exitDrill() {
        val s = drillSeries
        drill = 0
        drillSeries = null
        applyDrillUi()
        refreshList()
        val idx = if (s != null) items().indexOf(s) else -1
        selPos = if (idx >= 0) idx else 0
        rowAdapter.notifyDataSetChanged()
        val target = selPos
        listView.post { listView.setSelection(target) }
    }

    private fun panelBack() {
        val s = drillSeries
        if (drill == 2 && s != null && s.seasons.size > 1) {
            drill = 1
            selPos = drillSeason
            applyDrillUi()
            refreshList()
            return
        }
        if (drill > 0) {
            exitDrill()
            return
        }
        if (cur != null) closePanel() else exitHint()
    }

    private fun exitHint() {
        val now = System.currentTimeMillis()
        if (now - lastBackAt < 2500) {
            finish()
        } else {
            lastBackAt = now
            showMessage(getString(R.string.exit_hint), 2500)
        }
    }

    // ---------------------------------------------------------------- mesajlar

    private fun showInfoText(text: String, keep: Boolean) {
        infoView.text = text
        infoView.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        if (!keep) handler.postDelayed(hideInfo, 4000)
    }

    private fun showMessage(text: String, autoHideMs: Long = 0) {
        msgView.text = text
        msgView.visibility = View.VISIBLE
        handler.removeCallbacks(hideMsg)
        if (autoHideMs > 0) handler.postDelayed(hideMsg, autoHideMs)
    }

    private fun hideMessageNow() {
        handler.removeCallbacks(hideMsg)
        msgView.visibility = View.GONE
    }

    @Suppress("DEPRECATION")
    private fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val ni = cm.activeNetworkInfo
        return ni != null && ni.isConnected
    }

    // ---------------------------------------------------------------- oynatılabilir öğeler

    private fun livePlayable(item: Item) = Playable(0, "c:" + item.title, item.title, item.sources, null)

    private fun moviePlayable(item: Item) = Playable(1, "m:" + item.title, item.title, item.sources, null)

    private fun episodePlayable(series: Item, s: Int, e: Int): Playable {
        val season = series.seasons[s]
        val ep = season.episodes[e]
        return Playable(
            2,
            "e:" + series.title + "|" + s + "|" + ep.title,
            series.title + " · " + season.name + " · " + ep.title,
            ep.sources,
            EpRef(series, s, e)
        )
    }

    private fun isAlreadyPlaying(p: Playable): Boolean {
        val c = cur ?: return false
        return (player != null || web != null) && !failed && c.key == p.key && c.sources == p.sources
    }

    private fun playLive(item: Item) {
        prefs.edit().putString(KEY_LIVE, item.title).apply()
        val next = livePlayable(item)
        if (!isAlreadyPlaying(next)) play(next, 0L)
        val n = lib().sections[0].indexOf(item) + 1
        showInfoText("$n   ${item.title}", false)
    }

    private fun currentLiveIndex(): Int {
        val c = cur
        val title = if (c != null && c.kind == 0) c.title else prefs.getString(KEY_LIVE, null)
        val i = lib().sections[0].indexOfFirst { it.title == title }
        return if (i >= 0) i else 0
    }

    private fun switchLive(delta: Int) {
        val list = lib().sections[0]
        if (list.isEmpty()) return
        val n = ((currentLiveIndex() + delta) % list.size + list.size) % list.size
        playLive(list[n])
    }

    // ---------------------------------------------------------------- numara tuşları

    private fun digitOf(code: Int): Int = when (code) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> code - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> code - KeyEvent.KEYCODE_NUMPAD_0
        else -> -1
    }

    private fun addDigit(d: Int) {
        handler.removeCallbacks(commitNumber)
        if (numberBuffer.length >= 3) numberBuffer = ""
        numberBuffer += d.toString()
        showInfoText(numberBuffer + "_", true)
        val n = numberBuffer.toInt()
        if (numberBuffer.length >= 3 || n * 10 > lib().sections[0].size) {
            commitNumberNow()
        } else {
            handler.postDelayed(commitNumber, 1800)
        }
    }

    private fun commitNumberNow() {
        handler.removeCallbacks(commitNumber)
        val n = numberBuffer.toIntOrNull()
        numberBuffer = ""
        val list = lib().sections[0]
        if (n != null && n in 1..list.size) {
            playLive(list[n - 1])
        } else {
            handler.removeCallbacks(hideInfo)
            infoView.visibility = View.GONE
            showMessage(getString(R.string.no_such_channel), 2000)
        }
    }

    // ---------------------------------------------------------------- oynatma ve kaynak yedekleme

    private fun splitHint(raw: String): Pair<String, String> {
        val s = raw.trim()
        return when {
            s.startsWith("hls:") -> Pair(s.substring(4).trim(), "hls")
            s.startsWith("video:") -> Pair(s.substring(6).trim(), "video")
            else -> Pair(s, "")
        }
    }

    private fun createPlayer(): ExoPlayer {
        val factory = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        val buffer = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15000, 30000, 2500, 5000)
            .build()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12000)
            .setReadTimeoutMs(12000)
        val media = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http))
        val p = ExoPlayer.Builder(this, factory)
            .setMediaSourceFactory(media)
            .setLoadControl(buffer)
            .build()
        p.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true
        )
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> spinner.visibility = View.VISIBLE
                    Player.STATE_READY -> {
                        spinner.visibility = View.GONE
                        handler.removeCallbacks(watchdog)
                        rememberWorkingSource()
                        handler.removeCallbacks(markStable)
                        handler.postDelayed(markStable, 15000)
                        if (statusShown) {
                            statusShown = false
                            hideMessageNow()
                        }
                    }
                    Player.STATE_ENDED -> {
                        spinner.visibility = View.GONE
                        onEnded()
                    }
                    else -> spinner.visibility = View.GONE
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val pl = player ?: return
                val c = cur ?: return
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    pl.seekToDefaultPosition()
                    pl.prepare()
                    return
                }
                if (c.kind != 0) {
                    val pos = pl.currentPosition
                    resumePos = if (pos > 3000L) pos else 0L
                }
                onSourceFailed()
            }
        })
        playerView.player = p
        player = p
        return p
    }

    private var web: android.webkit.WebView? = null

    private fun hideYoutube() {
        val w = web ?: return
        web = null
        root.removeView(w)
        w.destroy()
        playerView.visibility = View.VISIBLE
    }

    /** spec: "KanalKimligi|resmi canli yayin sayfasi". Guncel yayin kimligi sayfadan okunur. */
    private fun showYoutube(spec: String) {
        val channel = spec.substringBefore("|")
        val page = spec.substringAfter("|", "")
        val w = try {
            android.webkit.WebView(this)
        } catch (e: Exception) {
            showMessage(getString(R.string.unavailable))
            return
        }
        web = w
        w.setBackgroundColor(0xFF000000.toInt())
        w.isFocusable = false
        w.isFocusableInTouchMode = false
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.webChromeClient = android.webkit.WebChromeClient()
        w.webViewClient = android.webkit.WebViewClient()
        w.setOnTouchListener { _, _ -> true }
        // Eski kanalın donmuş karesi YouTube görüntüsünü örtmesin.
        playerView.visibility = View.GONE
        w.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        w.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        root.addView(w, 1, matchParent())
        Thread {
            val id = try {
                val c = java.net.URL(page).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 8000
                val html = c.inputStream.bufferedReader().use { it.readText() }
                Regex("youtube(?:-nocookie)?\\.com/embed/([A-Za-z0-9_-]{11})").find(html)?.groupValues?.get(1)
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (web === w) {
                    val path = if (id != null) "$id?" else "live_stream?channel=$channel&"
                    val src = "https://www.youtube.com/embed/${path}autoplay=1&controls=0&playsinline=1&rel=0"
                    val html = "<body style='margin:0;background:#000'><iframe src='$src' " +
                        "style='position:fixed;top:0;left:0;width:100%;height:100%;border:0' " +
                        "allow='autoplay; encrypted-media' " +
                        "referrerpolicy='strict-origin-when-cross-origin'></iframe></body>"
                    w.loadDataWithBaseURL("https://www.kozatv.com.tr/", html, "text/html", "utf-8", null)
                }
            }
        }.start()
    }

    private fun releasePlayer() {
        hideYoutube()
        playerView.player = null
        player?.release()
        player = null
        spinner.visibility = View.GONE
    }

    private fun play(p: Playable, resumeAt: Long) {
        cur = p
        failed = false
        handler.removeCallbacks(nextSource)
        handler.removeCallbacks(liveRetry)
        handler.removeCallbacks(watchdog)
        statusShown = false
        hideMessageNow()
        if (p.sources.isEmpty()) {
            statusShown = true
            showMessage(getString(R.string.unavailable))
            return
        }
        val start = prefs.getInt("src_" + p.key, 0).coerceIn(0, p.sources.size - 1)
        order = p.sources.drop(start) + p.sources.take(start)
        srcPos = 0
        resumePos = resumeAt
        if (p.kind == 0) hideVodBarNow()
        startSource()
        if (p.kind != 0 && !panelVisible()) showVodBar()
    }

    private fun startSource() {
        if (cur == null || order.isEmpty()) return
        try {
            val pair = splitHint(order[srcPos])
            val url = pair.first
            clearPending()
            hideYoutube()
            if (url.startsWith("youtube:")) {
                releasePlayer()
                handler.removeCallbacks(watchdog)
                showYoutube(url.removePrefix("youtube:"))
                return
            }
            val level = guard().getInt(levelKey(url), 0)
            if (level >= 2) {
                handler.post { onSourceFailed() }
                return
            }
            guard().edit().putString("pending", url).commit()
            pendingUrl = url
            val p = player ?: createPlayer()
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(
                    if (level == 0) Int.MAX_VALUE else 1280,
                    if (level == 0) Int.MAX_VALUE else 720
                )
                .build()
            val hint = pair.second
            val b = MediaItem.Builder().setUri(url)
            if (hint == "hls" || (hint.isEmpty() && url.lowercase().contains(".m3u8"))) {
                b.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            val start = resumePos
            resumePos = 0L
            p.setMediaItem(b.build(), start)
            p.prepare()
            p.playWhenReady = true
            spinner.visibility = View.VISIBLE
            handler.removeCallbacks(watchdog)
            handler.postDelayed(watchdog, 25000)
        } catch (e: Exception) {
            handler.post { onSourceFailed() }
        }
    }

    private fun onSourceFailed() {
        handler.removeCallbacks(watchdog)
        clearPending()
        val c = cur ?: return
        spinner.visibility = View.GONE
        if (srcPos + 1 < order.size) {
            srcPos++
            statusShown = true
            showMessage(getString(R.string.trying_source, srcPos + 1, order.size), 3000)
            handler.removeCallbacks(nextSource)
            handler.postDelayed(nextSource, 400)
        } else {
            failed = true
            handler.post { if (failed) releasePlayer() }
            statusShown = true
            showMessage(getString(if (isOnline()) R.string.unavailable else R.string.no_internet))
            if (c.kind == 0) {
                handler.removeCallbacks(liveRetry)
                handler.postDelayed(liveRetry, 20000)
            }
        }
    }

    private fun rememberWorkingSource() {
        val c = cur ?: return
        if (srcPos !in order.indices) return
        val idx = c.sources.indexOf(order[srcPos])
        val key = "src_" + c.key
        if (idx >= 0 && prefs.getInt(key, 0) != idx) prefs.edit().putInt(key, idx).apply()
    }

    private fun onEnded() {
        val c = cur ?: return
        if (c.kind == 0) return
        val ep = c.ep
        if (ep != null) {
            val s = ep.series
            var si = ep.season
            var ei = ep.episode + 1
            if (ei >= s.seasons[si].episodes.size) {
                si++
                ei = 0
            }
            if (si < s.seasons.size) {
                play(episodePlayable(s, si, ei), 0L)
                return
            }
        }
        secIdx = c.kind
        stopVod()
        openPanel()
    }

    private fun stopVod() {
        handler.removeCallbacks(nextSource)
        handler.removeCallbacks(watchdog)
        hideVodBarNow()
        clearPending()
        releasePlayer()
        cur = null
    }

    // ---------------------------------------------------------------- film / dizi çubuğu

    private fun fmt(ms: Long): String {
        val total = max(0L, ms / 1000)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun showVodBar() {
        val c = cur ?: return
        if (c.kind == 0 || panelVisible()) return
        updateVodBar()
        vodBar.visibility = View.VISIBLE
        handler.removeCallbacks(vodTick)
        handler.postDelayed(vodTick, 500)
        handler.removeCallbacks(hideVodBarRun)
        handler.postDelayed(hideVodBarRun, 5000)
    }

    private fun hideVodBarNow() {
        handler.removeCallbacks(hideVodBarRun)
        handler.removeCallbacks(vodTick)
        vodBar.visibility = View.GONE
    }

    private fun updateVodBar() {
        val p = player ?: return
        val c = cur ?: return
        val dur = p.duration
        val pos = p.currentPosition
        val durOk = dur != C.TIME_UNSET && dur > 0
        val m = if (durOk) max(1, (dur / 1000).toInt()) else 1
        if (seekBar.max != m) seekBar.max = m
        if (!userSeeking) seekBar.progress = min((pos / 1000).toInt(), seekBar.max)
        vodTime.text = fmt(pos) + " / " + (if (durOk) fmt(dur) else "--:--")
        vodTitle.text = (if (p.playWhenReady) "▶  " else "⏸  ") + c.title
    }

    private fun seekBy(delta: Long) {
        val p = player ?: return
        val dur = p.duration
        var t = p.currentPosition + delta
        if (dur != C.TIME_UNSET && dur > 0) t = min(t, dur - 1000)
        p.seekTo(max(0L, t))
        showVodBar()
    }

    private fun togglePause() {
        val p = player ?: return
        p.playWhenReady = !p.playWhenReady
        showVodBar()
    }

    // ---------------------------------------------------------------- tuş ve dokunma

    private fun stepFor(e: KeyEvent): Long = when {
        e.repeatCount > 8 -> 60_000L
        e.repeatCount > 3 -> 30_000L
        else -> 10_000L
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) {
            if (swallowed.remove(code)) return true
            return super.dispatchKeyEvent(event)
        }
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)

        val handled = when {
            confirmBox.visibility == View.VISIBLE -> handleConfirmKey(code, event)
            panelVisible() -> handlePanelKey(code, event)
            else -> handlePlayKey(code, event)
        }
        if (handled) {
            swallowed.add(code)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleConfirmKey(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                confirmSel = 1 - confirmSel
                styleConfirm()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (e.repeatCount == 0) confirmDone(confirmSel == 0)
                return true
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (e.repeatCount == 0) confirmDone(false)
                return true
            }
        }
        return false
    }

    private fun handlePanelKey(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (e.repeatCount == 0) panelBack()
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (e.repeatCount == 0 && cur != null) closePanel()
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                panelUp()
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                panelDown()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                panelLeftRight(-1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                panelLeftRight(1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (e.repeatCount == 0) panelOk()
                return true
            }
        }
        return false
    }

    private fun panelUp() {
        if (rows.isEmpty()) return
        if (selPos > 0) moveSel(-1) else moveSel(rows.size - 1)
    }

    private fun panelDown() {
        if (rows.isEmpty()) return
        if (selPos < rows.size - 1) moveSel(1) else moveSel(-(rows.size - 1))
    }

    private fun panelLeftRight(d: Int) {
        if (rows.isEmpty()) return
        val rowH = listView.getChildAt(0)?.height ?: return
        val page = max(1, listView.height / rowH)
        val current = selPos / page
        val last = (rows.size - 1) / page
        val next = (current + d + last + 1) % (last + 1)
        selPos = next * page
        rowAdapter.notifyDataSetChanged()
        listView.setSelectionFromTop(selPos, 0)
    }

    private fun panelOk() {
        if (drill == 0 && focusRow < 2) {
            if (rows.isNotEmpty()) setFocusRow(2)
            return
        }
        activate(selPos)
    }

    private fun handlePlayKey(code: Int, e: KeyEvent): Boolean {
        val c = cur
        val vod = c != null && c.kind != 0

        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            if (e.repeatCount == 0) {
                if (vod && c != null) {
                    secIdx = c.kind
                    stopVod()
                    openPanel()
                } else {
                    exitHint()
                }
            }
            return true
        }
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_GUIDE) {
            if (e.repeatCount == 0) openPanel()
            return true
        }
        if (c == null) {
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
                code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_DPAD_UP ||
                code == KeyEvent.KEYCODE_DPAD_DOWN
            ) {
                if (e.repeatCount == 0) openPanel()
                return true
            }
            return false
        }
        return if (vod) handleVodKey(code, e) else handleLiveKey(code, e)
    }

    private fun handleLiveKey(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                if (e.repeatCount == 0) switchLive(1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                if (e.repeatCount == 0) switchLive(-1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (e.repeatCount == 0) openPanel()
                return true
            }
        }
        val d = digitOf(code)
        if (d >= 0) {
            if (e.repeatCount == 0) addDigit(d)
            return true
        }
        return false
    }

    private fun handleVodKey(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (e.repeatCount == 0) togglePause()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                val p = player
                if (p != null) {
                    p.playWhenReady = true
                    showVodBar()
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                val p = player
                if (p != null) {
                    p.playWhenReady = false
                    showVodBar()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                seekBy(-stepFor(e))
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                seekBy(stepFor(e))
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                showVodBar()
                return true
            }
        }
        return false
    }

    private fun setupGestures() {
        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (confirmBox.visibility == View.VISIBLE) return false
                if (panelVisible()) {
                    if (e.x > panel.width && cur != null) closePanel()
                    return false
                }
                val c = cur
                if (c != null && c.kind != 0) {
                    if (vodBar.visibility == View.VISIBLE) {
                        if (e.y < vodBar.top) togglePause()
                    } else {
                        showVodBar()
                    }
                    return false
                }
                openPanel()
                return false
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null || panelVisible() || confirmBox.visibility == View.VISIBLE) return false
                val c = cur
                if (c != null && c.kind != 0) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                if (abs(dy) > unit * 15 && abs(dy) > abs(dx)) {
                    switchLive(if (dy < 0) 1 else -1)
                    return true
                }
                return false
            }
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        gestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    // ---------------------------------------------------------------- uygulama içi güncelleme

    @Suppress("DEPRECATION")
    private fun currentVersionCode(): Int = try {
        packageManager.getPackageInfo(packageName, 0).versionCode
    } catch (e: Exception) {
        Int.MAX_VALUE
    }

    private fun checkUpdate() {
        val repo = Config.updateRepo
        if (repo.isEmpty()) return
        Thread {
            try {
                val info = Updater.check(repo)
                if (info != null && info.code > currentVersionCode()) {
                    runOnUiThread {
                        if (!destroyed && started) {
                            showConfirm(getString(R.string.update_ask, info.code)) { startDownload(info) }
                        }
                    }
                }
            } catch (e: Exception) {
                // güncelleme kontrolü başarısız: sessizce geç
            }
        }.start()
    }

    private fun startDownload(info: Updater.Info) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            showMessage(getString(R.string.allow_install), 9000)
            try {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                )
            } catch (e: Exception) {
                // ayar ekranı açılamadı
            }
            return
        }
        val dir = getExternalFilesDir(null) ?: cacheDir
        val file = File(dir, "update.apk")
        showMessage(getString(R.string.downloading, 0))
        Thread {
            try {
                Net.download(info.url, file) { pct ->
                    runOnUiThread { if (!destroyed) showMessage(getString(R.string.downloading, pct)) }
                }
                runOnUiThread { if (!destroyed) installApk(file) }
            } catch (e: Exception) {
                runOnUiThread { if (!destroyed) showMessage(getString(R.string.download_failed), 5000) }
            }
        }.start()
    }

    private fun installApk(file: File) {
        try {
            val intent = Intent(Intent.ACTION_VIEW)
            val uri = if (Build.VERSION.SDK_INT >= 24) {
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            } else {
                Uri.fromFile(file)
            }
            intent.setDataAndType(uri, "application/vnd.android.package-archive")
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            hideMessageNow()
        } catch (e: Exception) {
            showMessage(getString(R.string.download_failed), 5000)
        }
    }
}
