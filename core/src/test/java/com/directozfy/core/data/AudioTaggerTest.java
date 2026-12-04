package com.directozfy.core.data;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class AudioTaggerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void mp3_getsId3v2Header_andKeepsAudio() throws Exception {
        byte[] audio = new byte[]{(byte) 0xFF, (byte) 0xFB, (byte) 0x90, 0, 1, 2, 3, 4};
        File in = tmp.newFile("a.mp3");
        Files.write(in.toPath(), audio);
        File out = tmp.newFile("out.mp3");
        assertTrue(AudioTagger.tag(in, out, "Título", "Artista", null));
        byte[] res = Files.readAllBytes(out.toPath());
        assertEquals("ID3", new String(res, 0, 3, StandardCharsets.ISO_8859_1));
        assertEquals(3, res[3]);
        assertArrayEquals(audio, Arrays.copyOfRange(res, res.length - audio.length, res.length));
        assertTrue(new String(res, StandardCharsets.ISO_8859_1).contains("TIT2"));
        assertTrue(new String(res, StandardCharsets.ISO_8859_1).contains("TPE1"));
    }

    @Test
    public void unsupportedFormat_isNotTouched() throws Exception {
        File in = tmp.newFile("a.ogg");
        Files.write(in.toPath(), new byte[]{1, 2, 3});
        assertFalse(AudioTagger.tag(in, tmp.newFile("o.ogg"), "t", "a", null));
    }
}
