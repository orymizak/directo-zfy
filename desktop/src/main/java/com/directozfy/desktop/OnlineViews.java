package com.directozfy.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.directozfy.core.data.DownloadQueue;
import com.directozfy.core.data.FavoritesStore;
import com.directozfy.core.data.PlaylistStore;
import com.directozfy.core.online.OnlineTrack;
import com.directozfy.core.online.SearchThrottle;
import com.directozfy.core.spotify.RateLimitedException;
import com.directozfy.core.spotify.SessionUnavailableException;
import com.directozfy.core.spotify.SpotifyLibrary;
import com.directozfy.core.spotify.SpotifySearchProvider;
import com.directozfy.core.util.Log;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Vistas online del escritorio: Buscar online ({@link SpotifySearchProvider}) y biblioteca remota
 * de Spotify ({@link SpotifyLibrary}: Favoritos, Playlists e Historial), con descarga individual y
 * de playlists remotas (creando/actualizando la copia local vinculada por {@code sourceUri}).
 */
public final class OnlineViews {

    private static final String TAG = "OnlineViews";

    public interface DownloadCallbacks {
        void onDownloadTrack(@NonNull OnlineTrack track);
        void onDownloadPlaylistTracks(@NonNull String playlistName, @NonNull List<OnlineTrack> tracks);
        void onNotice(@NonNull String message);
    }

    private final DesktopSession session;
    private final DesktopSettings settings;
    private final LocalLibrary library;
    private final PlayerController player;
    private final DesktopDownloader downloader;
    private final SpotifySearchProvider searchProvider;
    private final SpotifyLibrary spotifyLibrary;
    private final Consumer<FavoritesStore.Entry> onAddToPlaylist;
    private final Runnable onNavigateRefresh;
    private final DownloadCallbacks downloadCallbacks;

