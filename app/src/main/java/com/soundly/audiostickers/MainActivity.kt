package com.soundly.audiostickers

import android.content.*
import android.net.Uri
import android.os.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import kotlin.math.*

class ImportNotificationActivity : MainActivity()

open class MainActivity : ComponentActivity() {
    private val app get() = application as Verya
    private val lib get() = app.repository
    private val prefs get() = app.preferences
    private var page by mutableStateOf("Home")
    private var link by mutableStateOf<String?>(null)
    private var source: String? = null
    private data class EditorSource(val source: File, val details: Sound)
    private var draft by mutableStateOf<EditorSource?>(null)
    private var busy by mutableStateOf("")
    private var progress by mutableFloatStateOf(0f)
    private var message by mutableStateOf("")
    private var diagnostics by mutableStateOf("")
    private var lastShare by mutableStateOf("None")
    private var ready by mutableStateOf(false)
    private var dark by mutableStateOf(true)
    
    private var job: Job? = null
    private val queue = ArrayDeque<Pair<Uri, String?>>()
    private val maxQueuedImports = 20
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { queue.add(uri to source); next() }
        source = null
    }
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        if (it != null) work("Exporting backup") { Backup(app).export(it); message = "Backup exported" }
    }
    private val restore = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) work("Restoring backup") {
            Backup(app).restore(it)
            dark = prefs.getBoolean("dark", true)
            message = "Backup restored"
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        dark = prefs.getBoolean("dark", true)

        if (savedInstanceState == null) receive(intent)
        lifecycleScope.launch {
            try { lib.initialize() } catch (e: Exception) { message = friendlyError(e) }
            ready = true
            next()
        }
        setContent {
            SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MaterialTheme(colorScheme = if (dark) VeryaDarkColors else VeryaLightColors) {
                Content()
            }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receive(intent); next() }
    override fun onStop() { app.player.pause(); super.onStop() }
    private var activePack by mutableStateOf<String?>(null)
    private fun receive(intent: Intent) {
        if (intent.action == "com.soundly.PACKS") { activePack = intent.getStringExtra("pack"); page = "Packs"; return }
        when (intent.action) {
            RETRY_ACTION -> if (this is ImportNotificationActivity) {
                intent.getStringExtra("reel")?.let(::canonicalReel)?.let(::startReel)
            }
            IMPORT_ACTION -> {
                if (this !is ImportNotificationActivity) return
                page = "Library"
                val id = intent.getStringExtra("sound")
                if (id != null) lifecycleScope.launch {
                    val sound = lib.dao.find(id) ?: return@launch
                    when (intent.getStringExtra("mode")) {
                        "play" -> play(sound)
                        "share" -> share(sound, true)
                    }
                }
            }
            "com.soundly.audiostickers.BOARD" -> page = "Soundboard"
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val payload = runCatching { incoming(intent) }.getOrElse { Incoming(null, emptyList(), true) }
                lastShare = "${intent.action?.substringAfterLast('.')} · text ${payload.link != null} · media ${payload.media.isNotEmpty()}"
                if (payload.invalid) message = "Some shared content was invalid. Select the file again."
                if (payload.media.isNotEmpty()) {
                    val available = maxQueuedImports - queue.size
                    queue.addAll(payload.media.take(available).map { it to payload.link })
                    if (payload.media.size > available) message = "The import queue is full. Share the remaining files after it clears."
                }
                else payload.link?.let { url ->
                    val reel = canonicalReel(url)
                    if (reel != null) startReel(reel)
                    else message = if (runCatching { sourceName(url) }.getOrNull() == "Instagram") {
                        "Couldn't recognize that Reel link. Open the Reel itself and share it to Verya again."
                    } else {
                        "Verya can import Instagram Reel links or video files."
                    }
                }
            }
        }
    }
    private fun startReel(url: String) {
        queueReel(this, url)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        android.widget.Toast.makeText(this, "Adding audio to your library...", android.widget.Toast.LENGTH_SHORT).show()
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) finish()
    }

    private fun work(label: String, block: suspend () -> Unit) {
        if (busy.isNotEmpty()) return
        busy = label
        progress = 0f
        job = lifecycleScope.launch {
            try { block() } catch (e: CancellationException) { message = "Processing cancelled"; throw e }
            catch (e: Exception) { diagnostics = friendlyError(e); message = diagnostics }
            finally { busy = ""; next() }
        }
    }
    private fun next() {
        if (!ready || busy.isNotEmpty() || draft != null || queue.isEmpty()) return
        val (uri, url) = queue.removeFirst()
        work("Extracting and saving audio") {
            val imported = lib.import(uri, url)
            try {
                val saved = lib.save(imported.pcm, Edit(0, imported.pcm.duration), imported.details,
                    prefs.getInt("quality", 128).coerceIn(64, 192) * 1000, { progress = it }, imported.source)
                link = null
                page = "Library"
                message = "Saved ${saved.name}"
            } finally {
                imported.pcm.file.delete()
                imported.source.delete()
            }
        }
    }
    private fun closeDraft() {
        app.player.release()
        draft = null
        page = "Library"
        next()
    }
    private fun pinSound(sound: Sound) {
        val manager = getSystemService(android.content.pm.ShortcutManager::class.java)
        if (!manager.isRequestPinShortcutSupported) { message = "This launcher does not support pinned shortcuts."; return }
        val launch = Intent(this, MainActivity::class.java).setAction(IMPORT_ACTION)
            .putExtra("mode", "play").putExtra("sound", sound.id)
        val shortcut = android.content.pm.ShortcutInfo.Builder(this, "sound-${sound.id}")
            .setShortLabel(sound.name.take(40)).setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.wave))
            .setIntent(launch).build()
        manager.requestPinShortcut(shortcut, null)
    }

    private fun play(sound: Sound) {
        val file = lib.file(sound) ?: run { message = "The saved audio file is missing."; return }
        if (app.player.toggle(sound.id, file)) lifecycleScope.launch { lib.dao.played(sound.id, System.currentTimeMillis()) }
    }
    private fun share(sound: Sound, whatsapp: Boolean) {
        val file = lib.file(sound) ?: run { message = "The saved audio file is missing."; return }
        val packages = if (whatsapp) whatsAppPackages().filter {
            runCatching { packageManager.getPackageInfo(it, 0) }.isSuccess
        } else emptyList()
        fun launch(target: String?) {
            runCatching { shareAudio(this, file, sound.mime, target) }.onSuccess {
                lifecycleScope.launch { lib.dao.shared(sound.id, System.currentTimeMillis()) }
            }.onFailure { message = friendlyError(it) }
        }
        if (packages.size == 2) android.app.AlertDialog.Builder(this).setTitle("Share audio")
            .setItems(arrayOf("WhatsApp", "WhatsApp Business")) { _, i -> launch(packages[i]) }.show()
        else launch(packages.firstOrNull())
    }

    @Composable private fun Content() {
        val libraryFlow = remember { lib.dao.watch() }
        val categoryFlow = remember { lib.dao.categories() }
        val sounds by libraryFlow.collectAsState(emptyList())
        val categories by categoryFlow.collectAsState(emptyList())
        val snackbar = remember { SnackbarHostState() }
        val main = listOf("Home", "Library", "Packs", "Settings")
        LaunchedEffect(message) { if (message.isNotEmpty()) { snackbar.showSnackbar(message); message = "" } }
        DisposableEffect(Unit) {
            app.player.failure = { message = "Playback failed. Try importing the source again." }
            onDispose { app.player.failure = null }
        }
        BackHandler(page != "Home") { if (busy.isNotEmpty()) job?.cancel() else if (draft != null) closeDraft() else page = "Home" }
        Scaffold(containerColor = MaterialTheme.colorScheme.background, snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
            if (page in main) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 0.dp) {
                main.zip(listOf("⌂", "≋", "◈", "⚙")).forEach { (name, icon) ->
                    NavigationBarItem(page == name, { page = name }, { Text(icon, fontSize = 23.sp) }, label = { Text(name, maxLines = 1) })
                }
            }
        }) { inset ->
            val colors = MaterialTheme.colorScheme
            Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                colors.primaryContainer.copy(alpha = .24f), colors.background, colors.background
            ))).padding(inset).padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 15.dp, bottom = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                    if (page !in main) TextButton({ if (draft != null) closeDraft() else page = "Home" }) { Text("‹ Back") }
                    if (page == "Home") Surface(shape = RoundedCornerShape(15.dp), color = colors.primaryContainer,
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = .28f))) {
                        Icon(painterResource(R.drawable.wave), null, Modifier.size(44.dp).padding(9.dp),
                            tint = colors.onPrimaryContainer)
                    }
                    Text(if (page == "Home") stringResource(R.string.app_name) else page, Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineMedium.copy(letterSpacing = (-1).sp),
                        fontWeight = FontWeight.ExtraBold)
                }
                val names = categories.map { it.name }.ifEmpty { listOf("Custom") }
                if (!ready) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(painterResource(R.drawable.wave), stringResource(R.string.app_name), Modifier.size(100.dp))
                        Text("Say it with sound.")
                        CircularProgressIndicator(Modifier.padding(20.dp))
                    }
                } else when (page) {
                    "Editor" -> draft?.let { Editor(it, names) }
                    "Packs" -> PackScreen(lib, activePack, sounds, { play(it) }, { share(it, true) }) { work("Updating pack", it) }
                    "Settings" -> Settings(sounds.sumOf { it.bytes })
                    "Categories" -> Categories(names, sounds)
                    "Diagnostics" -> Diagnostics()
                    else -> Collection(sounds, names)
                }
            }
        }
        link?.let { url ->
            AlertDialog({ link = null }, title = { Text(if (sourceName(url) == "Instagram") "Instagram shared a link" else "A link was shared") },
                text = { Text("If the Reel has a Download option, save the video in Instagram and select it here. Verya will save its audio automatically.") },
                confirmButton = { Button({ link = null; source = url; picker.launch(arrayOf("video/*")) }) {
                    Text("Choose video")
                } }, dismissButton = { TextButton({ link = null }) { Text("Close") } })
        }
        if (busy.isNotEmpty()) AlertDialog({}, title = { Text(busy) }, text = {
            if (progress > 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }, confirmButton = { TextButton({ job?.cancel() }) { Text("Cancel") } })
    }

    @Composable private fun Collection(sounds: List<Sound>, categories: List<String>) {
        var query by remember(page) { mutableStateOf("") }
        var category by remember(page) { mutableStateOf("All categories") }
        var sort by remember { mutableStateOf("Newest") }
        var grid by remember(page) { mutableStateOf(page == "Soundboard") }
        var selection by remember { mutableStateOf<Set<String>?>(null) }
        var addPack by remember { mutableStateOf<Set<String>?>(null) }
        val packs by lib.dao.packs().collectAsState(emptyList())
        var remove by remember { mutableStateOf<List<Sound>?>(null) }
        var move by remember { mutableStateOf<List<Sound>?>(null) }
        var rename by remember { mutableStateOf<Sound?>(null) }
        val currentPage = page
        val searchText = query
        val selectedCategory = category
        val selectedSort = sort
        val filtered by produceState(emptyList<Sound>(), sounds, currentPage, searchText, selectedCategory, selectedSort) {
            value = withContext(Dispatchers.Default) {
                val list = sounds.filter {
                    ensureActive()
                    matchesSound(searchText, it.name, it.emoji, it.category, it.tags) &&
                        (selectedCategory == "All categories" || selectedCategory == it.category) && when (currentPage) {
                            "Favourites" -> it.favourite
                            "Recently played" -> it.played > 0
                            "Recently shared" -> it.shared > 0
                            "Soundboard" -> it.file != null && (it.favourite || it.shared > 0 || searchText.isNotBlank())
                            else -> true
                        }
                }
                when {
                    currentPage == "Recently played" || selectedSort == "Last played" -> list.sortedByDescending { it.played }
                    currentPage == "Recently shared" -> list.sortedByDescending { it.shared }
                    currentPage == "Soundboard" -> list.sortedWith(compareByDescending<Sound> { it.favourite }.thenByDescending { it.shared })
                    selectedSort == "Name" -> list.sortedBy { it.name.lowercase() }
                    selectedSort == "Shortest" -> list.sortedBy { it.duration }
                    else -> list
                }
            }
        }
        val rows = remember(filtered, grid) { filtered.chunked(if (grid) 2 else 1) }
        val recentSections = remember(sounds) {
            listOf(
                "Favourites" to sounds.asSequence().filter { it.favourite }.take(3).toList(),
                "Recently used" to sounds.filter { it.played > 0 || it.shared > 0 }
                    .sortedByDescending { max(it.played, it.shared) }.take(3)
            )
        }
        val colors = MaterialTheme.colorScheme
        if (page != "Home") OutlinedTextField(query, { query = it }, placeholder = { Text("Search your sounds") },
            leadingIcon = { Text("⌕", color = colors.primary, fontSize = 24.sp) }, singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surface.copy(alpha = .66f),
                focusedContainerColor = colors.surface, unfocusedBorderColor = colors.outlineVariant),
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
            if (page in listOf("Home", "Library")) {
                if (page == "Home") item {
                    Surface(shape = RoundedCornerShape(27.dp), color = Color.Transparent,
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = .25f))) {
                        Box(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(
                            colors.primaryContainer, colors.surfaceContainerHigh, colors.surface
                        )))) {
                            Icon(painterResource(R.drawable.wave), null,
                                Modifier.align(Alignment.CenterEnd).size(126.dp).padding(14.dp),
                                tint = colors.primary.copy(alpha = .21f))
                            Column(Modifier.fillMaxWidth(.82f).padding(horizontal = 21.dp, vertical = 20.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Make a sound clip", style = MaterialTheme.typography.headlineMedium
                                    .copy(letterSpacing = (-.8).sp), fontWeight = FontWeight.ExtraBold)
                                Text("Share an Instagram Reel to Verya or choose an audio or video file.", color = colors.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium)
                                Button({ picker.launch(arrayOf("video/*", "audio/*")) }) { Text("Choose a file") }
                            }
                        }
                    }
                    OutlinedTextField(query, { query = it }, placeholder = { Text("Search your sounds") },
                        leadingIcon = { Text("⌕", color = colors.primary, fontSize = 24.sp) }, singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surface.copy(alpha = .66f),
                            focusedContainerColor = colors.surface, unfocusedBorderColor = colors.outlineVariant),
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp), shape = RoundedCornerShape(18.dp))
                }
                item {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Favourites", "Recently played", "Recently shared", "Categories").forEach { name ->
                            AssistChip({ page = name }, { Text(name) })
                        }
                    }
                }
                if (query.isBlank()) for ((name, items) in recentSections) if (items.isNotEmpty()) item {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        items.forEach { sound -> AssistChip({ play(sound) }, { Text("${sound.emoji} ${sound.name}") }) }
                    }
                }
            }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Choice(category, listOf("All categories") + categories) { category = it }
                    Choice(sort, listOf("Newest", "Name", "Shortest", "Last played")) { sort = it }
                    TextButton({ grid = !grid }) { Text(if (grid) "List" else "Grid") }
                    TextButton({ selection = if (selection == null) emptySet() else null }) { Text(if (selection == null) "Select" else "Done") }
                }
                selection?.let { selected ->
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ selection = filtered.filter { it.file != null }.map { it.id }.toSet() }) { Text("Select all") }
                        TextButton({ selection = emptySet() }) { Text("Deselect all") }
                    }
                    Text("${selected.size} selected")
                }
                selection?.takeIf { it.isNotEmpty() }?.let { selected ->
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ addPack = selected }) { Text("Add to pack") }
                        TextButton({ work("Updating favourites") { lib.dao.favouriteAll(selected.toList()) } }) { Text("Favourite") }
                        TextButton({ move = sounds.filter { it.id in selected } }) { Text("Move") }
                        TextButton({ remove = sounds.filter { it.id in selected } }) { Text("Delete ${selected.size}") }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (page == "Home" || page == "Library") "Your sounds" else "Sounds",
                        Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("${filtered.size}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                }
            }
            if (filtered.isEmpty()) item {
                Text(if (page == "Soundboard") "Favourite or share a sound to keep it here." else "No sounds match this view.")
            }
            items(rows, key = { it.first().id }) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    row.forEach { sound ->
                        SoundCard(sound, Modifier.weight(1f), grid, selection?.contains(sound.id),
                            select = {
                                val current = selection.orEmpty()
                                selection = if (sound.id in current) current - sound.id else current + sound.id
                            }, action = { action ->
                                when (action) {
                                    "Rename" -> rename = sound
                                    "Move" -> move = listOf(sound)
                                    "Delete" -> remove = listOf(sound)
                                    "Share to any app" -> share(sound, false)
                                    "Pin audio shortcut" -> pinSound(sound)
                                    "Duplicate" -> work("Duplicating sound") { lib.duplicate(sound) }
                                    "Restore original" -> work("Restoring original") { app.player.release(); lib.restoreOriginal(sound.id) }
                                    "Edit Audio" -> {
                                        val file = lib.file(sound)
                                        if (file == null) message = "The saved audio file is missing."
                                        else {
                                            draft = EditorSource(file, sound)
                                            page = "Editor"
                                        }
                                    }
                                }
                            })
                    }
                    if (grid && row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        addPack?.let { ids ->
            PickPack(packs, { addPack = null }) { pack, create ->
                addPack = null
                work("Saving sticker pack") { lib.addToPack(pack, ids, create) }
            }
        }
        rename?.let { sound -> NameDialog("Rename sound", sound.name, { rename = null }) {
            rename = null; work("Renaming sound") { lib.dao.rename(sound.id, it) }
        } }
        remove?.let { list -> Confirm("Delete ${list.size} sound(s)?", "The selected sounds and their local files will be removed.",
            { remove = null }) {
            remove = null; selection = null; app.player.release()
            work("Deleting sounds") { lib.delete(list) }
        } }
        move?.let { list -> AlertDialog({ move = null }, title = { Text("Move to category") }, text = {
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                categories.forEach { name -> TextButton({
                    move = null; selection = null
                    work("Moving sounds") { lib.moveSounds(list, name) }
                }) { Text(name) } }
            }
        }, confirmButton = { TextButton({ move = null }) { Text("Close") } }) }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable private fun SoundCard(sound: Sound, modifier: Modifier, compact: Boolean,
                                       selected: Boolean?, select: () -> Unit, action: (String) -> Unit) {
        var expanded by remember { mutableStateOf(false) }
        val playback = remember(sound.id) {
            app.player.state.map { if (it.id == sound.id) it else Playing() }.distinctUntilChanged()
        }
        val player by playback.collectAsState(Playing())
        val active = player.id == sound.id
        var position by remember(sound.id) { mutableLongStateOf(0L) }
        LaunchedEffect(active) {
            if (active) app.player.position.collect { position = it }
            else position = 0L
        }
        val hasAudio = sound.file != null
        var hasOriginal by remember(sound.file) { mutableStateOf(false) }
        LaunchedEffect(expanded, sound.id, sound.file) {
            if (expanded && hasAudio) hasOriginal = lib.dao.original(sound.id) != null
        }
        val levels = remember(sound.waveform) { sound.levels() }
        val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        Card(modifier.combinedClickable(onClick = { if (selected != null) select() else if (hasAudio) play(sound) },
            onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); select() }),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
            border = BorderStroke(1.dp, if (active && player.active || selected == true)
                MaterialTheme.colorScheme.primary.copy(alpha = .52f) else MaterialTheme.colorScheme.outlineVariant)) {
            val colors = MaterialTheme.colorScheme
            Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(
                colors.surfaceContainerHigh, colors.surface
            ))).padding(13.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selected != null) Checkbox(selected, { select() })
                    Surface(shape = RoundedCornerShape(13.dp), color = colors.primaryContainer.copy(alpha = .7f),
                        modifier = Modifier.size(if (compact) 37.dp else 44.dp)
                            .clickable { if (hasAudio) play(sound) else link = sound.sourceUrl }) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(sound.emoji, style = MaterialTheme.typography.titleLarge)
                        }
                    }
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(sound.name, fontWeight = FontWeight.SemiBold, maxLines = 2)
                        Text(if (hasAudio) "${sound.category} · ${timeLabel(sound.duration)}" else "Source reference",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Box {
                        TextButton({ expanded = true }, Modifier.width(38.dp), contentPadding = PaddingValues(0.dp)) { Text("⋮") }
                        DropdownMenu(expanded, { expanded = false }) {
                            val options = listOf("Rename", "Duplicate", "Move", "Delete") +
                                if (hasAudio) listOf("Edit Audio", "Share to any app", "Pin audio shortcut") + (if (hasOriginal) listOf("Restore original") else emptyList()) else emptyList()
                            options.forEach { name -> DropdownMenuItem({ Text(name) }, { expanded = false; action(name) }) }
                        }
                    }
                }
                if (hasAudio) {
                    Wave(levels, if (active) position.toFloat() / sound.duration.coerceAtLeast(1) else 0f,
                        Modifier.fillMaxWidth().padding(top = 8.dp).height(31.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ play(sound) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Text(if (active && player.active) "Pause" else "Play")
                        }
                        TextButton({
                            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            lifecycleScope.launch { lib.dao.favourite(sound.id) }
                        }, Modifier.width(42.dp), contentPadding = PaddingValues(0.dp)) {
                            Text(if (sound.favourite) "♥" else "♡")
                        }
                        if (!compact) WhatsAppButton(sound)
                    }
                    if (compact) WhatsAppButton(sound)
                } else TextButton({ link = sound.sourceUrl }) { Text("Choose source video") }
            }
        }
    }

    @Composable private fun WhatsAppButton(sound: Sound) {
        TextButton({ share(sound, true) }, contentPadding = PaddingValues(horizontal = 5.dp)) {
            Text("WhatsApp", color = if (dark) Color(0xFF25D366) else Color(0xFF087638))
        }
    }

    @Composable private fun Editor(item: EditorSource, categories: List<String>) {
        key(item.details.id) {
            val player by app.player.state.collectAsState()
            val position by app.player.position.collectAsState()
            val total = item.details.duration.coerceAtLeast(1)
            val maxClip = total
            val defaultEnd = total
            var start by remember { mutableLongStateOf(0) }
            var end by remember { mutableLongStateOf(defaultEnd) }
            var gain by remember { mutableFloatStateOf(1f) }
            var fadeIn by remember { mutableStateOf(false) }
            var fadeOut by remember { mutableStateOf(false) }
            var silence by remember { mutableStateOf(false) }
            var normalize by remember { mutableStateOf(false) }
            var name by remember { mutableStateOf(item.details.name) }
            var emoji by remember { mutableStateOf(item.details.emoji) }
            var category by remember { mutableStateOf(item.details.category) }
            var tags by remember { mutableStateOf(item.details.tags) }

            var preview by remember { mutableStateOf<File?>(null) }
            val previewId = "edit-${item.details.id}"
            val bitrate = prefs.getInt("quality", 128)
            val edit = Edit(start, end, gain, fadeIn, fadeOut, silence, normalize)
            val latest by rememberUpdatedState(edit)
            LaunchedEffect(edit) { app.player.release(); preview?.delete(); preview = null }
            DisposableEffect(Unit) { onDispose { app.player.release(); preview?.delete() } }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Trim your sound", style = MaterialTheme.typography.headlineSmall)
                Text("Drag the handles or use the sliders. Try 3–15 seconds for a quick reaction.")
                val previewPosition = if (player.id == previewId) start + position else start
                Wave(remember(item.details.waveform) { item.details.levels() }, previewPosition.toFloat() / total, Modifier.fillMaxWidth().height(92.dp).pointerInput(total) {
                    var left = true
                    detectDragGestures(onDragStart = {
                        val t = (it.x / size.width * total).toLong()
                        left = abs(t - latest.start) <= abs(t - latest.end)
                    }) { change, _ ->
                        val t = (change.position.x / size.width * total).toLong()
                        if (left) start = t.coerceIn(max(0, end - maxClip), end - 1)
                        else end = t.coerceIn(start + 1, min(total, start + maxClip))
                    }
                }, start.toFloat() / total, end.toFloat() / total, true)
                Text("Start ${decimalTime(start)}   End ${decimalTime(end)}   Selected ${decimalTime(end - start)}")
                Text("Estimated ${(end - start) * bitrate / 8000} KB")
                Row {
                    Button({
                        if (edit.gain == 1f && !edit.fadeIn && !edit.fadeOut && !silence && !normalize) {
                            app.player.toggle(previewId, item.source, start, end.takeUnless { it == total })
                            return@Button
                        }
                        val file = preview
                        if (file != null) app.player.toggle(previewId, file)
                        else work("Rendering preview") {
                            val temporary = File.createTempFile("preview-", ".m4a", lib.work)
                            try {
                                withDecodedEditor(item, edit) { decoded, range ->
                                    withContext(Dispatchers.IO) { AudioEngine.encode(decoded.pcm, temporary, range, bitrate * 1000) }
                                }
                                preview = temporary
                                app.player.toggle(previewId, temporary)
                            } catch (e: Throwable) { temporary.delete(); throw e }
                        }
                    }) { Text(if (player.id == previewId && player.active) "Pause" else "Preview selection") }
                    TextButton({
                        start = 0; end = defaultEnd; gain = 1f
                        fadeIn = false; fadeOut = false; silence = false; normalize = false
                    }) { Text("Reset") }
                }
                if (player.id == previewId) {
                    Text("Preview position")
                    Slider(position.toFloat().coerceIn(0f, (end - start).toFloat()),
                        { app.player.seek(previewId, it.toLong()) }, valueRange = 0f..(end - start).toFloat())
                }
                val selectionLength = end - start
                if (total > selectionLength) {
                    Text("Move selection")
                    Slider(start.toFloat(), {
                        start = it.toLong()
                        end = start + selectionLength
                    }, valueRange = 0f..(total - selectionLength).toFloat())
                }
                Text("Trim start")
                Slider(start.toFloat(), { start = it.toLong().coerceIn(max(0, end - maxClip), end - 1) }, valueRange = 0f..total.toFloat())
                Text("Trim end")
                Slider(end.toFloat(), { end = it.toLong().coerceIn(start + 1, min(total, start + maxClip)) }, valueRange = 0f..total.toFloat())
                Text("Volume ${(gain * 100).roundToInt()}%")
                Slider(gain, { gain = it }, valueRange = 0f..2f)
                Toggle("Fade in", fadeIn) { fadeIn = it }
                Toggle("Fade out", fadeOut) { fadeOut = it }
                Toggle("Trim leading and trailing silence", silence) { silence = it }
                Toggle("Normalize peak volume", normalize) { normalize = it }
                OutlinedTextField(name, { name = it.take(100) }, label = { Text("Sticker name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(emoji, { emoji = it.take(16) }, label = { Text("Emoji") })
                Choice(category, categories) { category = it }
                OutlinedTextField(tags, { tags = it.take(200) }, label = { Text("Tags") }, modifier = Modifier.fillMaxWidth())
                for (replace in listOf(false, true)) Button({
                    work("Saving audio sticker") {
                        app.player.release()
                        val details = item.details.copy(name = name.trim(), emoji = emoji.ifBlank { "🎵" },
                            category = category, tags = tags)
                        withDecodedEditor(item, edit) { decoded, range ->
                        if (replace) lib.replace(decoded, range, details, bitrate * 1000)
                        else lib.save(decoded.pcm, range, details.copy(id = java.util.UUID.randomUUID().toString(),
                            created = System.currentTimeMillis(), played = 0, shared = 0, plays = 0, shares = 0,
                            sourceUrl = null), bitrate * 1000, { progress = it }, item.source, allowDuplicate = true)
                        }
                        closeDraft(); message = "Sound saved"
                    }
                }, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text(if (replace) "Replace existing audio" else "Save as new audio")
                }
            }
        }
    }

    private suspend fun withDecodedEditor(source: EditorSource, edit: Edit, action: suspend (Draft, Edit) -> Unit) {
        val decoded = lib.draft(source.source, source.details, reuseWaveform = true)
        try {
            val duration = decoded.pcm.duration
            require(duration > 0) { "Audio is empty." }
            val end = if (edit.end == source.details.duration) duration else edit.end.coerceIn(1, duration)
            action(decoded, edit.copy(start = edit.start.coerceIn(0, end - 1), end = end))
        } finally { decoded.pcm.file.delete() }
    }

    @Composable private fun Categories(categories: List<String>, sounds: List<Sound>) {
        var edit by remember { mutableStateOf<String?>(null) }
        var delete by remember { mutableStateOf<String?>(null) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Button({ edit = "" }) { Text("Add category") } }
            items(categories) { name ->
                Card { Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("$name · ${sounds.count { it.category == name }}", Modifier.weight(1f))
                    if (name != "Custom") {
                        TextButton({ edit = name }) { Text("Rename") }
                        TextButton({ delete = name }) { Text("Delete") }
                    }
                } }
            }
        }
        edit?.let { old -> NameDialog(if (old.isEmpty()) "New category" else "Rename category", old, { edit = null }) { entered ->
            edit = null
            work("Saving category") {
                val name = entered.take(48)
                require(categories.none { it.equals(name, true) }) { "A category with this name already exists." }
                if (old.isEmpty()) lib.dao.category(Category(name)) else lib.changeCategory(old, name)
            }
        } }
        delete?.let { name -> Confirm("Delete $name?", "Its sounds will move to Custom.", { delete = null }) {
            delete = null; work("Deleting category") { lib.changeCategory(name, null) }
        } }
    }

    @Composable private fun Settings(bytes: Long) {
        var quality by remember(busy) { mutableIntStateOf(prefs.getInt("quality", 128)) }
        var clip by remember(busy) { mutableIntStateOf(prefs.getInt("clip", 15)) }
        var limit by remember(busy) { mutableIntStateOf(prefs.getInt("max", 60)) }
        var details by remember { mutableStateOf<String?>(null) }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { details = "How to use Verya" },
                modifier = Modifier.fillMaxWidth()
            ) { Text("How to use Verya") }
            Toggle("Dark theme", dark) { dark = it; prefs.edit().putBoolean("dark", it).apply() }
            Text("Audio quality")
            Choice("$quality kbps", listOf("64 kbps", "96 kbps", "128 kbps", "192 kbps")) {
                quality = it.substringBefore(' ').toInt(); prefs.edit().putInt("quality", quality).apply()
            }
            Text("Default clip duration")
            Choice("$clip seconds", listOf("3 seconds", "5 seconds", "10 seconds", "15 seconds", "30 seconds", "60 seconds")) {
                clip = it.substringBefore(' ').toInt(); prefs.edit().putInt("clip", clip).apply()
            }
            Text("Maximum recording and clip duration")
            Choice("$limit seconds", listOf("15 seconds", "30 seconds", "60 seconds", "120 seconds", "300 seconds")) {
                limit = it.substringBefore(' ').toInt(); prefs.edit().putInt("max", limit).apply()
            }
            Text("Saved audio · ${bytes / 1024} KB")
            OutlinedButton({ export.launch("Verya-backup.zip") }) { Text("Export backup") }
            OutlinedButton({ restore.launch(arrayOf("application/zip", "application/octet-stream")) }) { Text("Restore backup") }
            listOf("Privacy", "Open-source licenses", "About Verya").forEach { name ->
                TextButton({ details = name }) { Text(name) }
            }
            FloatingSettings(this@MainActivity)
            if (BuildConfig.DEBUG) TextButton({ page = "Diagnostics" }) { Text("Import settings") }
        }
        details?.let { title ->
            AlertDialog({ details = null }, title = { Text(title) }, text = { Text(when (title) {
                "How to use Verya" ->
                    "1. In Home, tap Choose a file and select an audio or video file. Verya saves the audio in Library.\n\n" +
                    "2. Tap Play to preview a clip. Open its menu to trim it with Edit Audio, or long-press it to add it to a pack.\n\n" +
                    "3. Tap WhatsApp or choose Share to any app from the clip’s menu.\n\n" +
                    "4. In Settings, choose Allowed apps, then tap Enable floating panel. Grant the requested permissions and tap Enable again when you return. Tap the floating bubble to open your soundboard."
                "Privacy" -> "Verya processes files on your device and stores clips in its private library. You choose when to share a clip or export a backup. The optional floating soundboard uses Android Usage Access to show the bubble only in apps you select. Only use media you have permission to import or share."
                "Open-source licenses" -> "AndroidX Activity, Compose, Core, Room, Media3, Kotlin and Coroutines use Apache License 2.0. Starter sounds are original synthesized effects."
                else -> "Verya ${BuildConfig.VERSION_NAME}\nSay it with sound."
            }) }, confirmButton = { TextButton({ details = null }) { Text("Close") } })
        }
    }

    @Composable private fun Diagnostics() {
        var base by remember {
            mutableStateOf(prefs.getString("backend", "https://soundly-reel-api.onrender.com").orEmpty())
        }
        var token by remember { mutableStateOf(prefs.getString("backend_token", "").orEmpty()) }
        val encoder = remember { runCatching {
            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any {
                it.isEncoder && it.supportedTypes.any { mime -> mime == "audio/mp4a-latm" }
            }
        }.getOrDefault(false) }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Reel import server", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(base, { base = it }, label = { Text("Backend URL") }, singleLine = true)
            OutlinedTextField(token, { token = it }, label = { Text("Verya server access token") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
            Button({
                val clean = base.trim()
                if (!validBackend(clean) || token.trim().length < 32) {
                    message = "Enter a valid HTTPS URL and an access token."
                } else {
                    prefs.edit().putString("backend", clean).putString("backend_token", token.trim()).apply()
                    message = "Import server saved"
                    if (Build.VERSION.SDK_INT >= 33) notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }) { Text("Save import settings") }
            Text("Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
            Text("Device · ${Build.MODEL}")
            Text("Verya · ${BuildConfig.VERSION_NAME}")
            Text("AAC encoder · ${if (encoder) "Available" else "Unavailable"}")
            Text("Free storage · ${filesDir.usableSpace / 1048576} MB")
            Text("Share entry · $lastShare")
            Text("Processing · ${diagnostics.ifBlank { "None" }}")
        }
    }
}

private fun decimalTime(ms: Long) = "${timeLabel(ms)}.${(ms % 1000) / 100}"

@Composable private fun Wave(levels: List<Float>, position: Float, modifier: Modifier, start: Float = 0f,
                            end: Float = 1f, handles: Boolean = false) {
    val accent = MaterialTheme.colorScheme.primary
    val faded = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    Canvas(modifier) {
        if (levels.isEmpty()) return@Canvas
        val spacing = size.width / levels.size
        levels.forEachIndexed { i, level ->
            val percent = (i + 0.5f) / levels.size
            val x = spacing * (i + 0.5f)
            val height = size.height * (0.06f + level.coerceIn(0f, 1f) * 0.85f) / 2
            val color = when {
                percent !in start..end -> faded
                percent <= position -> accent
                else -> accent.copy(alpha = 0.6f)
            }
            drawLine(color, Offset(x, center.y - height), Offset(x, center.y + height), spacing * 0.44f, StrokeCap.Round)
        }
        if (handles && size.width > 8.dp.toPx()) for (fraction in listOf(start, end)) {
            val x = (fraction * size.width).coerceIn(3.dp.toPx(), size.width - 3.dp.toPx())
            drawLine(accent, Offset(x, 3.dp.toPx()), Offset(x, size.height - 3.dp.toPx()), 5.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable private fun Choice(label: String, values: List<String>, choose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) { Text("$label ⌄") }
        DropdownMenu(open, { open = false }) {
            values.forEach { name -> DropdownMenuItem({ Text(name) }, { open = false; choose(name) }) }
        }
    }
}
@Composable private fun Toggle(label: String, value: Boolean, toggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, toggle)
    }
}
@Composable private fun Confirm(title: String, description: String, close: () -> Unit, accept: () -> Unit) {
    AlertDialog(close, title = { Text(title) }, text = { Text(description) },
        confirmButton = { TextButton(accept) { Text("Delete") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}
@Composable private fun NameDialog(title: String, initial: String, close: () -> Unit, save: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(close, title = { Text(title) }, text = {
        OutlinedTextField(name, { name = it.take(100) }, label = { Text("Name") }, singleLine = true)
    }, confirmButton = { TextButton({ save(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}


