package com.soundly.audiostickers

import android.app.Application
import android.content.Context
import android.net.Uri
import android.media.MediaMetadataRetriever
import androidx.room.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.*
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.*
import kotlin.coroutines.coroutineContext

@Entity(indices = [Index(value = ["hash"])])
data class Sound(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val emoji: String = "🎵",
    val category: String = "Custom",
    val tags: String = "",
    val file: String? = null,
    val mime: String = "audio/mp4",
    val duration: Long = 0,
    val bytes: Long = 0,
    val created: Long = System.currentTimeMillis(),
    val played: Long = 0,
    val shared: Long = 0,
    val favourite: Boolean = false,
    val plays: Int = 0,
    val shares: Int = 0,
    val sourceApp: String = "",
    val sourceUrl: String? = null,
    val hash: String? = null,
    val waveform: String = "",
    @ColumnInfo(defaultValue = "''") val sourceCaption: String = ""
) {
    fun levels() = waveform.split(',').mapNotNull(String::toFloatOrNull)
}

@Entity
data class Category(@PrimaryKey val name: String)

@Entity(foreignKeys = [ForeignKey(entity = Sound::class, parentColumns = ["id"], childColumns = ["soundId"], onDelete = ForeignKey.CASCADE)])
data class OriginalAudio(@PrimaryKey val soundId: String, val file: String, val duration: Long,
                         val bytes: Long, val hash: String?, val waveform: String)

@Entity
data class StickerPack(@PrimaryKey val id: String = UUID.randomUUID().toString(), val name: String,
                       val emoji: String = "🎵", val created: Long = System.currentTimeMillis(), val quick: Boolean = false)

