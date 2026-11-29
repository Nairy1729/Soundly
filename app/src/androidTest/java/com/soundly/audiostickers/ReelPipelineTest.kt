package com.soundly.audiostickers

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import androidx.work.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReelPipelineTest {
    @Test fun sharedReelRunsInBackgroundAndSavesPlayableAudio() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val base = args.getString("fixtureBackend")
        val token = args.getString("fixtureToken")
        assumeTrue("Requires the local Soundly fixture backend", base != null && token != null)
        val app = instrument.targetContext.applicationContext as Soundly
        val library = app.repository
        val prefs = app.preferences
        val oldBase = prefs.getString("backend", null)
        val oldToken = prefs.getString("backend_token", null)
        val reel = "https://www.instagram.com/reel/SoundlyFixture/"
        val work = WorkManager.getInstance(app)
        library.dao.reel(reel)?.let { library.delete(listOf(it)) }
        work.cancelUniqueWork("reel-SoundlyFixture").await()
        val oldJobs = work.getWorkInfosForUniqueWork("reel-SoundlyFixture").get().map { it.id }.toSet()
        prefs.edit().putString("backend", base).putString("backend_token", token).commit()
        try {
            val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND)
                .setType("text/plain").putExtra(Intent.EXTRA_TEXT, reel + "?igsh=fixture")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(share)
            val saved = withTimeout(180000) {
                var sound = library.dao.reel(reel)
                while (sound == null) {
                    val latest = work.getWorkInfosForUniqueWork("reel-SoundlyFixture").get().firstOrNull { it.id !in oldJobs }
                    check(latest?.state != androidx.work.WorkInfo.State.FAILED) {
                        latest?.outputData?.getString("error").orEmpty()
                    }
                    delay(500)
                    sound = library.dao.reel(reel)
                }
                checkNotNull(sound)
            }
            assertEquals("Soundly synthetic Reel", saved.name)
            assertEquals("Soundly synthetic Reel", saved.sourceCaption)
            assertTrue(saved.levels().any { it > 0f })
            val media = library.file(saved)!!
            assertTrue(mediaDuration(media) in 900..1200)
            assertEquals(saved.id, library.dao.find(saved.id)?.id)
            app.startActivity(share)
            delay(1200)
            assertEquals(1, library.dao.all().count { it.sourceUrl == reel })
            assertFalse(library.work.listFiles().orEmpty().any { it.name.startsWith("reel-") })
        } finally {
            work.cancelUniqueWork("reel-SoundlyFixture").await()
            prefs.edit().putString("backend", oldBase).putString("backend_token", oldToken).commit()
            library.dao.reel(reel)?.let { library.delete(listOf(it)) }
        }
    }
}

