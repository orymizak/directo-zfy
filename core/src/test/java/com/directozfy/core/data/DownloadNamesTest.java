package com.directozfy.core.data;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class DownloadNamesTest {

    @Test
    public void parseDownloadName_cutsAtFirstSeparator() {
        assertArrayEquals(new String[]{"Song - Remastered 2011", "Artist"},
                DownloadNames.parseDownloadName("Artist - Song - Remastered 2011"));
    }

    @Test
    public void parseDownloadName_withoutArtist() {
        assertArrayEquals(new String[]{"Only title", ""}, DownloadNames.parseDownloadName("  Only title "));
        assertArrayEquals(new String[]{"- x", ""}, DownloadNames.parseDownloadName("- x"));
    }

    @Test
    public void sanitizeFileName_replacesReservedAndTrims() {
        assertEquals("a_b_c_d_e_f_g_h_i", DownloadNames.sanitizeFileName("a/b\\c:d*e?f\"g<h>i"));
        assertEquals("audio", DownloadNames.sanitizeFileName("   "));
        assertEquals("a b", DownloadNames.sanitizeFileName("a    b"));
        assertEquals(120, DownloadNames.sanitizeFileName("x".repeat(300)).length());
    }

    @Test
    public void guessExtension_fromFormatThenUrl() {
        assertEquals("ogg", DownloadNames.guessExtension("OGG_VORBIS", "http://x/y"));
        assertEquals("m4a", DownloadNames.guessExtension("aac", "http://x/y"));
        assertEquals("flac", DownloadNames.guessExtension(null, "http://x/y/z.FLAC?token=1"));
        assertEquals("m4a", DownloadNames.guessExtension(null, "http://x/y"));
    }
}
