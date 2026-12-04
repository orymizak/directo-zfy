package com.directozfy.spotify;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.online.OnlineTrack;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.protobuf.CodedInputStream;
import com.google.protobuf.CodedOutputStream;
import com.spotify.extendedmetadata.ExtendedMetadata;
import com.spotify.extendedmetadata.ExtensionKindOuterClass;
import com.spotify.metadata.Metadata;
import com.spotify.playlist4.Playlist4ApiProto;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import xyz.gianlu.librespot.core.Session;
import xyz.gianlu.librespot.metadata.PlaylistId;

/**
 * Biblioteca del usuario en Spotify (solo lectura), por los mismos servicios internos (spclient)
 * que usan los clientes oficiales. La Web API pública ({@code api.spotify.com}) no sirve: con el
 * client_id de librespot responde 429 "API rate limit exceeded" (comprobado el 04-12-2026).
 *
 * <ul>
 *   <li>Playlists: {@code /playlist/v2/user/{user}/rootlist} y {@code /playlist/v2/playlist/{id}}
 *       (igual que {@code get_rootlist}/{@code get_playlist} de librespot Rust).</li>
 *   <li>Canciones guardadas: {@code POST /collection/v2/paging}, mensaje {@code PageRequest} de
 *       {@code collection2v2.proto} (librespot Rust), conjunto "collection".</li>
 *   <li>Historial: {@code /recently-played/v3}: da álbumes/playlists reproducidos con su última
 *       canción, no un historial canción por canción.</li>
 * </ul>
 * Todas las llamadas bloquean: usar desde un hilo de fondo.
 */
public final class SpotifyLibrary {

    private static final String TAG = "SpotifyLibrary";
    private static final String SPCLIENT = "https://spclient.wg.spotify.com";
    private static final MediaType COLLECTION_PROTO = MediaType.get("application/vnd.collection-v2.spotify.proto");
    /** Pistas por petición de metadatos en lote. */
    private static final int METADATA_BATCH = 100;
    /** Tope de canciones guardadas que se leen (paginando). */
    private static final int MAX_SAVED = 2000;

    /** Una playlist de la cuenta (de la rootlist). */
    public static final class RemotePlaylist {
        @NonNull public final String uri;
        @NonNull public final String name;
        public final int length;
        /** Portada propia de la playlist; null si Spotify la compone con las de sus canciones. */
        @Nullable public final String imageUrl;

        RemotePlaylist(@NonNull String uri, @NonNull String name, int length, @Nullable String imageUrl) {
            this.uri = uri;
            this.name = name;
            this.length = length;
            this.imageUrl = imageUrl;
        }
    }

    private final Context appContext;

    public SpotifyLibrary(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
    }

    /** Sesión válida; al abrir la app puede estar aún conectándose, y si se cayó se revive. */
    @NonNull
    private Session session() throws IOException {
        return SpotifySessionManager.getInstance(appContext).requireSession(20_000L);
    }

    // ---------------- Playlists ----------------

    @NonNull
    public List<RemotePlaylist> getPlaylists() throws Exception {
        Session s = session();
        String url = SPCLIENT + "/playlist/v2/user/" + s.username()
                + "/rootlist?decorate=revision,attributes,length,owner&from=0&length=500";
        Playlist4ApiProto.SelectedListContent content;
        try (Response r = s.api().send("GET", url, null, null)) {
            content = Playlist4ApiProto.SelectedListContent.parseFrom(bodyBytes(r, "rootlist"));
        }
        List<RemotePlaylist> out = new ArrayList<>();
        Playlist4ApiProto.ListItems items = content.getContents();
        for (int i = 0; i < items.getItemsCount(); i++) {
            String uri = items.getItems(i).getUri();
            if (!uri.startsWith("spotify:playlist:")) continue; // carpetas: start-group/end-group
            String name = "";
            int length = 0;
            String image = null;
            if (i < items.getMetaItemsCount()) {
                Playlist4ApiProto.MetaItem meta = items.getMetaItems(i);
                name = meta.getAttributes().getName();
                length = meta.getLength();
                if (meta.getAttributes().hasPicture() && !meta.getAttributes().getPicture().isEmpty()) {
                    image = "https://i.scdn.co/image/" + hex(meta.getAttributes().getPicture().toByteArray());
                }
            }
            out.add(new RemotePlaylist(uri, name.isEmpty() ? uri : name, length, image));
        }
        return out;
    }

