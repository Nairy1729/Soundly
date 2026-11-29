package com.soundly.audiostickers

import org.junit.Assert.*
import org.junit.Test

class ReelImportTest {
    @Test fun canonicalizesOnlyPermalinks() {
        assertEquals("https://www.instagram.com/reel/Example_1/",
            canonicalReel("https://m.instagram.com/reels/Example_1?igsh=example"))
        assertNull(canonicalReel("https://instagram.com.attacker.example/reel/Example/"))
        assertNull(canonicalReel("https://www.instagram.com/reels/audio/123/"))
        assertNull(canonicalReel("https://www.instagram.com@localhost/reel/Example/"))
    }

    @Test fun prioritizesVerifiedNamesAndHandlesMissingMetadata() {
        assertEquals("Title — Artist", reelName("ABC", "Title", "Artist", "Caption", "creator"))
        assertEquals("Caption", reelName("ABC", null, null, "Caption #reels https://example.org/", "creator"))
        assertEquals("creator · ABC", reelName("ABC", null, null, "#reels", "creator"))
        assertEquals("Instagram Reel ABC", reelName("ABC", null, null, null, null))
    }
}

