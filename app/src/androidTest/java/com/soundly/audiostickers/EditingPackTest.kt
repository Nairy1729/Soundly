package com.soundly.audiostickers

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class EditingPackTest {
    @Test fun realAudioCanBeCopiedReplacedRestoredAndSharedAcrossPacks() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = instrument.targetContext.applicationContext as Soundly
        val library = app.repository
        val source = File.createTempFile("pack-fixture-", ".mp4", library.work)
        val first = StickerPack(name = "Fixture first")
        val second = StickerPack(name = "Fixture second", quick = true)
        val original = Sound(name = "Integration original")
        val copy = Sound(name = "Integration copy")
        var draft: Draft? = null
        try {
            instrument.context.assets.open("tone.mp4").use { input ->
                source.outputStream().use { input.copyTo(it) }
            }
            val media = library.draft(source, original)
            draft = media
            val imported = library.save(media.pcm, Edit(0, media.pcm.duration), original, 128000, {}, allowDuplicate = true)
            val originalFile = library.file(imported)!!
            val originalHash = sha256(originalFile)
            val trimmed = Edit(200, 700, gain = .8f, fadeIn = true, fadeOut = true)
            val saved = library.save(media.pcm, trimmed, copy, 128000, {}, allowDuplicate = true)
            assertTrue(saved.duration in 450..650)
            assertEquals(originalHash, sha256(originalFile))
            library.addToPack(first, linkedSetOf(imported.id, saved.id), true)
            library.addToPack(second, setOf(imported.id), true)
            library.reorder(first.id, saved.id, -1)
            assertEquals(listOf(saved.id, imported.id), library.dao.members(first.id).map { it.soundId })
            library.replace(media, trimmed, imported, 128000)
            val replaced = checkNotNull(library.dao.find(imported.id))
            assertTrue(replaced.duration in 450..650)
            assertTrue(originalFile.isFile)
            assertEquals(imported.id, library.dao.members(second.id).single().soundId)
            library.restoreOriginal(imported.id)
            val restored = checkNotNull(library.dao.find(imported.id))
            assertEquals(imported.duration, restored.duration)
            assertEquals(originalHash, sha256(library.file(restored)!!))
            assertNull(library.file(replaced))
            library.dao.deletePack(first)
            assertTrue(library.dao.members(first.id).isEmpty())
            assertNotNull(library.file(restored))
            assertEquals(imported.id, library.dao.members(second.id).single().soundId)
            library.dao.favouriteAll(listOf(imported.id, saved.id))
            assertTrue(checkNotNull(library.dao.find(imported.id)).favourite)
            assertTrue(checkNotNull(library.dao.find(saved.id)).favourite)
        } finally {
            library.dao.deletePack(first)
            library.dao.deletePack(second)
            library.delete(listOfNotNull(library.dao.find(original.id), library.dao.find(copy.id)))
            draft?.pcm?.file?.delete()
            source.delete()
        }
    }
}