    /** Canciones de una playlist, en orden (episodios y locales de Spotify se omiten). */
    @NonNull
    public List<OnlineTrack> getPlaylistTracks(@NonNull String playlistUri) throws Exception {
        Playlist4ApiProto.SelectedListContent content = session().api().getPlaylist(PlaylistId.fromUri(playlistUri));
        List<String> uris = new ArrayList<>();
        for (Playlist4ApiProto.Item item : content.getContents().getItemsList()) {
            if (item.getUri().startsWith("spotify:track:")) uris.add(item.getUri());
        }
        return tracksFor(uris);
    }

    // ---------------- Canciones guardadas ----------------

    /** "Tus me gusta" (las más recientes primero, como en Spotify). */
    @NonNull
    public List<OnlineTrack> getSavedTracks() throws Exception {
        Session s = session();
        List<String> uris = new ArrayList<>();
        Map<String, Integer> addedAt = new HashMap<>();
        String token = "";
        do {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            CodedOutputStream co = CodedOutputStream.newInstance(bo);
            co.writeString(1, s.username());
            co.writeString(2, "collection");
            if (!token.isEmpty()) co.writeString(3, token);
            co.writeInt32(4, 300);
            co.flush();
            Headers h = new Headers.Builder()
                    .add("Accept", COLLECTION_PROTO.toString())
                    .add("Content-Encoding", "identity")
                    .build();
            byte[] body;
            try (Response r = s.api().send("POST", SPCLIENT + "/collection/v2/paging", h,
                    RequestBody.create(bo.toByteArray(), COLLECTION_PROTO))) {
                body = bodyBytes(r, "collection");
            }
            token = parsePage(body, uris, addedAt);
        } while (!token.isEmpty() && uris.size() < MAX_SAVED);
        uris.sort((a, b) -> Integer.compare(
                addedAt.getOrDefault(b, 0), addedAt.getOrDefault(a, 0)));
        return tracksFor(uris);
    }

    /** PageResponse: items (1) = CollectionItem{uri=1, added_at=2, is_removed=3}; next_page_token (2). */
    @NonNull
    private static String parsePage(@NonNull byte[] data, @NonNull List<String> uris,
                                    @NonNull Map<String, Integer> addedAt) throws IOException {
        CodedInputStream in = CodedInputStream.newInstance(data);
        String next = "";
        int tag;
        while ((tag = in.readTag()) != 0) {
            int field = tag >>> 3;
            if (field == 1) {
                CodedInputStream item = CodedInputStream.newInstance(in.readBytes().toByteArray());
                String uri = "";
                int added = 0;
                boolean removed = false;
                int t;
                while ((t = item.readTag()) != 0) {
                    switch (t >>> 3) {
                        case 1: uri = item.readString(); break;
                        case 2: added = item.readInt32(); break;
                        case 3: removed = item.readBool(); break;
                        default: item.skipField(t); break;
                    }
                }
                if (!removed && uri.startsWith("spotify:track:") && !addedAt.containsKey(uri)) {
                    uris.add(uri);
                    addedAt.put(uri, added);
                }
            } else if (field == 2) {
                next = in.readString();
            } else {
                in.skipField(tag);
            }
        }
        return next;
    }

    // ---------------- Historial ----------------