@Entity(primaryKeys = ["packId", "soundId"], indices = [Index("soundId")], foreignKeys = [
    ForeignKey(entity = StickerPack::class, parentColumns = ["id"], childColumns = ["packId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = Sound::class, parentColumns = ["id"], childColumns = ["soundId"], onDelete = ForeignKey.CASCADE)])
data class PackSound(val packId: String, val soundId: String, val position: Int)

@Dao
interface SoundDao {
    @Query("SELECT * FROM Sound ORDER BY created DESC") fun watch(): Flow<List<Sound>>
    @Query("SELECT EXISTS(SELECT 1 FROM Sound WHERE name=:name COLLATE NOCASE)") suspend fun hasName(name: String): Boolean
    @Query("SELECT * FROM Sound WHERE id=:id") suspend fun find(id: String): Sound?
    @Query("SELECT * FROM Sound WHERE sourceUrl=:url AND file IS NOT NULL LIMIT 1") suspend fun reel(url: String): Sound?
    @Query("SELECT * FROM Sound") suspend fun all(): List<Sound>
    @Query("SELECT * FROM Sound WHERE hash = :hash LIMIT 1") suspend fun duplicate(hash: String): Sound?
    @Query("SELECT * FROM OriginalAudio") suspend fun originals(): List<OriginalAudio>
    @Query("SELECT * FROM OriginalAudio WHERE soundId=:id") suspend fun original(id: String): OriginalAudio?
    @Insert suspend fun keepOriginal(original: OriginalAudio)
    @Query("DELETE FROM OriginalAudio WHERE soundId=:id") suspend fun clearOriginal(id: String)
    @Query("SELECT * FROM StickerPack ORDER BY created DESC") fun packs(): Flow<List<StickerPack>>
    @Query("SELECT * FROM PackSound ORDER BY position") fun memberships(): Flow<List<PackSound>>
    @Query("SELECT * FROM PackSound WHERE packId=:id ORDER BY position") suspend fun members(id: String): List<PackSound>
    @Insert suspend fun insertPack(pack: StickerPack)
    @Update suspend fun updatePack(pack: StickerPack)
    @Delete suspend fun deletePack(pack: StickerPack)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addMember(member: PackSound)
    @Update suspend fun orderMember(member: PackSound)
    @Query("DELETE FROM PackSound WHERE packId=:pack AND soundId IN (:sounds)") suspend fun removeMembers(pack: String, sounds: List<String>)
    @Query("UPDATE Sound SET favourite=1 WHERE id IN (:ids)") suspend fun favouriteAll(ids: List<String>)
    @Insert suspend fun insert(sound: Sound)
    @Update suspend fun update(sound: Sound)
    @Query("UPDATE Sound SET name=:name WHERE id=:id") suspend fun rename(id: String, name: String)
    @Query("UPDATE Sound SET category=:category WHERE id=:id") suspend fun move(id: String, category: String)
    @Delete suspend fun delete(sound: Sound)
    @Query("UPDATE Sound SET played=:now, plays=plays+1 WHERE id=:id") suspend fun played(id: String, now: Long)
    @Query("UPDATE Sound SET shared=:now, shares=shares+1 WHERE id=:id") suspend fun shared(id: String, now: Long)
    @Query("UPDATE Sound SET favourite=NOT favourite WHERE id=:id") suspend fun favourite(id: String)
    @Query("UPDATE Sound SET category=:to WHERE category=:from") suspend fun moveCategory(from: String, to: String)
    @Query("SELECT * FROM Category ORDER BY name") fun categories(): Flow<List<Category>>
    @Query("SELECT * FROM Category") suspend fun allCategories(): List<Category>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun category(category: Category)
    @Query("DELETE FROM Category WHERE name=:name") suspend fun deleteCategory(name: String)
}

@Database(entities = [Sound::class, Category::class, OriginalAudio::class, StickerPack::class, PackSound::class], version = 3, exportSchema = false)
abstract class SoundDb : RoomDatabase() { abstract fun dao(): SoundDao }

data class Draft(val source: File, val pcm: Pcm, val levels: List<Float>, val details: Sound)

class Soundly : Application() {
    val repository by lazy { Library(this) }
    val player by lazy { Playback(this) }
    val preferences by lazy { getSharedPreferences("soundly", MODE_PRIVATE) }
}

class Library(private val context: Context) {
    val db = Room.databaseBuilder(context, SoundDb::class.java, "soundly.db")
        .addMigrations(object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Sound ADD COLUMN sourceCaption TEXT NOT NULL DEFAULT ''")
            }
        }, object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE OriginalAudio (soundId TEXT NOT NULL PRIMARY KEY, file TEXT NOT NULL, duration INTEGER NOT NULL, bytes INTEGER NOT NULL, hash TEXT, waveform TEXT NOT NULL, FOREIGN KEY(soundId) REFERENCES Sound(id) ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE StickerPack (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, emoji TEXT NOT NULL, created INTEGER NOT NULL, quick INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE PackSound (packId TEXT NOT NULL, soundId TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(packId,soundId), FOREIGN KEY(packId) REFERENCES StickerPack(id) ON DELETE CASCADE, FOREIGN KEY(soundId) REFERENCES Sound(id) ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX index_PackSound_soundId ON PackSound(soundId)")
            }
        }).build()
    val dao = db.dao()
    val audio = File(context.filesDir, "audio").apply { mkdirs() }
    val work = File(context.cacheDir, "work").apply { mkdirs() }
    private val lock = Mutex()

    suspend fun initialize() = withContext(Dispatchers.IO) {
        lock.withLock {
            val known = (dao.all().mapNotNull { it.file } + dao.originals().map { it.file }).toSet()
            audio.listFiles()?.filter { it.name !in known }?.forEach { it.delete() }
            val expiry = System.currentTimeMillis() - 86400000
            work.listFiles()?.filter { it.lastModified() < expiry }?.forEach { it.delete() }
            val prefs = context.getSharedPreferences("soundly", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("seeded", false)) {
                for (name in listOf("Memes", "Funny", "Love", "Romantic", "Sad", "Emotional", "Attitude",
                    "Bollywood", "Tamil", "English", "Dialogues", "Reactions", "Greetings", "Custom")) {
                    dao.category(Category(name))
                }
                for ((index, name) in listOf("Success chime", "Error buzzer", "Suspense", "Notification pop",
                    "Cartoon boing", "Dramatic impact", "Celebration", "Awkward pause").withIndex()) {
                    val id = UUID.nameUUIDFromBytes("starter-$index".toByteArray()).toString()
                    if (dao.all().any { it.id == id }) continue
                    val pcm = synthesize(index)
                    try {
                        saveLocked(pcm, Edit(0, pcm.duration), Sound(id, name,
                            listOf("✨","⚠️","👀","🫧","🌀","💥","🎉","😶")[index], "Reactions"), 128000, {})
                    } finally { pcm.file.delete() }
                }
                prefs.edit().putBoolean("seeded", true).apply()
            }
        }
    }

    fun file(sound: Sound): File? = sound.file?.takeIf(::safeAudioName)?.let { File(audio, it) }?.takeIf { it.isFile }

    suspend fun import(uri: Uri, url: String? = null): Draft = withContext(Dispatchers.IO) {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "Choose a valid media file." }
        val input = File.createTempFile("import-", ".media", work)
        try {
            context.contentResolver.openInputStream(uri)?.use { from ->
                input.outputStream().buffered().use { to -> copyBounded(from, to, AudioEngine.maxBytes, input) }
            } ?: error("This file could not be opened. Select it again.")
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()?.substringBeforeLast('.')?.take(100)?.ifBlank { null }
            draft(input, Sound(name = name ?: "Imported sound", sourceApp = url?.let(::sourceName).orEmpty(), sourceUrl = url))
        } catch (e: Throwable) {
            input.delete()
            throw e
        }
    }

    suspend fun draft(input: File, details: Sound, reuseWaveform: Boolean = false): Draft = withContext(Dispatchers.IO) {
        val raw = File.createTempFile("decoded-", ".pcm", work)
        try {
            val pcm = AudioEngine.decode(input, raw)
            Draft(input, pcm, if (reuseWaveform) details.levels() else AudioEngine.waveform(pcm), details)
        } catch (e: Throwable) {
            raw.delete()
            throw e
        }
    }

    suspend fun save(pcm: Pcm, edit: Edit, details: Sound, bitrate: Int,
                     progress: (Float) -> Unit, original: File? = null, allowDuplicate: Boolean = false) = withContext(Dispatchers.IO) {
        lock.withLock { saveLocked(pcm, edit, details, bitrate, progress, original, allowDuplicate) }
    }

    private suspend fun saveLocked(pcm: Pcm, edit: Edit, details: Sound, bitrate: Int,
                                   progress: (Float) -> Unit, original: File? = null, allowDuplicate: Boolean = false): Sound {
        check(audio.usableSpace > 12 * 1024 * 1024) { "Free storage before saving audio." }
        val staging = File.createTempFile("encode-", ".m4a", audio)
        try {
            val untouched = edit == Edit(0, pcm.duration)
            val waveform = if (original != null && untouched &&
                AudioEngine.remuxCompatibleAac(original, staging, bitrate)) {
                progress(1f)
                AudioEngine.waveform(pcm)
            } else AudioEngine.encode(pcm, staging, edit, bitrate, progress)
            val hash = sha256(staging)
            if (!allowDuplicate) dao.duplicate(hash)?.let { error("This audio already exists as ${it.name}.") }
            val destination = File(audio, "${details.id}.m4a")
            val row = details.copy(file = destination.name, duration = mediaDuration(staging),
                bytes = staging.length(), hash = hash, waveform = waveform.joinToString(","))
            commit(staging, destination, row)
            return row
        } finally { staging.delete() }
    }

    private suspend fun commit(staging: File, destination: File, sound: Sound) = withContext(NonCancellable) {
        check(!destination.exists() && staging.renameTo(destination)) { "Audio could not be saved." }
        try { dao.insert(sound) } catch (e: Throwable) {
            destination.delete()
            throw e
        }
    }

    suspend fun replace(draft: Draft, edit: Edit, details: Sound, bitrate: Int) = withContext(Dispatchers.IO) {
        lock.withLock {
            val old = requireNotNull(dao.find(details.id))
            val oldFile = requireNotNull(file(old))
            val stage = File.createTempFile("encode-", ".m4a", audio)
            try {
                val wave = AudioEngine.encode(draft.pcm, stage, edit, bitrate).joinToString(",")
                val target = File(audio, "${UUID.randomUUID()}.m4a")
                val next = old.copy(name = details.name, emoji = details.emoji, category = details.category,
                    tags = details.tags, file = target.name, duration = mediaDuration(stage), bytes = stage.length(),
                    hash = sha256(stage), waveform = wave)
                withContext(NonCancellable) {
                    check(stage.renameTo(target)) { "Audio could not be saved." }
                    val original = dao.original(old.id)
                    try {
                        db.withTransaction {
                            if (original == null) dao.keepOriginal(OriginalAudio(old.id, oldFile.name, old.duration,
                                old.bytes, old.hash, old.waveform))
                            dao.update(next)
                        }
                    } catch (error: Throwable) {
                        target.delete()
                        throw error
                    }
                    if (original != null) oldFile.delete()
                }
            } finally { stage.delete() }
        }
    }

    suspend fun restoreOriginal(id: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val sound = requireNotNull(dao.find(id))
            val original = requireNotNull(dao.original(id))
            check(safeAudioName(original.file) && File(audio, original.file).isFile) { "The original audio is missing." }
            withContext(NonCancellable) {
                db.withTransaction {
                    dao.update(sound.copy(file = original.file, duration = original.duration, bytes = original.bytes,
                        hash = original.hash, waveform = original.waveform))
                    dao.clearOriginal(id)
                }
                file(sound)?.delete()
            }
        }
    }

    suspend fun addToPack(pack: StickerPack, sounds: Set<String>, create: Boolean = false) = db.withTransaction {
        if (create) dao.insertPack(pack)
        val next = (dao.members(pack.id).maxOfOrNull { it.position } ?: -1) + 1
        sounds.forEachIndexed { index, id -> dao.addMember(PackSound(pack.id, id, next + index)) }
    }

    suspend fun reorder(pack: String, sound: String, direction: Int) = db.withTransaction {
        val order = dao.members(pack)
        val index = order.indexOfFirst { it.soundId == sound }
        if (index >= 0 && index + direction in order.indices) {
            val first = order[index]
            val second = order[index + direction]
            dao.orderMember(first.copy(position = second.position))
            dao.orderMember(second.copy(position = first.position))
        }
    }

    suspend fun installBackup(items: List<Pair<Sound, File?>>, categories: List<String>) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val installed = mutableListOf<File>()
                try {
                    db.withTransaction {
                        val hashes = dao.all().mapNotNull { it.hash }.toMutableSet()
                        val urls = dao.all().filter { it.file == null }.mapNotNull { it.sourceUrl }.toMutableSet()
                        for (name in categories) dao.category(Category(name))
                        for ((item, staged) in items) {
                            coroutineContext.ensureActive()
                            dao.category(Category(item.category))
                            if (staged == null) {
                                if (item.sourceUrl != null && urls.add(item.sourceUrl)) dao.insert(item)
                                continue
                            }
                            val hash = sha256(staged)
                            if (!hashes.add(hash)) continue
                            val destination = File(audio, "${item.id}.m4a")
                            staged.copyTo(destination)
                            installed.add(destination)
                            dao.insert(item.copy(file = destination.name, hash = hash, bytes = destination.length()))
                        }
                    }
                } catch (e: Throwable) {
                    installed.forEach { it.delete() }
                    throw e
                }
            }
        }

    suspend fun saveReference(url: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (dao.all().any { it.file == null && it.sourceUrl == url }) error("This source is already saved.")
            val provider = sourceName(url)
            dao.insert(Sound(name = "$provider source", emoji = "🔗", sourceUrl = url, sourceApp = provider))
        }
    }

    suspend fun duplicate(sound: Sound) = withContext(Dispatchers.IO) {
        lock.withLock {
            val copy = sound.copy(id = UUID.randomUUID().toString(), name = "${sound.name} copy",
                created = System.currentTimeMillis(), played = 0, shared = 0, plays = 0, shares = 0)
            val original = file(sound)
            if (original == null) {
                require(sound.file == null) { "The saved audio file is missing." }
                dao.insert(copy)
            } else {
                val staging = File.createTempFile("duplicate-", ".m4a", audio)
                try {
                    original.copyTo(staging, overwrite = true)
                    val destination = File(audio, "${copy.id}.m4a")
                    commit(staging, destination, copy.copy(file = destination.name))
                } finally { staging.delete() }
            }
        }
    }

    suspend fun delete(sounds: List<Sound>) = withContext(Dispatchers.IO) {
        lock.withLock {
            withContext(NonCancellable) {
                val originals = sounds.mapNotNull { dao.original(it.id)?.file }
                db.withTransaction { sounds.forEach { dao.delete(it) } }
                originals.filter(::safeAudioName).forEach { File(audio, it).delete() }
                sounds.forEach { file(it)?.delete() }
            }
        }
    }

    suspend fun moveSounds(sounds: List<Sound>, category: String) = db.withTransaction {
        sounds.forEach { dao.move(it.id, category) }
    }

    suspend fun changeCategory(from: String, to: String?) = db.withTransaction {
        require(from != "Custom" && to != from)
        if (to != null) dao.category(Category(to))
        dao.moveCategory(from, to ?: "Custom")
        dao.deleteCategory(from)
    }

    private fun synthesize(index: Int): Pcm {
        val rate = 44100
        val frames = rate * 3 / 2
        val path = File.createTempFile("starter-", ".pcm", work)
        path.outputStream().buffered().use { out ->
            for (i in 0 until frames) {
                val t = i.toDouble() / rate
                val beat = floor(t * 4).toInt()
                val frequency = when (index) {
                    0 -> listOf(523, 659, 784, 1047)[beat.coerceAtMost(3)].toDouble()
                    1 -> 130.0 + beat % 2 * 28
                    2 -> 80 + 90 * t
                    3 -> 350 + 900 * exp(-t * 18)
                    4 -> 240 + 150 * sin(t * 24) * exp(-t * 3)
                    5 -> 48 + 80 * exp(-t * 8)
                    6 -> listOf(392, 523, 659, 784, 1047, 1319)[beat.coerceAtMost(5)].toDouble()
                    else -> 790.0
                }
                val decay = when (index) {
                    0, 6 -> exp(-(t % 0.25) * 9)
                    3 -> exp(-t * 14)
                    7 -> if (t < 1) 0.0 else exp(-(t - 1) * 25)
                    else -> exp(-t * 3)
                }
                val sample = (sin(2 * PI * frequency * t) * decay * min(1.0, t * 70) *
                    min(1.0, (1.5 - t) * 35) * 15000).toInt()
                out.write(sample and 255)
                out.write(sample shr 8 and 255)
            }
        }
        return Pcm(path, rate, 1, frames.toLong())
    }
}

