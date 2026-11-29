package com.soundly.audiostickers

import android.content.ClipData
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class MediaTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun encodesTrimsAndDecodesRealAudio() = runBlocking {
        val raw = File.createTempFile("fixture-", ".pcm", context.cacheDir)
        val encoded = File.createTempFile("fixture-", ".m4a", context.cacheDir)
        val decoded = File.createTempFile("fixture-", ".pcm", context.cacheDir)
        try {
            val rate = 44100
            val samples = ByteBuffer.allocate(rate * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(rate) { samples.putShort((sin(it * 2.0 * Math.PI * 440 / rate) * 16000).toInt().toShort()) }
            raw.writeBytes(samples.array())
            val pcm = Pcm(raw, rate, 1, rate.toLong())
            val levels = AudioEngine.encode(pcm, encoded, Edit(250, 750, fadeIn = true))
            assertTrue(levels.max() > 0.3f)
            val duration = mediaDuration(encoded)
            assertTrue("Encoded duration: $duration", duration in 460L..600L)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(encoded.path)
                assertEquals(MediaFormat.MIMETYPE_AUDIO_AAC, extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME))
            } finally { extractor.release() }
            val recovered = AudioEngine.decode(encoded, decoded)
            assertEquals(1, recovered.channels)
            assertTrue(AudioEngine.waveform(recovered).max() > 0.2f)
        } finally { listOf(raw, encoded, decoded).forEach { it.delete() } }
    }

    @Test fun extractsAudioFromVideoFixture() = runBlocking {
        val video = File.createTempFile("video-", ".mp4", context.cacheDir)
        val raw = File.createTempFile("video-", ".pcm", context.cacheDir)
        try {
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            assets.open("tone.mp4").use { input -> video.outputStream().use { input.copyTo(it) } }
            val waveform = AudioEngine.decode(video, raw).let { pcm ->
                assertTrue(pcm.duration in 900..1200)
                AudioEngine.waveform(pcm)
            }
            assertTrue(waveform.max() > 0.07f)
        } finally { video.delete(); raw.delete() }
    }

    @Test fun importsVideoThroughContentUriAndRejectsDuplicateSave() = runBlocking {
        val app = context.applicationContext as Soundly
        val lib = app.repository
        val input = File(lib.audio, "${UUID.randomUUID()}.mp4")
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        assets.open("tone.mp4").use { data -> input.outputStream().use { data.copyTo(it) } }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.audio", input)
        val draft = lib.import(uri)
        var saved: Sound? = null
        try {
            val edit = Edit(100, 550)
            val details = Sound(name = "Integration fixture", category = "Custom")
            saved = lib.save(draft.pcm, edit, details, 128000, {})
            val output = lib.file(saved)!!
            assertEquals(saved.hash, sha256(output))
            assertTrue(mediaDuration(output) in 420..550)
            val failure = runCatching { lib.save(draft.pcm, edit, Sound(name = "Duplicate"), 128000, {}) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("already exists"))
        } finally {
            saved?.let { lib.delete(listOf(it)) }
            listOf(input, draft.source, draft.pcm.file).forEach { it.delete() }
        }
    }

    @Test fun roomUpdatesAndCounts() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, SoundDb::class.java).build()
        try {
            val sound = Sound(name = "Test", hash = "fixture")
            val dao = db.dao()
            dao.insert(sound)
            dao.favourite(sound.id)
            dao.played(sound.id, 100)
            dao.shared(sound.id, 200)
            dao.move(sound.id, "Reactions")
            val result = dao.duplicate("fixture")!!
            assertTrue(result.favourite)
            assertEquals(1, result.plays)
            assertEquals(1, result.shares)
            assertEquals("Reactions", result.category)
        } finally { db.close() }
    }

    @Test fun fileProviderAndIncomingPayload() {
        val file = File(File(context.filesDir, "audio").apply { mkdirs() }, "${UUID.randomUUID()}.m4a")
        try {
            file.writeBytes(byteArrayOf(1, 2, 3))
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.audio", file)
            context.contentResolver.openInputStream(uri)!!.use { assertArrayEquals(file.readBytes(), it.readBytes()) }
            val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType("audio/mp4")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri, uri))
            send.clipData = ClipData.newUri(context.contentResolver, "Audio", uri)
            val result = incoming(send)
            assertEquals(listOf(uri), result.media)
            assertFalse(result.invalid)
        } finally { file.delete() }
    }
}