    /** Última canción de cada álbum/playlist reproducido recientemente, de lo más nuevo a lo antiguo. */
    @NonNull
    public List<OnlineTrack> getRecentTracks() throws Exception {
        Session s = session();
        String url = SPCLIENT + "/recently-played/v3/user/" + s.username()
                + "/recently-played?format=json&limit=50&filter=default,track";
        String text;
        try (Response r = s.api().send("GET", url, null, null)) {
            text = new String(bodyBytes(r, "recently-played"), java.nio.charset.StandardCharsets.UTF_8);
        }
        Set<String> uris = new LinkedHashSet<>();
        JsonElement root = JsonParser.parseString(text);
        JsonArray contexts = root.isJsonObject() && root.getAsJsonObject().has("playContexts")
                ? root.getAsJsonObject().getAsJsonArray("playContexts") : new JsonArray();
        for (JsonElement el : contexts) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String uri = null;
            if (o.has("lastPlayedTrackUri")) uri = o.get("lastPlayedTrackUri").getAsString();
            else if (o.has("uri") && o.get("uri").getAsString().startsWith("spotify:track:")) uri = o.get("uri").getAsString();
            if (uri != null && uri.startsWith("spotify:track:")) uris.add(uri);
        }
        return tracksFor(new ArrayList<>(uris));
    }

    // ---------------- Escritura: crear una playlist ----------------

    private static final MediaType PROTOBUF = MediaType.get("application/x-protobuf");
    /** Canciones por cambio al rellenar una playlist nueva. */
    private static final int ADD_BATCH = 100;

    /**
     * Crea en la cuenta una playlist privada con esas canciones y la pone arriba de la biblioteca.
     * Mismo protocolo que el cliente go-librespot de spotui (PR #78, playlist_edit_spotui.go,
     * consultado el 04-12-2026): POST /playlist/v2/playlist con ListUpdateRequest → CreateListReply;
     * el nombre va después como UPDATE_LIST_ATTRIBUTES; las canciones, como ADD; y la playlist,
     * como ADD en la rootlist. Ningún POST se reintenta: no son idempotentes (repetido tras
     * perder la respuesta crearía dos playlists o duplicaría canciones).
     *
     * @return URI de la playlist creada
     */
    @NonNull
    public String createPlaylist(@NonNull String name, @NonNull List<String> trackUris) throws Exception {
        Session s = session();
        String user = s.username();

        // 1) Crear (vacía y sin nombre: el servicio ignora los atributos de esta petición).
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        CodedOutputStream co = CodedOutputStream.newInstance(bo);
        co.writeMessage(4, changeInfo(user)); // ListUpdateRequest.info (librespot Rust)
        co.flush();
        String uri;
        try (Response r = s.api().send("POST", SPCLIENT + "/playlist/v2/playlist", writeHeaders(),
                RequestBody.create(bo.toByteArray(), PROTOBUF), 1)) {
            Playlist4ApiProto.CreateListReply reply =
                    Playlist4ApiProto.CreateListReply.parseFrom(bodyBytes(r, "crear playlist"));
            uri = reply.getUri().toStringUtf8();
        }
        if (!uri.startsWith("spotify:playlist:")) throw new IOException("crear playlist: URI inesperada");
        PlaylistId id = PlaylistId.fromUri(uri);
        String path = SPCLIENT + "/playlist/v2/playlist/" + id.id() + "/changes";

        // 2) Nombre.
        postChange(s, path, s.api().getPlaylist(id).getRevision(), Playlist4ApiProto.Op.newBuilder()
                .setKind(Playlist4ApiProto.Op.Kind.UPDATE_LIST_ATTRIBUTES)
                .setUpdateListAttributes(Playlist4ApiProto.UpdateListAttributes.newBuilder()
                        .setNewAttributes(Playlist4ApiProto.ListAttributesPartialState.newBuilder()
                                .setValues(Playlist4ApiProto.ListAttributes.newBuilder().setName(name))))
                .build());

        // 3) Canciones, por tandas, cada una contra la revisión vigente.
        for (int from = 0; from < trackUris.size(); from += ADD_BATCH) {
            Playlist4ApiProto.Add.Builder add = Playlist4ApiProto.Add.newBuilder().setFromIndex(from);
            for (String t : trackUris.subList(from, Math.min(trackUris.size(), from + ADD_BATCH))) {
                add.addItems(Playlist4ApiProto.Item.newBuilder().setUri(t));
            }
            postChange(s, path, s.api().getPlaylist(id).getRevision(), Playlist4ApiProto.Op.newBuilder()
                    .setKind(Playlist4ApiProto.Op.Kind.ADD).setAdd(add).build());
        }

        // 4) A la biblioteca (rootlist), arriba y privada.
        String rootlist = SPCLIENT + "/playlist/v2/user/" + user + "/rootlist";
        com.google.protobuf.ByteString rootRevision;
        try (Response r = s.api().send("GET", rootlist + "?decorate=revision&from=0&length=1", null, null)) {
            rootRevision = Playlist4ApiProto.SelectedListContent.parseFrom(bodyBytes(r, "rootlist")).getRevision();
        }
        postChange(s, rootlist + "/changes", rootRevision, Playlist4ApiProto.Op.newBuilder()
                .setKind(Playlist4ApiProto.Op.Kind.ADD)
                .setAdd(Playlist4ApiProto.Add.newBuilder().setFromIndex(0)
                        .addItems(Playlist4ApiProto.Item.newBuilder().setUri(uri)
                                .setAttributes(Playlist4ApiProto.ItemAttributes.newBuilder()
                                        .setTimestamp(System.currentTimeMillis())
                                        .setPublic(false))))
                .build());
        return uri;
    }

    /** Nombre y número de canciones de una playlist, para comprobar una escritura. */
    @NonNull
    public String describePlaylist(@NonNull String uri) throws Exception {
        Playlist4ApiProto.SelectedListContent c = session().api().getPlaylist(PlaylistId.fromUri(uri));
        return c.getAttributes().getName() + " (" + c.getLength() + ")";
    }

    @NonNull
    private static Playlist4ApiProto.ChangeInfo changeInfo(@NonNull String user) {
        return Playlist4ApiProto.ChangeInfo.newBuilder()
                .setUser(user)
                .setTimestamp(System.currentTimeMillis())
                .build();
    }

    @NonNull
    private static Headers writeHeaders() {
        // Sin gzip (el cliente de librespot comprime todo cuerpo sin Content-Encoding).
        return new Headers.Builder().add("Content-Encoding", "identity").build();
    }

    /** Un cambio (ListChanges con un Delta de una operación), enviado una sola vez. */
    private static void postChange(@NonNull Session s, @NonNull String url,
                                   @NonNull com.google.protobuf.ByteString baseRevision,
                                   @NonNull Playlist4ApiProto.Op op) throws Exception {
        Playlist4ApiProto.ListChanges changes = Playlist4ApiProto.ListChanges.newBuilder()
                .setBaseRevision(baseRevision)
                .addDeltas(Playlist4ApiProto.Delta.newBuilder()
                        .addOps(op)
                        .setInfo(changeInfo(s.username())))
                .build();
        try (Response r = s.api().send("POST", url, writeHeaders(),
                RequestBody.create(changes.toByteArray(), PROTOBUF), 1)) {
            if (r.code() == 409) throw new IOException("la playlist cambió mientras se editaba (409)");
            bodyBytes(r, "cambio de playlist");
        }
    }

    // ---------------- Metadatos ----------------

    /** Metadatos en lote (extended-metadata, TRACK_V4), conservando el orden de {@code uris}. */
    @NonNull
    public List<OnlineTrack> tracksFor(@NonNull List<String> uris) throws Exception {
        Session s = session();
        Map<String, OnlineTrack> found = new HashMap<>();
        for (int from = 0; from < uris.size(); from += METADATA_BATCH) {
            List<String> chunk = uris.subList(from, Math.min(uris.size(), from + METADATA_BATCH));
            ExtendedMetadata.BatchedEntityRequest.Builder req = ExtendedMetadata.BatchedEntityRequest.newBuilder();
            for (String uri : chunk) {
                req.addEntityRequest(ExtendedMetadata.EntityRequest.newBuilder()
                        .setEntityUri(uri)
                        .addQuery(ExtendedMetadata.ExtensionQuery.newBuilder()
                                .setExtensionKind(ExtensionKindOuterClass.ExtensionKind.TRACK_V4)));
            }
            ExtendedMetadata.BatchedExtensionResponse resp = s.api().getExtendedMetadata(req.build());
            for (ExtendedMetadata.EntityExtensionDataArray arr : resp.getExtendedMetadataList()) {
                for (com.spotify.extendedmetadata.EntityExtensionDataOuterClass.EntityExtensionData d : arr.getExtensionDataList()) {
                    if (d.getHeader().getStatusCode() != 200 || !d.hasExtensionData()) continue;
                    try {
                        Metadata.Track t = Metadata.Track.parseFrom(d.getExtensionData().getValue());
                        OnlineTrack ot = toOnlineTrack(d.getEntityUri(), t);
                        if (ot != null) found.put(d.getEntityUri(), ot);
                    } catch (Exception e) {
                        Log.w(TAG, "Metadatos ilegibles de " + d.getEntityUri() + ": " + e);
                    }
                }
            }
        }
        List<OnlineTrack> out = new ArrayList<>();
        for (String uri : uris) {
            OnlineTrack t = found.get(uri);
            if (t != null) out.add(t);
        }
        return out;
    }

    @Nullable
    private static OnlineTrack toOnlineTrack(@NonNull String uri, @NonNull Metadata.Track t) {
        if (!t.hasName()) return null;
        StringBuilder artists = new StringBuilder();
        for (Metadata.Artist a : t.getArtistList()) {
            if (!a.hasName()) continue;
            if (artists.length() > 0) artists.append(", ");
            artists.append(a.getName());
        }
        String image = null;
        if (t.hasAlbum() && t.getAlbum().hasCoverGroup()) {
            // DEFAULT = 300 px, como en las búsquedas (la lista de la TV).
            for (Metadata.Image img : t.getAlbum().getCoverGroup().getImageList()) {
                String url = "https://i.scdn.co/image/" + hex(img.getFileId().toByteArray());
                if (image == null || img.getSize() == Metadata.Image.Size.DEFAULT) image = url;
            }
        }
        return new OnlineTrack(SpotifySearchProvider.ID, SpotifySearchProvider.DISPLAY_NAME,
                t.getName(), artists.length() > 0 ? artists.toString() : null,
                t.getDuration(), image, uri);
    }

    @NonNull
    private static String hex(@NonNull byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    @NonNull
    private static byte[] bodyBytes(@NonNull Response r, @NonNull String what) throws IOException {
        ResponseBody b = r.body();
        if (!r.isSuccessful() || b == null) {
            throw new IOException(what + " HTTP " + r.code());
        }
        return b.bytes();
    }
}
