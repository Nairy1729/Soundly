package com.soundly.audiostickers

import android.net.Uri
import kotlinx.coroutines.*
import org.json.*
import java.io.File
import java.util.zip.*

const val backupVersion = 1
fun validBackupVersion(version: Int) = version == backupVersion

class Backup(private val app: Soundly) {
    private val lib get() = app.repository
    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        val sounds = lib.dao.all()
        require(sounds.size <= 10000 && sounds.sumOf { it.bytes } <= limit) { "Library is too large for one backup." }
        val manifest = JSONObject().put("version", backupVersion)
            .put("categories", JSONArray(lib.dao.allCategories().map { it.name }))
            .put("dark", app.preferences.getBoolean("dark", true))
            .put("quality", app.preferences.getInt("quality", 128))
            .put("clip", app.preferences.getInt("clip", 15)).put("max", app.preferences.getInt("max", 60))
            .put("sounds", JSONArray(sounds.map {
                JSONObject().put("name", it.name).put("emoji", it.emoji).put("category", it.category)
                    .put("tags", it.tags).put("file", it.file.orEmpty()).put("source", it.sourceUrl.orEmpty())
                    .put("sourceCaption", it.sourceCaption).put("sourceApp", it.sourceApp).put("favourite", it.favourite).put("hash", it.hash.orEmpty())
                    .put("created", it.created).put("played", it.played).put("shared", it.shared)
                    .put("plays", it.plays).put("shares", it.shares).put("wave", it.waveform)
            })).toString().toByteArray()
        require(manifest.size <= metadataLimit) { "Backup metadata is too large." }
        val output = app.contentResolver.openOutputStream(uri, "wt") ?: error("Choose a writable backup destination.")
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest)
            zip.closeEntry()
            for (sound in sounds) {
                if (sound.file == null) continue
                val file = lib.file(sound) ?: error("Remove missing sounds before exporting.")
                zip.putNextEntry(ZipEntry("audio/${file.name}"))
                file.inputStream().use { copyBounded(it, zip, AudioEngine.maxBytes) }
                zip.closeEntry()
            }
        }
    }

    suspend fun restore(uri: Uri) = withContext(Dispatchers.IO) {
        val directory = java.nio.file.Files.createTempDirectory(lib.work.toPath(), "restore-").toFile()
        try {
            val seen = mutableSetOf<String>()
            var total = 0L
            val input = app.contentResolver.openInputStream(uri) ?: error("Choose a readable backup.")
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    val manifest = name == "manifest.json"
                    val filename = name.removePrefix("audio/")
                    require(!entry.isDirectory && seen.size < 10001 && seen.add(name) &&
                        (manifest || name.startsWith("audio/") && safeAudioName(filename))) {
                        "The backup contains an invalid or repeated file."
                    }
                    val target = File(directory, filename)
                    val cap = if (manifest) metadataLimit else AudioEngine.maxBytes
                    total += target.outputStream().buffered().use { copyBounded(zip, it, minOf(cap, limit - total), target) }
                    zip.closeEntry()
                }
            }
            val manifest = JSONObject(File(directory, "manifest.json").readText())
            require(validBackupVersion(manifest.optInt("version"))) { "This backup version is unsupported." }
            fun <T> readArray(key: String, get: (JSONArray, Int) -> T): List<T> {
                val array = manifest.getJSONArray(key)
                require(array.length() <= 10000) { "This backup contains too many entries." }
                return (0 until array.length()).map { get(array, it) }
            }
            val categories = readArray("categories") { array, index -> array.getString(index).take(48).ifBlank { "Custom" } }
            val referencedAudio = mutableSetOf<String>()
            val items = readArray("sounds") { array, index ->
                val row = array.getJSONObject(index)
                val filename = row.getString("file")
                val url = sourceLink(row.optString("source"))
                val file = if (filename.isEmpty()) null else {
                    require(safeAudioName(filename) && "audio/$filename" in seen) { "A backup audio file is missing." }
                    require(referencedAudio.add(filename)) { "The backup references an audio file more than once." }
                    File(directory, filename).also {
                        require(sha256(it) == row.getString("hash")) { "A backup audio file failed integrity validation." }
                    }
                }
                require(file != null || url != null) { "A backup source reference is invalid." }
                val wave = row.optString("wave").take(2048).split(',').take(72)
                    .mapNotNull { it.toFloatOrNull()?.takeIf { v -> v in 0f..1f } }.joinToString(",")
                Sound(name = row.getString("name").take(100).ifBlank { "Restored sound" },
                    emoji = row.optString("emoji", "🎵").take(16), category = row.optString("category", "Custom").take(48),
                    tags = row.optString("tags").take(200), sourceUrl = url, sourceApp = row.optString("sourceApp").take(80),
                    favourite = row.optBoolean("favourite"), created = row.optLong("created"),
                    played = row.optLong("played"), shared = row.optLong("shared"),
                    plays = row.optInt("plays"), shares = row.optInt("shares"), waveform = wave,
                    duration = file?.let(::mediaDuration) ?: 0, sourceCaption = row.optString("sourceCaption")) to file
            }
            lib.installBackup(items, categories)
            app.preferences.edit().putBoolean("dark", manifest.optBoolean("dark", true))
                .putInt("quality", manifest.optInt("quality", 128).coerceIn(64, 192))
                .putInt("clip", manifest.optInt("clip", 15).coerceIn(3, 60))
                .putInt("max", manifest.optInt("max", 60).coerceIn(15, 300)).apply()
        } finally { directory.deleteRecursively() }
    }
    companion object {
        private const val limit = 2L * 1024 * 1024 * 1024
        private const val metadataLimit = 32L * 1024 * 1024
    }
}

