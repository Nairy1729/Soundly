package com.soundly.audiostickers

import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    @Test fun duration() {
        assertEquals("1:05", timeLabel(65200))
        assertEquals("0:00", timeLabel(-20))
        assertEquals("60:00", timeLabel(3600000))
    }

    @Test fun trim() {
        assertTrue(validTrim(20, 100, 100))
        assertFalse(validTrim(-1, 100, 100))
        assertFalse(validTrim(100, 100, 100))
        assertFalse(validTrim(99, 101, 100))
    }

    @Test fun instagramReferences() {
        val url = sourceLink("Watch https://www.instagram.com/reels/audio/123/).")!!
        assertEquals("https://www.instagram.com/reels/audio/123/", url)
        assertEquals("Instagram", sourceName(url))
        assertEquals("evilinstagram.com", sourceName("https://evilinstagram.com/reel/test"))
        assertNull(sourceLink("https://instagram.com@evil.com/reel/test"))
        assertNull(sourceLink("file:///data/local/sample.wav"))
    }

    @Test fun searchAcrossFields() {
        assertTrue(matchesSound("boing   funny", "Cartoon Boing", "Funny"))
        assertFalse(matchesSound("buzzer love", "Error buzzer", "Reactions"))
        assertTrue(matchesSound("", "Any name"))
    }

    @Test fun backupVersion() {
        assertTrue(validBackupVersion(1))
        assertFalse(validBackupVersion(0))
        assertFalse(validBackupVersion(2))
    }

    @Test fun allowedFileNames() {
        assertTrue(safeAudioName("9705c1d8-f321-4be6-8ba8-6e296c561123.m4a"))
        assertFalse(safeAudioName("../9705c1d8-f321-4be6-8ba8-6e296c561123.m4a"))
        assertFalse(safeAudioName("sample.mp4"))
    }
}

