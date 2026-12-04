package com.directozfy.desktop;

import com.google.protobuf.ByteString;
import com.spotify.Authentication;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class DesktopPhaseBTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final class InMemoryKeyBackend implements DesktopCredentialStore.KeyBackend {
        private byte[] key;

        @Override public byte[] loadKey() { return key; }
        @Override public boolean saveKey(byte[] k) { this.key = k.clone(); return true; }
        @Override public void deleteKey() { this.key = null; }
        @Override public boolean isFallback() { return false; }
    }

    @Test
    public void credentialStoreEncryptsAndDecryptsWithoutPlaintext() throws Exception {
        Path dir = tmp.newFolder("creds").toPath();
        DesktopCredentialStore store = new DesktopCredentialStore(dir, new InMemoryKeyBackend());
        assertFalse(store.hasCredentials());

        Authentication.LoginCredentials original = Authentication.LoginCredentials.newBuilder()
                .setUsername("alice_test")
                .setTyp(Authentication.AuthenticationType.AUTHENTICATION_STORED_SPOTIFY_CREDENTIALS)
                .setAuthData(ByteString.copyFromUtf8("super-secret-token-data"))
                .build();
        store.saveCredentials(original);
        assertTrue(store.hasCredentials());
        assertEquals("alice_test", store.getSavedUsername());

        // Verificar que en disco no aparece texto plano
        byte[] onDisk = Files.readAllBytes(dir.resolve("credentials.enc"));
        String rawStr = new String(onDisk, StandardCharsets.ISO_8859_1);
        assertFalse(rawStr.contains("alice_test"));
        assertFalse(rawStr.contains("super-secret-token-data"));

        Authentication.LoginCredentials loaded = store.loadCredentials();
        assertNotNull(loaded);
        assertEquals("alice_test", loaded.getUsername());
        assertEquals("super-secret-token-data", loaded.getAuthData().toStringUtf8());

        store.clear();
        assertFalse(store.hasCredentials());
        assertNull(store.loadCredentials());
    }

    @Test
    public void settingsDefaultsMatchPlanDecisions() throws Exception {
        Path file = tmp.newFile("settings.json").toPath();
        Files.deleteIfExists(file);
        DesktopSettings settings = new DesktopSettings(new JsonKeyValueStore(file));

        assertFalse("Online debe estar desactivado por defecto", settings.isOnlineEnabled());
        assertEquals("ogg", settings.getDownloadFormat());
        assertTrue(settings.getLibraryFolders().isEmpty());

        Path musicDir = tmp.newFolder("music").toPath();
        settings.addLibraryFolder(musicDir);
        settings.setOnlineEnabled(true);
        settings.setDownloadFormat("flac");

        // Recargar desde disco
        DesktopSettings reloaded = new DesktopSettings(new JsonKeyValueStore(file));
        assertTrue(reloaded.isOnlineEnabled());
        assertEquals("flac", reloaded.getDownloadFormat());
        assertEquals(1, reloaded.getLibraryFolders().size());
    }

    @Test
    public void scannerReadsId3v2OggVorbisAndFilenameFallback() throws Exception {
        Path dir = tmp.newFolder("lib").toPath();

        // 1) Archivo fallback por nombre
        Files.write(dir.resolve("Soda Stereo - De Musica Ligera.m4a"), new byte[]{0, 1, 2});

        // 2) MP3 mínimo con cabecera ID3v2.3 (TIT2 + TPE1 + TALB)
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        writeId3Frame(frames, "TIT2", "Bohemian Rhapsody");
        writeId3Frame(frames, "TPE1", "Queen");
        writeId3Frame(frames, "TALB", "A Night at the Opera");
        byte[] frameBytes = frames.toByteArray();
        byte[] id3 = new byte[10 + frameBytes.length];
        id3[0] = 'I'; id3[1] = 'D'; id3[2] = '3'; id3[3] = 3;
        id3[6] = (byte) ((frameBytes.length >> 21) & 0x7F);
        id3[7] = (byte) ((frameBytes.length >> 14) & 0x7F);
        id3[8] = (byte) ((frameBytes.length >> 7) & 0x7F);
        id3[9] = (byte) (frameBytes.length & 0x7F);
        System.arraycopy(frameBytes, 0, id3, 10, frameBytes.length);
        Files.write(dir.resolve("track01.mp3"), id3);

        // 3) Ogg Vorbis mínimo con comentarios Vorbis
        ByteArrayOutputStream ogg = new ByteArrayOutputStream();
        ogg.write(new byte[]{3, 'v', 'o', 'r', 'b', 'i', 's'});
        writeLeInt(ogg, 4); ogg.write("test".getBytes(StandardCharsets.UTF_8));
        writeLeInt(ogg, 2);
        String c1 = "TITLE=Clair de Lune";
        String c2 = "ARTIST=Claude Debussy";
        writeLeInt(ogg, c1.length()); ogg.write(c1.getBytes(StandardCharsets.UTF_8));
        writeLeInt(ogg, c2.length()); ogg.write(c2.getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("debussy.ogg"), ogg.toByteArray());

        List<LocalTrack> tracks = LocalLibraryScanner.scan(Collections.singletonList(dir));
        assertEquals(3, tracks.size());
        // Ordenados alfabéticamente por título
        assertEquals("Bohemian Rhapsody", tracks.get(0).title);
        assertEquals("Queen", tracks.get(0).artist);
        assertEquals("A Night at the Opera", tracks.get(0).album);

        assertEquals("Clair de Lune", tracks.get(1).title);
        assertEquals("Claude Debussy", tracks.get(1).artist);

        assertEquals("De Musica Ligera", tracks.get(2).title);
        assertEquals("Soda Stereo", tracks.get(2).artist);
    }

    private static void writeId3Frame(ByteArrayOutputStream out, String id, String value) throws Exception {
        byte[] text = value.getBytes(StandardCharsets.UTF_8);
        int size = 1 + text.length;
        out.write(id.getBytes(StandardCharsets.US_ASCII));
        out.write((size >> 24) & 0xFF);
        out.write((size >> 16) & 0xFF);
        out.write((size >> 8) & 0xFF);
        out.write(size & 0xFF);
        out.write(0); out.write(0); // flags
        out.write(3); // UTF-8
        out.write(text);
    }

    private static void writeLeInt(ByteArrayOutputStream out, int v) throws Exception {
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array());
    }
}