suspend fun copyBounded(from: InputStream, to: OutputStream, max: Long, destination: File? = null): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        coroutineContext.ensureActive()
        val count = from.read(buffer)
        if (count < 0) return total
        total += count
        require(total <= max) { "The selected file exceeds the size limit." }
        check(destination == null || destination.usableSpace > 8 * 1024 * 1024) { "Device storage is low." }
        to.write(buffer, 0, count)
    }
}

fun mediaDuration(path: File): Long = MediaMetadataRetriever().use { retriever ->
    retriever.setDataSource(path.path)
    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        ?.takeIf { it > 0 } ?: error("Audio duration could not be read.")
}

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { stream ->
        val data = ByteArray(65536)
        while (true) {
            val n = stream.read(data)
            if (n < 0) break
            digest.update(data, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun friendlyError(error: Throwable): String = when (error) {
    is SecurityException -> "Access expired or was denied. Select the media again."
    is IOException -> "The media or storage could not be read. Check the file and available space."
    is android.media.MediaCodec.CodecException -> "This device could not process the audio codec. Try another file."
    is IllegalArgumentException, is IllegalStateException -> error.message?.takeIf {
        it.length in 1..140 && !it.contains('/') && !it.contains('\\') && !it.contains(':')
    } ?: "The operation failed. Try another audio file."
    else -> "The operation failed. Try again."
}

