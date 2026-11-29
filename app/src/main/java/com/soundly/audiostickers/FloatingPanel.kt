package com.soundly.audiostickers

import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.content.*
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.*
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.activity.ComponentActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlin.math.abs

private const val ALLOWED_APPS = "floating_allowed_apps"

private fun canReadForeground(context: Context): Boolean =
    context.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
    ) == AppOpsManager.MODE_ALLOWED

@Composable
internal fun FloatingSettings(activity: ComponentActivity) {
    val prefs = (activity.application as Soundly).preferences
    var size by remember { mutableFloatStateOf(prefs.getInt("bubble_size", 54).toFloat()) }
    var opacity by remember { mutableFloatStateOf(prefs.getFloat("bubble_opacity", 1f)) }
    var left by remember { mutableStateOf(prefs.getBoolean("bubble_left", false)) }
    var allowed by remember { mutableStateOf(prefs.getStringSet(ALLOWED_APPS, emptySet()).orEmpty().toSet()) }
    var picker by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var loadingApps by remember { mutableStateOf(false) }
    LaunchedEffect(picker) {
        if (picker && apps.isEmpty() && !loadingApps) {
            loadingApps = true
            apps = withContext(Dispatchers.IO) {
                val manager = activity.packageManager
                manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .filter { it.activityInfo.packageName != activity.packageName }
                    .distinctBy { it.activityInfo.packageName }
                    .map { it.activityInfo.packageName to it.loadLabel(manager).toString() }
                    .sortedBy { it.second.lowercase() }
            }
            loadingApps = false
        }
    }
    Text("Floating soundboard")
    TextButton({ picker = true }) { Text("Allowed apps (${allowed.size})") }
    if (picker) AlertDialog(onDismissRequest = { picker = false }, title = { Text("Show the bubble in") },
        text = {
            if (loadingApps) LinearProgressIndicator()
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(apps, key = { it.first }) { (id, label) ->
                    Row {
                        Checkbox(id in allowed, {
                            allowed = if (it) allowed + id else allowed - id
                            prefs.edit().putStringSet(ALLOWED_APPS, allowed).apply()
                        })
                        Text(label, Modifier.padding(top = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton({ picker = false }) { Text("Done") } })
    Text("Bubble size")
    Slider(size, { size = it; prefs.edit().putInt("bubble_size", it.toInt()).apply() }, valueRange = 44f..72f)
    Text("Bubble opacity")
    Slider(opacity, { opacity = it; prefs.edit().putFloat("bubble_opacity", it).apply() }, valueRange = 0.45f..1f)
    TextButton({
        left = !left
        prefs.edit().putBoolean("bubble_left", left).apply()
    }) { Text(if (left) "Position: left edge" else "Position: right edge") }
    Button({
        if (!Settings.canDrawOverlays(activity)) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
        } else if (!canReadForeground(activity)) {
            activity.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        } else if (allowed.isEmpty()) {
            picker = true
        } else {
            runCatching { activity.startForegroundService(Intent(activity, FloatingPanel::class.java)) }.onFailure {
                Toast.makeText(activity, "Open Soundly and try again.", Toast.LENGTH_SHORT).show()
            }
        }
    }) { Text("Enable floating panel") }
    TextButton({ activity.stopService(Intent(activity, FloatingPanel::class.java)) }) { Text("Disable floating panel") }
}

class SoundboardTile : TileService() {
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java)
            .setAction("com.soundly.audiostickers.BOARD").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

class FloatingPanel : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as Soundly
    private val prefs get() = app.preferences
    private val window by lazy { getSystemService(WindowManager::class.java) }
    private var bubble: View? = null
    private var panel: View? = null
    private var grid: LinearLayout? = null
    private var tabs: LinearLayout? = null
    private var sounds = emptyList<Sound>()
    private var packs = emptyList<StickerPack>()
    private var members = emptyList<PackSound>()
    private var filter = "Recent"
    private var query = ""
    private var foregroundApp: String? = null
    private var eventCursor = System.currentTimeMillis() - 86_400_000L
    private var resumedApp: String? = null
    private var resumedClass: String? = null
    private val previewTiles = mutableMapOf<String, TilePreview>()
    private data class TilePreview(val waveform: OverlayWave, val status: TextView, val duration: Long)
    private val purple = Color.rgb(200, 177, 255)
    private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in setOf("bubble_size", "bubble_opacity", "bubble_left") && panel == null && bubble != null) {
            detach(bubble)
            bubble = null
            showBubble()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop" || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("floating_soundly", "Floating Soundly", NotificationManager.IMPORTANCE_LOW))
        val disable = PendingIntent.getService(this, 0, Intent(this, FloatingPanel::class.java).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "floating_soundly")
            .setSmallIcon(R.drawable.wave).setContentTitle("Floating Soundly").setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Disable", disable).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(807, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(807, notification)
        refreshAppVisibility()
        return START_NOT_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        prefs.registerOnSharedPreferenceChangeListener(listener)
        scope.launch {
            combine(app.player.state, app.player.position) { state, position -> state to position }.collect { (state, position) ->
                previewTiles.forEach { (id, tile) ->
                    val playing = state.id == id && state.active
                    tile.waveform.update(playing, if (state.id == id)
                        position.toFloat() / tile.duration.coerceAtLeast(1) else 0f)
                    val label = if (playing) "Ⅱ  " + timeLabel(position) else "▶  " + timeLabel(tile.duration)
                    if (tile.status.text.toString() != label) tile.status.text = label
                }
            }
        }
        val dao = app.repository.dao
        scope.launch {
            combine(dao.watch(), dao.packs(), dao.memberships()) { sounds, packs, links -> Triple(sounds, packs, links) }
                .collect { data ->
                    sounds = data.first.filter { it.file != null }
                    packs = data.second.sortedByDescending { it.quick }
                    members = data.third
                    renderTabs()
                    renderGrid()
                }
        }
        scope.launch {
            while (isActive) {
                delay(400)
                if (!Settings.canDrawOverlays(this@FloatingPanel)) stopSelf()
                else refreshAppVisibility()
            }
        }
    }

    private fun refreshAppVisibility() {
        val now = System.currentTimeMillis()
        val power = getSystemService(PowerManager::class.java)
        val keyguard = getSystemService(KeyguardManager::class.java)
        val hasAccess = canReadForeground(this)
        if (hasAccess) {
            val history = getSystemService(UsageStatsManager::class.java).queryEvents(minOf(eventCursor, now), now)
            val event = UsageEvents.Event()
            while (history?.hasNextEvent() == true) {
                history.getNextEvent(event)
                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        resumedApp = event.packageName
                        resumedClass = event.className
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED ->
                        if (resumedApp == event.packageName && resumedClass == event.className) resumedApp = null
                }
            }
            eventCursor = now
        } else {
            resumedApp = null
            eventCursor = now - 86_400_000L
        }
        val allowed = prefs.getStringSet(ALLOWED_APPS, emptySet()).orEmpty()
        val next = resumedApp?.takeIf { it in allowed && power.isInteractive && !keyguard.isKeyguardLocked }
        if (next != foregroundApp) {
            detach(panel); panel = null
            detach(bubble); bubble = null
            grid = null; tabs = null; previewTiles.clear()
            foregroundApp = next
        }
        if (next != null && panel == null && bubble == null) showBubble()
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    @Suppress("DEPRECATION")
    private fun bounds() = if (Build.VERSION.SDK_INT >= 30) {
        val metrics = window.currentWindowMetrics
        val system = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        (metrics.bounds.width() - system.left - system.right).coerceAtLeast(1) to
            (metrics.bounds.height() - system.top - system.bottom).coerceAtLeast(1)
    } else resources.displayMetrics.run { widthPixels to heightPixels }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun params(width: Int, height: Int, flags: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT)
    private fun detach(view: View?) { if (view != null) runCatching { window.removeViewImmediate(view) } }

    private fun showBubble() {
        if (foregroundApp == null) return
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        val diameter = dp(prefs.getInt("bubble_size", 54))
        val (width, height) = bounds()
        val maxX = (width - diameter).coerceAtLeast(0)
        val maxY = (height - diameter).coerceAtLeast(0)
        val layout = params(diameter, diameter, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = if (prefs.getBoolean("bubble_left", false)) 0 else maxX
            y = (maxY * prefs.getFloat("bubble_y", .62f)).toInt().coerceIn(0, maxY)
        }
        val view = ImageView(this).apply {
            contentDescription = "Open Soundly soundboard"
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                Color.rgb(164, 118, 255), Color.rgb(103, 59, 207), Color.rgb(57, 31, 128)
            )).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1).coerceAtLeast(1), Color.argb(150, 233, 220, 255))
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setImageResource(R.drawable.wave)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
            alpha = prefs.getFloat("bubble_opacity", 1f)
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); expand() }
        }
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layout.x; initialY = layout.y
                    touchX = event.rawX; touchY = event.rawY; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        layout.x = (initialX + dx.toInt()).coerceIn(0, maxX)
                        layout.y = (initialY + dy.toInt()).coerceIn(0, maxY)
                        window.updateViewLayout(view, layout)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) view.performClick()
                    else {
                        val left = layout.x <= maxX / 2
                        layout.x = if (left) 0 else maxX
                        window.updateViewLayout(view, layout)
                        prefs.edit().putBoolean("bubble_left", left)
                            .putFloat("bubble_y", layout.y.toFloat() / maxY.coerceAtLeast(1)).apply()
                    }
                }
            }
            true
        }
        runCatching { window.addView(view, layout) }.onSuccess { bubble = view }.onFailure { stopSelf() }
    }

    private fun expand() {
        detach(bubble)
        bubble = null
        val (_, height) = bounds()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(12))
            background = glass(30, intArrayOf(0xF5291E3B.toInt(), 0xFC171421.toInt(), 0xFC13121A.toInt()), 0x605E4876)
            isFocusableInTouchMode = true
        }
        root.addView(dragHeader(root))
        val search = EditText(this).apply {
            hint = "Search your sounds"
            contentDescription = "Search your sounds"
            textSize = 15f
            setTextColor(Color.WHITE)
            setHintTextColor(0xFFC0B7CC.toInt())
            setSingleLine(true)
            setText(query)
            background = glass(16, intArrayOf(0x44A78BCD, 0x228976A5), 0x52756091)
            setPadding(dp(15), 0, dp(15), 0)
            doAfterTextChanged { query = it.toString(); renderGrid() }
        }
        root.addView(search, LinearLayout.LayoutParams(-1, dp(46)).apply { bottomMargin = dp(9) })
        root.addView(TextView(this).apply {
            text = "Tap to preview  ·  Double-tap to share"
            textSize = 12f
            setTextColor(0xFFC2B8CE.toInt())
            setPadding(dp(4), 0, dp(4), dp(7))
        })
        tabs = LinearLayout(this)
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(grid) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val layout = params(-1, (height * .72f).toInt(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE).apply {
            gravity = Gravity.BOTTOM
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        }
        search.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN && layout.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0) {
                layout.flags = layout.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                window.updateViewLayout(root, layout)
            }
            false
        }
        runCatching { window.addView(root, layout) }.onSuccess {
            panel = root
            root.alpha = .86f
            root.translationY = dp(36).toFloat()
            root.animate().alpha(1f).translationY(0f).setDuration(230)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            renderTabs()
            renderGrid()
        }.onFailure { stopSelf() }
    }

    private fun dragHeader(sheet: View): LinearLayout {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            contentDescription = "Collapse soundboard"
            setOnClickListener { collapse(animated = true) }
            addView(View(this@FloatingPanel).apply {
                background = rounded(Color.rgb(138, 116, 178), 4)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                topMargin = dp(7)
                bottomMargin = dp(7)
            })
            addView(TextView(this@FloatingPanel).apply {
                text = "Soundly"
                textSize = 23f
                letterSpacing = -.035f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-1, dp(36)))
        }
        var startY = 0f
        var dragged = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        header.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheet.animate().cancel()
                    startY = event.rawY - sheet.translationY
                    dragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val delta = event.rawY - startY
                    if (abs(delta) > slop) dragged = true
                    if (dragged) sheet.translationY = delta.coerceIn(0f, sheet.height.toFloat())
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) view.performClick()
                    else if (sheet.translationY >= minOf(dp(104), sheet.height / 3)) collapse(animated = true)
                    else settlePanel(sheet)
                }
                MotionEvent.ACTION_CANCEL -> settlePanel(sheet)
            }
            true
        }
        return header
    }

    private fun settlePanel(sheet: View) {
        sheet.animate().translationY(0f).alpha(1f).setDuration(185)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    private fun renderTabs() {
        val row = tabs ?: return
        row.removeAllViews()
        val options = listOf("Recent" to "Recent", "Favourites" to "Favourites") +
            packs.map { it.id to "${it.emoji} ${it.name}" }
        for ((key, label) in options) {
            val selected = filter == key
            row.addView(TextView(this).apply {
                text = label
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                isSelected = selected
                setTextColor(if (selected) 0xFF251838.toInt() else 0xFFE4D9F0.toInt())
                setPadding(dp(15), 0, dp(15), 0)
                background = if (selected) glass(20, intArrayOf(0xFFE5CCFF.toInt(), 0xFFB894F3.toInt()), 0x55FFFFFF)
                    else glass(20, intArrayOf(0x334C3A63, 0x223E3253), 0x4C8673A0)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    filter = key
                    renderTabs()
                    renderGrid()
                }
            }, LinearLayout.LayoutParams(-2, dp(42)).apply { marginEnd = dp(8) })
        }
    }

    private fun glass(radius: Int, colors: IntArray, rim: Int) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1).coerceAtLeast(1), rim)
        }

    private fun renderGrid() {
        val root = grid ?: return
        root.removeAllViews()
        previewTiles.clear()
        val list = if (query.isNotBlank()) sounds.filter { it.name.contains(query.trim(), true) }
        else when (filter) {
            "Recent" -> sounds.sortedByDescending { maxOf(it.played, it.shared, it.created) }
            "Favourites" -> sounds.filter { it.favourite }
            else -> members.filter { it.packId == filter }.mapNotNull { link -> sounds.find { it.id == link.soundId } }
        }
        if (list.isEmpty()) root.addView(TextView(this).apply {
            text = if (query.isBlank()) "No sounds in this view" else "No sounds match your search"
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, dp(22))
        })
        val columns = if (bounds().first > dp(580)) 3 else 2
        for (group in list.chunked(columns)) {
            val row = LinearLayout(this)
            for (sound in group) row.addView(clipTile(sound), LinearLayout.LayoutParams(0, dp(115), 1f).apply {
                setMargins(dp(4), 0, dp(4), dp(8))
            })
            repeat(columns - group.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply {
                setMargins(dp(4), 0, dp(4), 0)
            }) }
            root.addView(row)
        }
    }

    private fun clipTile(sound: Sound): LinearLayout {
        val accents = intArrayOf(0xFFCCAAFF.toInt(), 0xFF98DDEB.toInt(), 0xFFF2ADD5.toInt(), 0xFFBBD1FF.toInt())
        val accent = accents[(sound.id.hashCode() and Int.MAX_VALUE) % accents.size]
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = glass(19, intArrayOf((accent and 0x00FFFFFF) or 0x36000000, 0xEE211B2C.toInt()), 0x597B6495)
            foreground = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x35FFFFFF), null, rounded(Color.WHITE, 19)
            )
            contentDescription = "${sound.name}, ${timeLabel(sound.duration)}"
            isFocusable = true
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply {
            text = sound.emoji
            textSize = 17f
            gravity = Gravity.CENTER
            background = rounded(0x354D3A67, 10)
        }, LinearLayout.LayoutParams(dp(31), dp(31)))
        val state = app.player.state.value
        val position = app.player.position.value
        val playing = state.id == sound.id && state.active
        val status = TextView(this).apply {
            text = if (playing) "Ⅱ  " + timeLabel(position) else "▶  " + timeLabel(sound.duration)
            textSize = 11f
            setTextColor(accent)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        top.addView(status, LinearLayout.LayoutParams(0, -1, 1f))
        tile.addView(top)
        tile.addView(TextView(this).apply {
            text = sound.name
            textSize = 13f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFFFAF7FF.toInt())
            gravity = Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        val wave = OverlayWave(this, sound.levels(), accent)
        wave.update(playing, if (state.id == sound.id) position.toFloat() / sound.duration.coerceAtLeast(1) else 0f)
        tile.addView(wave, LinearLayout.LayoutParams(-1, dp(17)))
        previewTiles[sound.id] = TilePreview(wave, status, sound.duration)
        tile.setOnClickListener {
            app.repository.file(sound)?.let {
                if (app.player.toggle(sound.id, it))
                    scope.launch { app.repository.dao.played(sound.id, System.currentTimeMillis()) }
            }
        }
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent) = true
            override fun onSingleTapConfirmed(event: MotionEvent): Boolean = tile.isAttachedToWindow && tile.performClick()
            override fun onDoubleTap(event: MotionEvent): Boolean {
                if (!tile.isAttachedToWindow) return false
                tile.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                handOff(sound)
                return true
            }
        })
        tile.setOnTouchListener { _, event -> gestures.onTouchEvent(event); true }
        androidx.core.view.ViewCompat.addAccessibilityAction(tile, "Share with WhatsApp") { _, _ ->
            handOff(sound); true
        }
        return tile
    }

    private fun handOff(sound: Sound) {
        val previous = foregroundApp ?: return
        refreshAppVisibility()
        if (foregroundApp != previous) return
        val packages = whatsAppPackages()
        val target = previous.takeIf { it in packages } ?: packages.firstOrNull {
            packageManager.getLaunchIntentForPackage(it) != null
        }
        val file = app.repository.file(sound)
        if (file == null) {
            Toast.makeText(this, "Audio file is missing.", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            shareAudio(this, file, sound.mime, target)
            scope.launch { app.repository.dao.shared(sound.id, System.currentTimeMillis()) }
            collapse()
        }.onFailure { Toast.makeText(this, "Could not open audio sharing.", Toast.LENGTH_SHORT).show() }
    }

    private fun collapse(animated: Boolean = false) {
        val current = panel ?: return
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .hideSoftInputFromWindow(current.windowToken, 0)
        current.animate().cancel()
        if (animated) {
            current.animate().translationY(current.height.toFloat()).alpha(.3f).setDuration(205)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction { finishCollapse(current, true) }.start()
        } else finishCollapse(current, false)
    }

    private fun finishCollapse(current: View, animated: Boolean) {
        if (panel !== current) return
        detach(current)
        panel = null
        grid = null
        tabs = null
        previewTiles.clear()
        showBubble()
        if (animated) bubble?.let { icon ->
            val opacity = icon.alpha
            icon.alpha = 0f
            icon.scaleX = .74f
            icon.scaleY = .74f
            icon.animate().alpha(opacity).scaleX(1f).scaleY(1f).setDuration(180)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (panel != null) {
            detach(panel)
            panel = null
            expand()
        } else {
            detach(bubble)
            bubble = null
            showBubble()
        }
    }

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        detach(panel)
        detach(bubble)
        app.player.pause()
        scope.cancel()
        super.onDestroy()
    }
}



private class OverlayWave(context: Context, values: List<Float>, private val accent: Int) : View(context) {
    private val levels = if (values.size <= 24) values else values.chunked((values.size + 23) / 24)
        .map { samples -> samples.maxOrNull() ?: 0f }
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = android.graphics.Paint.Cap.ROUND
    }
    private var progress = 0f
    private var active = false

    fun update(playing: Boolean, position: Float) {
        val fraction = position.coerceIn(0f, 1f)
        if (progress == fraction && active == playing) return
        progress = fraction
        active = playing
        invalidate()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        if (levels.isEmpty()) return
        val step = width.toFloat() / levels.size
        paint.strokeWidth = (step * .46f).coerceAtLeast(1f)
        levels.forEachIndexed { index, level ->
            val x = (index + .5f) * step
            val amplitude = height * (.12f + .74f * level.coerceIn(0f, 1f)) / 2
            paint.color = accent
            paint.alpha = if ((index + .5f) / levels.size <= progress) 255 else if (active) 100 else 160
            canvas.drawLine(x, height / 2f - amplitude, x, height / 2f + amplitude, paint)
        }
    }
}