    private final ExecutorService netExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-online");
        t.setDaemon(true);
        return t;
    });

    // Estado de búsqueda
    private String lastQuery = "";
    private final List<OnlineTrack> searchResults = new ArrayList<>();
    private int searchOffset = 0;
    private boolean searchHasMore = false;
    private boolean searchLoading = false;
    @Nullable private String searchError = null;

    // Caché en memoria de biblioteca remota
    @Nullable private List<OnlineTrack> remoteFavorites = null;
    @Nullable private List<SpotifyLibrary.RemotePlaylist> remotePlaylists = null;
    @Nullable private List<OnlineTrack> remoteHistory = null;
    @Nullable private SpotifyLibrary.RemotePlaylist openRemotePlaylist = null;
    @Nullable private List<OnlineTrack> openRemotePlaylistTracks = null;

    public OnlineViews(@NonNull DesktopSession session,
                       @NonNull DesktopSettings settings,
                       @NonNull LocalLibrary library,
                       @NonNull PlayerController player,
                       @NonNull DesktopDownloader downloader,
                       @NonNull Consumer<FavoritesStore.Entry> onAddToPlaylist,
                       @NonNull Runnable onNavigateRefresh,
                       @NonNull DownloadCallbacks downloadCallbacks) {
        this.session = session;
        this.settings = settings;
        this.library = library;
        this.player = player;
        this.downloader = downloader;
        this.searchProvider = new SpotifySearchProvider(session);
        this.spotifyLibrary = new SpotifyLibrary(session);
        this.onAddToPlaylist = onAddToPlaylist;
        this.onNavigateRefresh = onNavigateRefresh;
        this.downloadCallbacks = downloadCallbacks;
    }

    public void shutdown() {
        netExec.shutdownNow();
    }

    public void resetOpenRemotePlaylist() {
        openRemotePlaylist = null;
        openRemotePlaylistTracks = null;
    }

    // ------------------------------------------------------------------------ Buscar online

    @NonNull
    public Node buildSearchView() {
        TextField queryField = new TextField(lastQuery);
        queryField.setPromptText(I18n.t("online_search_hint"));
        queryField.getStyleClass().add("search-field");
        HBox.setHgrow(queryField, Priority.ALWAYS);

        Button clearBtn = new Button();
        clearBtn.setGraphic(Icons.of(Icons.CLOSE, 17));
        clearBtn.getStyleClass().add("search-icon-btn");
        clearBtn.setTooltip(new Tooltip(I18n.t("search_clear")));
        clearBtn.setVisible(!lastQuery.isEmpty());
        clearBtn.setManaged(!lastQuery.isEmpty());
        queryField.textProperty().addListener((o, ov, nv) -> {
            boolean has = nv != null && !nv.isEmpty();
            clearBtn.setVisible(has);
            clearBtn.setManaged(has);
        });
        clearBtn.setOnAction(e -> {
            queryField.clear();
            lastQuery = "";
            searchResults.clear();
            searchError = null;
            onNavigateRefresh.run();
        });

        Button searchBtn = new Button();
        searchBtn.setGraphic(Icons.of(Icons.SEARCH, 18));
        searchBtn.getStyleClass().add("search-icon-btn");
        searchBtn.setTooltip(new Tooltip(I18n.t("online_search_action")));
        searchBtn.setOnAction(e -> startSearch(queryField.getText(), false));
        queryField.setOnAction(e -> startSearch(queryField.getText(), false));

        HBox searchBar = new HBox(4, queryField, clearBtn, searchBtn);
        searchBar.getStyleClass().add("search-bar");

        if (!session.hasCredentials() && !session.isConnected()) {
            return new VBox(searchBar, Metro.status(I18n.t("remote_login_required")));
        }

        VBox body = new VBox();
        body.getStyleClass().add("list-container");
        if (searchError != null) {
            Label err = new Label(searchError);
            err.getStyleClass().add("warning-text");
            err.setPadding(new Insets(4, 4, 8, 4));
            err.setWrapText(true);
            body.getChildren().add(err);
        }

        if (searchLoading && searchResults.isEmpty()) {
            return new VBox(searchBar, Metro.loading(I18n.t("searching_online")));
        }

        if (lastQuery.isEmpty()) {
            return new VBox(searchBar, Metro.status(I18n.t("online_search_prompt")));
        }

        if (searchResults.isEmpty()) {
            return new VBox(searchBar, Metro.status(I18n.t("online_search_empty", lastQuery)));
        }

        List<PlayableTrack> queueSnapshot = toPlayableList(searchResults);
        for (int i = 0; i < searchResults.size(); i++) {
            body.getChildren().add(buildOnlineTrackRow(searchResults.get(i), queueSnapshot, i));
        }

        if (searchHasMore) {
            Button moreBtn = new Button(searchLoading ? I18n.t("online_more_loading") : I18n.t("online_more"));
            moreBtn.setDisable(searchLoading);
            moreBtn.setOnAction(e -> startSearch(lastQuery, true));
            HBox moreBox = new HBox(moreBtn);
            moreBox.setAlignment(Pos.CENTER);
            moreBox.setPadding(new Insets(14, 0, 18, 0));
            body.getChildren().add(moreBox);
        }

        return wrapScroll(searchBar, body);
    }

    private void startSearch(@Nullable String rawQuery, boolean loadMore) {
        String q = rawQuery == null ? "" : rawQuery.trim();
        if (q.isEmpty()) {
            searchError = I18n.t("online_empty_query");
            onNavigateRefresh.run();
            return;
        }
        long waitMs = SearchThrottle.get().waitMs();
        if (waitMs > 0) {
            int sec = (int) Math.max(1, (waitMs + 999) / 1000);
            searchError = SearchThrottle.get().isLimited()
                    ? I18n.t("online_search_limited_retry", sec)
                    : I18n.t("online_search_paced", sec);
            onNavigateRefresh.run();
            return;
        }
        if (!loadMore) {
            lastQuery = q;
            searchResults.clear();
            searchOffset = 0;
            searchHasMore = false;
        }
        searchLoading = true;
        searchError = null;
        final int offset = searchOffset;
        onNavigateRefresh.run();

        netExec.execute(() -> {
            try {
                List<OnlineTrack> page = searchProvider.search(q, offset);
                Platform.runLater(() -> {
                    searchLoading = false;
                    searchResults.addAll(page);
                    searchOffset = offset + page.size();
                    searchHasMore = page.size() >= SearchThrottle.PAGE_SIZE;
                    onNavigateRefresh.run();
                });
            } catch (RateLimitedException e) {
                Platform.runLater(() -> {
                    searchLoading = false;
                    searchError = I18n.t("online_search_limited_retry", e.retryAfterSeconds);
                    onNavigateRefresh.run();
                });
            } catch (SessionUnavailableException e) {
                Platform.runLater(() -> {
                    searchLoading = false;
                    searchError = I18n.t("online_session_unavailable");
                    onNavigateRefresh.run();
                });
            } catch (Exception e) {
                Log.w(TAG, "Error buscando en Spotify", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                Platform.runLater(() -> {
                    searchLoading = false;
                    searchError = I18n.t("online_search_error", msg);
                    onNavigateRefresh.run();
                });
            }
        });
    }

    // ------------------------------------------------------------------------ Biblioteca remota

    @NonNull
    public Node buildRemoteFavoritesView() {
        return buildRemoteTrackListView(
                I18n.t("favorites"),
                null,
                I18n.t("remote_favorites_empty"),
                remoteFavorites,
                () -> {
                    remoteFavorites = null;
                    onNavigateRefresh.run();
                },
                list -> remoteFavorites = list,
                spotifyLibrary::getSavedTracks
        );
    }

    @NonNull
    public Node buildRemoteHistoryView() {
        return buildRemoteTrackListView(
                I18n.t("history"),
                I18n.t("remote_history_hint"),
                I18n.t("remote_history_empty"),
                remoteHistory,
                () -> {
                    remoteHistory = null;
                    onNavigateRefresh.run();
                },
                list -> remoteHistory = list,
                spotifyLibrary::getRecentTracks
        );
    }

    @NonNull
    public Node buildRemotePlaylistsView() {
        if (!session.hasCredentials() && !session.isConnected()) {
            return loginRequiredView(I18n.t("playlists"));
        }
        if (openRemotePlaylist != null) {
            return buildRemotePlaylistDetailView(openRemotePlaylist);
        }

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button refreshBtn = new Button(I18n.t("remote_refresh"));
        refreshBtn.setGraphic(Icons.of(Icons.REFRESH, 16));
        refreshBtn.setOnAction(e -> {
            remotePlaylists = null;
            onNavigateRefresh.run();
        });
        HBox header = new HBox(10, sp, refreshBtn);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("content-header");

        if (remotePlaylists == null) {
            VBox container = new VBox(header, Metro.loading(I18n.t("remote_loading")));
            netExec.execute(() -> {
                try {
                    List<SpotifyLibrary.RemotePlaylist> pls = spotifyLibrary.getPlaylists();
                    Platform.runLater(() -> {
                        remotePlaylists = pls;
                        onNavigateRefresh.run();
                    });
                } catch (Exception e) {
                    Log.w(TAG, "Error cargando playlists remotas", e);
                    String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    Platform.runLater(() -> container.getChildren().set(1, Metro.status(I18n.t("remote_error", msg))));
                }
            });
            return container;
        }

        if (remotePlaylists.isEmpty()) {
            return new VBox(header, Metro.status(I18n.t("remote_playlists_empty")));
        }

        VBox list = new VBox();
        list.getStyleClass().add("list-container");
        boolean dlEnabled = settings.isDownloadsEnabled();
        for (int i = 0; i < remotePlaylists.size(); i++) {
            SpotifyLibrary.RemotePlaylist pl = remotePlaylists.get(i);
            Rows.Row row = Rows.row(i, pl.name, I18n.t("playlist_songs_count", pl.length), null,
                    Rows.urlThumb(pl.imageUrl, Icons.PLAYLIST),
                    () -> {
                        openRemotePlaylist = pl;
                        openRemotePlaylistTracks = null;
                        onNavigateRefresh.run();
                    }, null);
            if (dlEnabled) {
                boolean linked = library.playlists().findBySource(pl.uri) != null;
                row.add(Rows.button(linked ? Icons.CHECK : Icons.DOWNLOAD,
                        linked ? Icons.COLOR_ACCENT : Icons.COLOR_TEXT,
                        I18n.t("desktop_playlist_download"),
                        () -> downloadRemotePlaylist(pl, null)));
            }
            list.getChildren().add(row.root);
        }
        return wrapScroll(header, list);
    }

    @NonNull
    private Node buildRemotePlaylistDetailView(@NonNull SpotifyLibrary.RemotePlaylist pl) {
        Button backBtn = new Button(I18n.t("playlists"));
        backBtn.setGraphic(Icons.of(Icons.BACK, 17));
        backBtn.setOnAction(e -> {
            openRemotePlaylist = null;
            openRemotePlaylistTracks = null;
            onNavigateRefresh.run();
        });
        Label title = new Label(pl.name);
        title.getStyleClass().add("content-title-inline");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);

        HBox header = new HBox(12, backBtn, title, sp);
        if (settings.isDownloadsEnabled()) {
            Button dlBtn = new Button(I18n.t("desktop_playlist_download"));
            dlBtn.setGraphic(Icons.of(Icons.DOWNLOAD, 16));
            dlBtn.setOnAction(e -> downloadRemotePlaylist(pl, openRemotePlaylistTracks));
            header.getChildren().add(dlBtn);
        }
        Button refreshBtn = new Button(I18n.t("remote_refresh"));
        refreshBtn.setGraphic(Icons.of(Icons.REFRESH, 16));
        refreshBtn.setOnAction(e -> {
            openRemotePlaylistTracks = null;
            onNavigateRefresh.run();
        });
        header.getChildren().add(refreshBtn);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("content-header");

        if (openRemotePlaylistTracks == null) {
            VBox container = new VBox(header, Metro.loading(I18n.t("remote_loading")));
            final String targetUri = pl.uri;
            netExec.execute(() -> {
                try {
                    List<OnlineTrack> tracks = spotifyLibrary.getPlaylistTracks(targetUri);
                    Platform.runLater(() -> {
                        if (openRemotePlaylist != null && targetUri.equals(openRemotePlaylist.uri)) {
                            openRemotePlaylistTracks = tracks;
                            onNavigateRefresh.run();
                        }
                    });
                } catch (Exception e) {
                    Log.w(TAG, "Error cargando playlist remota " + targetUri, e);
                    String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    Platform.runLater(() -> container.getChildren().set(1, Metro.status(I18n.t("remote_error", msg))));
                }
            });
            return container;
        }

        if (openRemotePlaylistTracks.isEmpty()) {
            return new VBox(header, Metro.status(I18n.t("remote_favorites_empty")));
        }

        VBox list = new VBox();
        list.getStyleClass().add("list-container");
        List<PlayableTrack> queueSnapshot = toPlayableList(openRemotePlaylistTracks);
        for (int i = 0; i < openRemotePlaylistTracks.size(); i++) {
            list.getChildren().add(buildOnlineTrackRow(openRemotePlaylistTracks.get(i), queueSnapshot, i));
        }
        return wrapScroll(header, list);
    }

    /**
     * Descarga una playlist remota de Spotify: crea o actualiza su copia local vinculada por
     * {@code sourceUri} ({@link PlaylistStore#upsertFromRemote}) y encola las canciones que falten.
     */
    private void downloadRemotePlaylist(@NonNull SpotifyLibrary.RemotePlaylist pl,
                                        @Nullable List<OnlineTrack> cachedTracks) {
        if (cachedTracks != null) {
            upsertAndEnqueueRemotePlaylist(pl, cachedTracks);
            return;
        }
        downloadCallbacks.onNotice(I18n.t("remote_loading"));
        netExec.execute(() -> {
            try {
                List<OnlineTrack> tracks = spotifyLibrary.getPlaylistTracks(pl.uri);
                Platform.runLater(() -> upsertAndEnqueueRemotePlaylist(pl, tracks));
            } catch (Exception e) {
                Log.w(TAG, "Error cargando playlist remota para descargar " + pl.uri, e);
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                Platform.runLater(() -> downloadCallbacks.onNotice(I18n.t("remote_error", msg)));
            }
        });
    }

    private void upsertAndEnqueueRemotePlaylist(@NonNull SpotifyLibrary.RemotePlaylist pl,
                                                @NonNull List<OnlineTrack> tracks) {
        PlaylistStore.Playlist local = saveLinkedLocalPlaylist(
                library.playlists(), pl.uri, pl.name, pl.imageUrl, tracks);
        downloadCallbacks.onNotice(I18n.t("playlist_saved_local", local.name));
        downloadCallbacks.onDownloadPlaylistTracks(local.name, tracks);
        onNavigateRefresh.run();
    }

    /** Crea o actualiza la copia local vinculada por {@code sourceUri} a partir de una playlist remota. */
    @NonNull
    static PlaylistStore.Playlist saveLinkedLocalPlaylist(@NonNull PlaylistStore store,
                                                          @NonNull String remoteUri,
                                                          @NonNull String remoteName,
                                                          @Nullable String remoteImageUrl,
                                                          @NonNull List<OnlineTrack> tracks) {
        PlaylistStore.Playlist remote = PlaylistStore.Playlist.remote(
                remoteUri, remoteName, tracks.size(), remoteImageUrl);
        for (OnlineTrack t : tracks) {
            remote.entries.add(PlayableTrack.fromOnline(t).toFavoriteEntry());
        }
        return store.upsertFromRemote(remote);
    }

    @FunctionalInterface
    private interface TrackLoader {
        @NonNull List<OnlineTrack> load() throws Exception;
    }

    @NonNull
    private Node buildRemoteTrackListView(@NonNull String titleText,
                                          @Nullable String subtitleText,
                                          @NonNull String emptyText,
                                          @Nullable List<OnlineTrack> cached,
                                          @NonNull Runnable onRefresh,
                                          @NonNull Consumer<List<OnlineTrack>> onLoaded,
                                          @NonNull TrackLoader loader) {
        if (!session.hasCredentials() && !session.isConnected()) {
            return loginRequiredView(titleText);
        }

        HBox header = new HBox(10);
        if (subtitleText != null && !subtitleText.isEmpty()) {
            Label sub = new Label(subtitleText);
            sub.getStyleClass().add("content-subtitle");
            header.getChildren().add(sub);
        }
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button refreshBtn = new Button(I18n.t("remote_refresh"));
        refreshBtn.setGraphic(Icons.of(Icons.REFRESH, 16));
        refreshBtn.setOnAction(e -> onRefresh.run());

        header.getChildren().addAll(sp, refreshBtn);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("content-header");

        if (cached == null) {
            VBox container = new VBox(header, Metro.loading(I18n.t("remote_loading")));
            netExec.execute(() -> {
                try {
                    List<OnlineTrack> loaded = loader.load();
                    Platform.runLater(() -> {
                        onLoaded.accept(loaded);
                        onNavigateRefresh.run();
                    });
                } catch (Exception e) {
                    Log.w(TAG, "Error cargando sección remota", e);
                    String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    Platform.runLater(() -> container.getChildren().set(1, Metro.status(I18n.t("remote_error", msg))));
                }
            });
            return container;
        }

        if (cached.isEmpty()) {
            return new VBox(header, Metro.status(emptyText));
        }

        VBox list = new VBox();
        list.getStyleClass().add("list-container");
        List<PlayableTrack> queueSnapshot = toPlayableList(cached);
        for (int i = 0; i < cached.size(); i++) {
            list.getChildren().add(buildOnlineTrackRow(cached.get(i), queueSnapshot, i));
        }
        return wrapScroll(header, list);
    }

    @NonNull
    private Node buildOnlineTrackRow(@NonNull OnlineTrack track,
                                     @NonNull List<PlayableTrack> queueSnapshot,
                                     int index) {
        PlayableTrack playable = queueSnapshot.get(index);
        Runnable openMore = () -> showOnlineTrackOptions(track, playable);

        PlayableTrack cur = player.getCurrentTrack();
        boolean playing = cur != null && cur.uri.equals(playable.uri);

        Rows.Row row = Rows.row(index, track.title,
                        track.artistOrChannel.isEmpty() ? I18n.t("desktop_unknown_artist") : track.artistOrChannel,
                        LocalTrack.formatDuration(track.durationMs),
                        Rows.trackThumb(playable),
                        () -> player.playQueue(queueSnapshot, index),
                        openMore)
                .playing(playing);

        boolean isFav = library.favorites().isFavorite(track.pageUrl);
        Button favBtn = Rows.button(isFav ? Icons.STAR : Icons.STAR_OUTLINE,
                isFav ? Icons.COLOR_FAVORITE : Icons.COLOR_TEXT2,
                I18n.t("favorite_action"), () -> {
                    library.favorites().toggle(playable.toFavoriteEntry());
                    onNavigateRefresh.run();
                });
        row.add(favBtn);

        boolean downloaded = downloader.isDownloaded(track.title, track.artistOrChannel);
        boolean active = DownloadQueue.isActive(track.pageUrl);
        if (settings.isDownloadsEnabled() || downloaded || active) {
            row.add(Rows.button(downloaded ? Icons.CHECK : Icons.DOWNLOAD,
                    active ? Icons.COLOR_WARN : (downloaded ? Icons.COLOR_ACCENT : Icons.COLOR_TEXT),
                    I18n.t(downloaded ? "download_on_device" : "download"),
                    () -> downloadCallbacks.onDownloadTrack(track)));
        }

        row.add(Rows.button(Icons.MORE, Icons.COLOR_TEXT, I18n.t("menu_more"), openMore));
        return row.root;
    }

    private void showOnlineTrackOptions(@NonNull OnlineTrack track, @NonNull PlayableTrack playable) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(I18n.t("menu_play_next"));
        actions.add(() -> {
            player.playNext(playable);
            downloadCallbacks.onNotice(I18n.t("menu_play_next"));
        });
        labels.add(I18n.t("menu_add_queue"));
        actions.add(() -> {
            player.addToQueue(playable);
            downloadCallbacks.onNotice(I18n.t("menu_add_queue"));
        });
        PlaylistStore.Playlist last = library.playlists().getLastUsed();
        if (last != null) {
            labels.add(I18n.t("menu_add_to_last", last.name));
            actions.add(() -> {
                boolean added = library.playlists().add(last.id, playable.toFavoriteEntry());
                library.playlists().setLastUsed(last.id);
                downloadCallbacks.onNotice(I18n.t(added ? "playlist_added" : "playlist_already", last.name));
            });
        }
        labels.add(I18n.t("menu_add_playlist"));
        actions.add(() -> onAddToPlaylist.accept(playable.toFavoriteEntry()));
        if (settings.isDownloadsEnabled()) {
            labels.add(I18n.t("menu_download"));
            actions.add(() -> downloadCallbacks.onDownloadTrack(track));
        }
        Metro.list(track.title)
                .items(labels)
                .onPick(i -> actions.get(i).run())
                .show();
    }

    @NonNull
    private static Node loginRequiredView(@NonNull String titleText) {
        return Metro.status(I18n.t("remote_login_required"));
    }

    @NonNull
    private static List<PlayableTrack> toPlayableList(@NonNull List<OnlineTrack> tracks) {
        List<PlayableTrack> out = new ArrayList<>(tracks.size());
        for (OnlineTrack t : tracks) out.add(PlayableTrack.fromOnline(t));
        return out;
    }

    @NonNull
    private static Node wrapScroll(@NonNull Node header, @NonNull Node content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("content-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);
        return new VBox(header, scroll);
    }
}
