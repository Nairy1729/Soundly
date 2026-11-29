package com.soundly.audiostickers

import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun PickPack(packs: List<StickerPack>, close: () -> Unit, save: (StickerPack, Boolean) -> Unit) {
    var name by remember { mutableStateOf("") }
    var emoji by remember { mutableStateOf("🎵") }
    AlertDialog(close, title = { Text("Add to sticker pack") }, text = {
        Column {
            LazyColumn(Modifier.heightIn(max = 160.dp)) {
                items(packs, key = { it.id }) { pack ->
                    TextButton({ save(pack, false) }) { Text("${pack.emoji} ${pack.name}") }
                }
            }
            OutlinedTextField(name, { name = it.take(50) }, label = { Text("New pack name") }, singleLine = true)
            OutlinedTextField(emoji, { emoji = it.take(12) }, label = { Text("Emoji cover") }, singleLine = true)
        }
    }, confirmButton = {
        TextButton({ save(StickerPack(name = name.trim(), emoji = emoji.ifBlank { "🎵" }), true) },
            enabled = name.isNotBlank()) { Text("Create pack") }
    }, dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
internal fun PackScreen(library: Library, initial: String?, sounds: List<Sound>, play: (Sound) -> Unit,
                        share: (Sound) -> Unit, edit: (suspend () -> Unit) -> Unit) {
    val context = LocalContext.current
    val packs by library.dao.packs().collectAsState(emptyList())
    val members by library.dao.memberships().collectAsState(emptyList())
    var selected by remember(initial) { mutableStateOf(initial) }
    var create by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<StickerPack?>(null) }
    val current = packs.find { it.id == selected }
    val byId = remember(sounds) { sounds.associateBy { it.id } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Button({ create = true }) { Text("New pack") } }
        items(packs, key = { it.id }) { pack ->
            FilterChip(selected == pack.id, { selected = if (selected == pack.id) null else pack.id },
                { Text("${pack.emoji} ${pack.name}") })
        }
        if (current != null) {
            item {
                Row {
                    TextButton({ edit { library.dao.updatePack(current.copy(quick = !current.quick)) } }) {
                        Text(if (current.quick) "Remove from quick access" else "Enable quick access")
                    }
                    TextButton({ confirm = current }) { Text("Delete pack") }
                }
                if (current.quick) TextButton({
                    val manager = context.getSystemService(ShortcutManager::class.java)
                    if (manager.isRequestPinShortcutSupported) {
                        val launch = Intent(context, MainActivity::class.java).setAction("com.soundly.PACKS").putExtra("pack", current.id)
                        val shortcut = ShortcutInfo.Builder(context, "pack-${current.id}")
                            .setShortLabel(current.name).setIcon(Icon.createWithResource(context, R.drawable.wave))
                            .setIntent(launch).build()
                        manager.requestPinShortcut(shortcut, null)
                    }
                }) { Text("Pin launcher shortcut") }
            }
            items(members.filter { it.packId == current.id }, key = { "member-${it.soundId}" }) { member ->
                val sound = byId[member.soundId] ?: return@items
                Card {
                    Column(Modifier.padding(8.dp)) {
                        Text("${sound.emoji} ${sound.name}", Modifier.padding(start = 8.dp))
                        Row {
                            TextButton({ play(sound) }) { Text("Play") }
                            TextButton({ share(sound) }) { Text("WhatsApp") }
                            TextButton({ edit { library.reorder(current.id, sound.id, -1) } }) { Text("↑") }
                            TextButton({ edit { library.reorder(current.id, sound.id, 1) } }) { Text("↓") }
                            TextButton({ edit { library.dao.removeMembers(current.id, listOf(sound.id)) } }) { Text("Remove") }
                        }
                    }
                }
            }
        }
    }
    if (create) PickPack(emptyList(), { create = false }) { pack, _ ->
        create = false
        edit { library.addToPack(pack, emptySet(), true); selected = pack.id }
    }
    confirm?.let { pack ->
        AlertDialog({ confirm = null }, title = { Text("Delete ${pack.name}?") },
            text = { Text("Its audio stays in your Library.") },
            confirmButton = { TextButton({ confirm = null; edit { library.dao.deletePack(pack); selected = null } }) { Text("Delete pack") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } })
    }
}

