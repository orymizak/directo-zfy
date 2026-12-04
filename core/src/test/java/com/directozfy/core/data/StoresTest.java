package com.directozfy.core.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import org.junit.Test;

public class StoresTest {

    private static FavoritesStore.Entry entry(String key) {
        return new FavoritesStore.Entry(key, "t " + key, "a", "al", "local", null, 1000L);
    }

    @Test
    public void favorites_toggleAndPersist() {
        MemoryStore mem = new MemoryStore();
        FavoritesStore f = new FavoritesStore(mem);
        assertTrue(f.toggle(entry("k1")));
        assertTrue(f.isFavorite("k1"));
        assertEquals(1, new FavoritesStore(mem).getCount());
        assertFalse(f.toggle(entry("k1")));
        assertEquals(0, new FavoritesStore(mem).getCount());
    }

    @Test
    public void playlists_createAddRenameDelete() {
        MemoryStore mem = new MemoryStore();
        PlaylistStore p = new PlaylistStore(mem);
        PlaylistStore.Playlist pl = p.create("  Mix ");
        assertEquals("Mix", pl.name);
        assertTrue(p.add(pl.id, entry("k1")));
        assertFalse("sin duplicados", p.add(pl.id, entry("k1")));
        p.rename(pl.id, "Nuevo");
        PlaylistStore reloaded = new PlaylistStore(mem);
        assertEquals("Nuevo", reloaded.get(pl.id).name);
        assertEquals(1, reloaded.get(pl.id).entries.size());
        reloaded.delete(pl.id);
        assertNull(new PlaylistStore(mem).get(pl.id));
    }

    @Test
    public void playlists_upsertFromRemoteKeepsSameCopy() {
        PlaylistStore p = new PlaylistStore(new MemoryStore());
        PlaylistStore.Playlist remote = PlaylistStore.Playlist.remote("spotify:playlist:abc", "Remota", 2, null);
        remote.entries.add(entry("spotify:track:1"));
        PlaylistStore.Playlist first = p.upsertFromRemote(remote);
        assertEquals("spotify:playlist:abc", first.sourceUri);
        remote.entries.add(entry("spotify:track:2"));
        PlaylistStore.Playlist second = p.upsertFromRemote(remote);
        assertEquals(first.id, second.id);
        assertEquals(2, second.entries.size());
        assertEquals(1, p.getAll().size());
        assertNotNull(p.findBySource("spotify:playlist:abc"));
    }

    @Test
    public void history_movesRepeatedToFrontAndTrims() {
        MemoryStore mem = new MemoryStore();
        HistoryStore h = new HistoryStore(mem);
        h.recordPlay("a", "x", "", "u1");
        h.recordPlay("b", "x", "", "u2");
        h.recordPlay("a", "x", "", "u1");
        assertEquals(2, h.getCount());
        assertEquals("u1", h.getAll().get(0).uri);
        for (int i = 0; i < 250; i++) h.recordPlay("t" + i, "x", "", "uri" + i);
        assertEquals(200, new HistoryStore(mem).getCount());
        h.clear();
        assertEquals(0, new HistoryStore(mem).getCount());
        assertTrue(Collections.emptyList().equals(new HistoryStore(mem).getAll()));
    }
}
