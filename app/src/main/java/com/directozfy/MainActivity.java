package com.directozfy;

import com.directozfy.core.online.SearchThrottle;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;
import androidx.media3.common.Player;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.directozfy.data.DownloadHelper;
import com.directozfy.data.FavoritesManager;
import com.directozfy.data.HistoryManager;
import com.directozfy.data.PlaylistManager;
import com.directozfy.data.SearchHistoryStore;
import com.directozfy.data.SessionStore;
import com.directozfy.library.LibraryScanner;
import com.directozfy.library.UsbStorageHelper;
import com.directozfy.metadata.MetadataRepository;
import com.directozfy.model.Song;
import com.directozfy.core.online.ExtractedSource;
import com.directozfy.online.OnlineSearchCoordinator;
import com.directozfy.core.online.OnlineSourceExtractor;
import com.directozfy.core.online.OnlineTrack;
import com.directozfy.player.PlayerController;
import com.directozfy.settings.AppSettings;
import com.directozfy.settings.SettingsActivity;
import com.directozfy.ui.Hud;
import com.directozfy.ui.Notice;
import com.directozfy.ui.OnlineTrackAdapter;
import com.directozfy.ui.PassThroughEditText;
import com.directozfy.ui.PlaylistAdapter;
import com.directozfy.ui.SongAdapter;
import com.directozfy.ui.ThumbnailLoader;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Pantalla principal de Directo Zfy para Android TV (Sony BRAVIA VU3, D-pad).
 *
 * - Biblioteca local (MediaStore) y USB (SAF con detección segura).
 * - Playlists, favoritos e historial (locales y online).
 * - Búsqueda online y reproducción bajo demanda con librespot (Configuración › Avanzado),
 *   con continuación automática al siguiente resultado.
 * - Reproducción continua con Media3 / ExoPlayer en MusicService.
 * - Descargas opcionales con gestor de descargas en curso.
 */
public class MainActivity extends AppCompatActivity implements PlayerController.Listener {

    private final ExecutorService scanExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService onlineExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService prefetchExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor();

    private final AtomicBoolean scanInProgress = new AtomicBoolean(false);
    private final AtomicInteger onlineSearchGeneration = new AtomicInteger(0);
    private final AtomicInteger extractGeneration = new AtomicInteger(0);
    private final AtomicInteger autoplayGeneration = new AtomicInteger(0);

    private static final String KEY_USB_TREE = "usb_tree_uri";

    private static final int MODE_SONGS = 0;
    private static final int MODE_PLAYLISTS = 1;
    private static final int MODE_ONLINE = 2;
    private static final int MODE_FAVORITES = 3;
    private static final int MODE_HISTORY = 4;
    // Lado "Remoto" del menú: biblioteca de la cuenta de Spotify (MODE_ONLINE es su "Canciones").
    private static final int MODE_REMOTE_FAVORITES = 5;
    private static final int MODE_REMOTE_PLAYLISTS = 6;
    private static final int MODE_REMOTE_HISTORY = 7;
    private static final String[] SECTION_KEYS = {"songs", "playlists", "online", "favorites", "history",
            "remote_favorites", "remote_playlists", "remote_history"};

    private AppSettings appSettings;
    private float appliedHudScale = 1f;
    private MetadataRepository metadataRepository;
    private OnlineSearchCoordinator onlineSearchCoordinator;
    private OnlineSourceExtractor onlineSourceExtractor;
    private FavoritesManager favoritesManager;
    private HistoryManager historyManager;
    private PlaylistManager playlistManager;
    private SearchHistoryStore searchHistory;

    private TextView statusText;
    private TextView countText;
    /** Animación de carga única, a pantalla completa (centrada, sin fondo oscuro). */
    private com.directozfy.ui.MetroLoaderView globalLoader;
    private boolean listLoading = false;
    private RecyclerView listView;
    private SongAdapter songAdapter;
    private PlaylistAdapter playlistAdapter;
    private OnlineTrackAdapter onlineAdapter;

    private Button songsButton;
    private Button playlistsButton;
    private Button onlineButton;
    private Button favoritesButton;
    private Button historyButton;
    private Button remoteFavoritesButton;
    private Button remotePlaylistsButton;
    private Button remoteHistoryButton;
    private Button navLocalTab;
    private Button navRemoteTab;
    private View navSideTabs;
    private View sectionLibraryLabel;
    /** Menú en "Remoto" (solo si lo online está activado). */
    private boolean remoteSide = false;
    private com.directozfy.core.spotify.SpotifyLibrary spotifyLibrary;
    private final ExecutorService remoteExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger remoteGeneration = new AtomicInteger(0);
    /** Caché de la biblioteca remota (null = sin cargar) y de qué cuenta es. */
    @Nullable private List<Song> remoteSaved;
    @Nullable private List<Song> remoteRecent;
    @Nullable private List<PlaylistManager.Playlist> remotePlaylists;
    @Nullable private String remoteCacheUser;
    @Nullable private String openRemotePlaylistUri;
    private ImageButton scanButton;
    private Button usbButton;
    private Button settingsButton;
    private Button managerButton;
    private Button backButton;
    private Button addSongsButton;
    private View addSongsSeparator;
    private Button newPlaylistButton;
    private LinearLayout onlineSearchBar;
    private PassThroughEditText onlineQueryInput;
    private ImageButton onlineSearchSubmit;
    private ImageButton searchClearButton;
    private ImageButton searchHistoryButton;

    private ImageView nowPlayingArt;
    private TextView nowPlayingTitle;
    private TextView nowPlayingArtist;
    private TextView progressText;
    private TextView sectionTitle;
    private ImageButton playPauseButton;
    private View nowPlayingBoxView;
    private ProgressBar nowPlayingProgress;
    private boolean navPreview = false;
    private int cardBusyCount = 0;

    /** Obteniendo la fuente de audio: animación de carga global mientras dure. */
    private void setCardBusy(boolean busy) {
        cardBusyCount = Math.max(0, cardBusyCount + (busy ? 1 : -1));
        updateLoader();
    }

    /**
     * Una sola animación de carga para toda la app, a pantalla completa (encima también del
     * reproductor). Al terminar no se corta: los puntos acaban su pasada.
     */
    private void updateLoader() {
        if (globalLoader == null) return;
        boolean busy = listLoading || cardBusyCount > 0 || playerPending != null;
        if (busy) {
            globalLoader.bringToFront();
            globalLoader.show();
        } else {
            globalLoader.hideGracefully();
        }
    }
    private SessionStore sessionStore;
    private boolean sessionRestored = false;
    private long sleepAtMs = 0L;
    private static final int[] SLEEP_MINUTES = {0, 15, 30, 45, 60, 90};
    private int sleepIndex = 0;

    // Reproductor a pantalla completa
    private View playerOverlay;
    private Handler playerHandler;
    private Runnable playerUpdater;
    private boolean playerListVisible = true;
    @Nullable private Predicate<Song> playerPending;
    private long playerPendingDeadline = 0L;

    private PlayerController playerController;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            if (playerController != null && playerController.isConnected()) {
                if (playerController.isPlaying()) {
                    playerController.notifyState();
                }
            }
            updateUpNext();
            if (sleepAtMs > 0 && System.currentTimeMillis() >= sleepAtMs) {
                sleepAtMs = 0L;
                sleepIndex = 0;
                fadeOutThenPause();
                showSleepBlackout();
            }
            long delay = (playerController != null && playerController.isPlaying()) ? 500L : 1000L;
            handler.postDelayed(this, delay);
        }
    };

    private List<Song> allSongs = new ArrayList<>();
    private List<Song> shownSongs = new ArrayList<>();
    private List<OnlineTrack> onlineTracks = new ArrayList<>();
    private int mode = MODE_SONGS;
    @Nullable private String openPlaylistId = null;
    /** Búsqueda aplicada en cada sección (cada sección tiene la suya). */
    private final String[] sectionQuery = {"", "", "", "", "", "", "", ""};
    private String lastOnlineQuery = "";
    private String lastOnlineError = null;
    private boolean lastOnlineNoProviders = false;
    private boolean onlineSearchCompleted = false;
    private boolean onlineHasMore = false;
    private boolean onlineMoreLoading = false;
    @Nullable
    private String lastNowPlayingArtKey = "__init__";

    // Continuación automática de resultados online
    @Nullable private List<OnlineTrack> autoplayList = null;
    private int autoplayIndex = -1;
    @Nullable private String autoplayPrefetchedUrl = null;
    @Nullable private String lastCurrentKey = null;

    private ActivityResultLauncher<Intent> usbFolderLauncher;
    private ActivityResultLauncher<String> permissionLauncher;
    private boolean receiversRegistered = false;

    private final BroadcastReceiver usbStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            boolean wasUsbVisible = usbButton.getVisibility() == View.VISIBLE;
            boolean hasRemovable = updateUsbButtonVisibility();

            if (Intent.ACTION_MEDIA_UNMOUNTED.equals(action)
                    || Intent.ACTION_MEDIA_EJECT.equals(action)
                    || Intent.ACTION_MEDIA_REMOVED.equals(action)
                    || Intent.ACTION_MEDIA_BAD_REMOVAL.equals(action)
                    || UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                if (!hasRemovable && (wasUsbVisible || hasUsbSongsInLibrary())) {
                    Notice.makeText(MainActivity.this, R.string.usb_disconnected_notice,
                            Toast.LENGTH_SHORT).show();
                    startScan();
                }
            } else if (Intent.ACTION_MEDIA_MOUNTED.equals(action)
                    || UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                if (hasRemovable && getSavedUsbTreeUri() != null) {
                    startScan();
                }
            }
        }
    };

    /**
     * Pantalla de "apagado" del temporizador: negro con el logo abajo a la derecha (firma de la
     * familia). Es una ventana propia para quedar por encima de cualquier modal abierto.
     */
    @Nullable private android.app.Dialog sleepBlackout;

    private void showSleepBlackout() {
        if (sleepBlackout != null || isFinishing() || isDestroyed()) return;
        FrameLayout black = new FrameLayout(this);
        black.setBackgroundColor(0xFF000000);
        black.setClickable(true);
        black.setOnClickListener(v -> hideSleepBlackout());
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo_transparent);
        logo.setAlpha(0.5f);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_END);
        float d = getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams((int) (150 * d), (int) (40 * d),
                android.view.Gravity.BOTTOM | android.view.Gravity.END);
        lp.rightMargin = (int) (40 * d);
        lp.bottomMargin = (int) (32 * d);
        black.addView(logo, lp);
        android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dlg.setContentView(black);
        dlg.setCancelable(false);
        // Cualquier tecla "enciende": quita la pantalla negra (sin hacer nada más).
        dlg.setOnKeyListener((di, code, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_UP) hideSleepBlackout();
            return true;
        });
        sleepBlackout = dlg;
        dlg.show();
        // La pantalla puede apagarse sola (salvapantallas/reposo del TV).
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (dlg.getWindow() != null) {
            dlg.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void hideSleepBlackout() {
        if (sleepBlackout == null) return;
        try { sleepBlackout.dismiss(); } catch (Exception ignored) { }
        sleepBlackout = null;
    }

    /** Fin del temporizador: la música baja en un fundido breve (3 s) y luego se pausa. */
    private void fadeOutThenPause() {
        if (playerController == null) return;
        if (!playerController.isPlaying()) {
            playerController.pause();
            return;
        }
        final int steps = 30;
        final long stepMs = 100L;
        for (int i = 1; i <= steps; i++) {
            final int n = i;
            handler.postDelayed(() -> {
                if (playerController == null) return;
                if (n < steps) {
                    float t = 1f - n / (float) steps;
                    playerController.setVolume(t * t);
                } else {
                    playerController.pause();
                    playerController.setVolume(1f);
                }
            }, i * stepMs);
        }
    }

    /** Últimos 15 s: aviso abajo a la derecha con la siguiente canción y la cuenta atrás. */
    private boolean upNextShown = false;

    private void updateUpNext() {
        String text = null;
        if (playerController != null && playerController.isConnected() && playerController.isPlaying()) {
            long dur = playerController.getDurationMs();
            long left = dur - playerController.getCurrentPositionMs();
            if (dur > 0 && left > 0 && left <= 15_000L) {
                Song next = playerController.getNextSong();
                String title = next != null ? next.displayTitle() : null;
                if (title == null && autoplayList != null && autoplayIndex + 1 < autoplayList.size()) {
                    title = autoplayList.get(autoplayIndex + 1).title;
                }
                if (title != null) text = getString(R.string.up_next, title, (int) Math.ceil(left / 1000.0));
            }
        }
        if (text != null) {
            Notice.corner(this, text);
            upNextShown = true;
        } else if (upNextShown) {
            Notice.corner(this, null);
            upNextShown = false;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedHudScale = Hud.apply(this);
        super.onCreate(savedInstanceState);
        live = new java.lang.ref.WeakReference<>(this);
        setContentView(R.layout.activity_main);

        appSettings = new AppSettings(this);
        metadataRepository = new MetadataRepository(this);
        onlineSearchCoordinator = new OnlineSearchCoordinator(this);
        onlineSourceExtractor = new com.directozfy.core.spotify.SpotifySourceExtractor(
                com.directozfy.spotify.SpotifySessionManager.getInstance(this));
        favoritesManager = new FavoritesManager(this);
        historyManager = new HistoryManager(this);
        playlistManager = new PlaylistManager(this);
        searchHistory = new SearchHistoryStore(this);
        sessionStore = new SessionStore(this);

        statusText = findViewById(R.id.status_text);
        countText = findViewById(R.id.count_text);
        globalLoader = new com.directozfy.ui.MetroLoaderView(this);
        globalLoader.setVisibility(View.GONE);
        globalLoader.setFocusable(false);
        ((ViewGroup) findViewById(android.R.id.content)).addView(globalLoader,
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        Math.round(8 * getResources().getDisplayMetrics().density),
                        android.view.Gravity.CENTER));
        listView = findViewById(R.id.list_view);
        listView.setLayoutManager(new LinearLayoutManager(this));

        songsButton = findViewById(R.id.songs_button);
        playlistsButton = findViewById(R.id.playlists_button);
        onlineButton = findViewById(R.id.online_button);
        favoritesButton = findViewById(R.id.favorites_button);
        historyButton = findViewById(R.id.history_button);
        remoteFavoritesButton = findViewById(R.id.remote_favorites_button);
        remotePlaylistsButton = findViewById(R.id.remote_playlists_button);
        remoteHistoryButton = findViewById(R.id.remote_history_button);
        navLocalTab = findViewById(R.id.nav_local_tab);
        navRemoteTab = findViewById(R.id.nav_remote_tab);
        navSideTabs = findViewById(R.id.nav_side_tabs);
        sectionLibraryLabel = findViewById(R.id.section_library_label);
        spotifyLibrary = new com.directozfy.core.spotify.SpotifyLibrary(
                com.directozfy.spotify.SpotifySessionManager.getInstance(this));
        // La app abre siempre en la biblioteca local (decisión del usuario, 03-12-2026).
        remoteSide = false;
        // En Remoto, "Buscar online" es la sección "Canciones" de la cuenta.
        onlineButton.setText(R.string.songs);
        scanButton = findViewById(R.id.scan_button);
        usbButton = findViewById(R.id.usb_button);
        settingsButton = findViewById(R.id.settings_button);
        managerButton = findViewById(R.id.manager_button);
        backButton = findViewById(R.id.back_button);
        addSongsButton = findViewById(R.id.add_songs_button);
        addSongsSeparator = findViewById(R.id.add_songs_separator);
        newPlaylistButton = findViewById(R.id.new_playlist_button);
        newPlaylistButton.setText("＋  " + getString(R.string.playlist_new));
        newPlaylistButton.setOnClickListener(v -> createPlaylist());
        addSongsButton.setOnClickListener(v -> {
            if (openPlaylistId != null) showSongPicker(openPlaylistId);
        });
        onlineSearchBar = findViewById(R.id.online_search_bar);
        onlineQueryInput = findViewById(R.id.online_query_input);
        onlineSearchSubmit = findViewById(R.id.online_search_submit);
        searchClearButton = findViewById(R.id.search_clear_button);
        searchHistoryButton = findViewById(R.id.search_history_button);
        sectionTitle = findViewById(R.id.section_title);

        nowPlayingArt = findViewById(R.id.now_playing_art);
        nowPlayingTitle = findViewById(R.id.now_playing_title);
        nowPlayingArtist = findViewById(R.id.now_playing_artist);
        progressText = findViewById(R.id.progress_text);
        playPauseButton = findViewById(R.id.now_playing_play);
        nowPlayingBoxView = findViewById(R.id.now_playing_box);
        nowPlayingProgress = findViewById(R.id.now_playing_progress);
        // Nombre largo: desplazamiento suave de ida y vuelta.
        com.directozfy.ui.TextScroll.always(nowPlayingTitle);
        com.directozfy.ui.TextScroll.always(nowPlayingArtist);

        songAdapter = new SongAdapter(this::onSongClicked);
        songAdapter.setQuickButton(new SongAdapter.QuickButton() {
            @Override
            public void bind(@NonNull Song song, @NonNull ImageButton button) {
                bindQuickButton(button, quickFor(song), song, null);
            }

            @Override
            public void onClick(@NonNull Song song, @NonNull ImageButton button) {
                runQuick(button, quickFor(song), song, null);
            }
        });
        songAdapter.setOnLongClickListener(position -> {
            if (position < 0 || position >= shownSongs.size()) return;
            showSongMenu(shownSongs.get(position));
        });

        playlistAdapter = new PlaylistAdapter(new PlaylistAdapter.Listener() {
            @Override
            public void onPlaylistClick(@NonNull PlaylistManager.Playlist playlist) {
                if (playlist.isRemote()) openRemotePlaylist(playlist, true);
                else openPlaylist(playlist.id, true);
            }

            @Override
            public void onPlaylistLongClick(@NonNull PlaylistManager.Playlist playlist) {
                if (playlist.isRemote()) showRemotePlaylistMenu(playlist);
                else showPlaylistMenu(playlist);
            }

            @Override
            public void onPlay(@NonNull PlaylistManager.Playlist playlist) {
                if (playlist.isRemote() && playlist.entries.isEmpty()) {
                    loadRemotePlaylist(playlist, () -> playPlaylist(playlist));
                } else {
                    playPlaylist(playlist);
                }
            }

            @Override
            public void bindDownload(@NonNull PlaylistManager.Playlist playlist, @NonNull ImageButton button) {
                bindPlaylistDownload(playlist, button);
            }

            @Override
            public void onDownload(@NonNull PlaylistManager.Playlist playlist, @NonNull ImageButton button) {
                downloadPlaylist(playlist, button);
            }
        });

        onlineAdapter = new OnlineTrackAdapter((position, track) -> {
            // La pista que ya suena abre el reproductor en lugar de volver a empezar.
            if (isCurrentUrl(track.pageUrl)) showPlayerDialog();
            else onOnlineTrackClicked(position, track);
        });
        onlineAdapter.setQuickButton(new OnlineTrackAdapter.QuickButton() {
            @Override
            public void bind(@NonNull OnlineTrack track, @NonNull ImageButton button) {
                bindQuickButton(button, quickFor(track), null, track);
            }

            @Override
            public void onClick(@NonNull OnlineTrack track, @NonNull ImageButton button) {
                runQuick(button, quickFor(track), null, track);
            }
        });
        onlineAdapter.setOnMoreClickListener((position, track) -> showOnlineMenu(track));

        listView.setAdapter(songAdapter);

        // Menú lateral con el diseño de las filas: icono en un bloque 1:1 rosa.
        for (Button b : new Button[]{songsButton, favoritesButton, playlistsButton, onlineButton,
                historyButton, usbButton, remoteFavoritesButton, remotePlaylistsButton,
                remoteHistoryButton}) styleNavIcon(b);
        // La sección inicial también se marca (antes solo al cambiar de sección).
        selectNav();
        // Número de elementos de cada sección, dentro del botón del menú (a la derecha).
        navCounts[MODE_SONGS] = attachCount(songsButton);
        navCounts[MODE_PLAYLISTS] = attachCount(playlistsButton);
        navCounts[MODE_ONLINE] = attachCount(onlineButton);
        navCounts[MODE_FAVORITES] = attachCount(favoritesButton);
        navCounts[MODE_HISTORY] = attachCount(historyButton);
        navCounts[MODE_REMOTE_FAVORITES] = attachCount(remoteFavoritesButton);
        navCounts[MODE_REMOTE_PLAYLISTS] = attachCount(remotePlaylistsButton);
        navCounts[MODE_REMOTE_HISTORY] = attachCount(remoteHistoryButton);
        // Descargas en curso: número a la derecha del botón del gestor, en el color de acento.
        managerCount = attachCount(managerButton);
        managerCount.paint.setColor(ContextCompat.getColor(this, R.color.accent));

        bindNav(songsButton, MODE_SONGS, this::showSongs);
        bindNav(playlistsButton, MODE_PLAYLISTS, this::showPlaylists);
        bindNav(onlineButton, MODE_ONLINE, this::showOnlineSearch);
        bindNav(favoritesButton, MODE_FAVORITES, this::showFavorites);
        bindNav(historyButton, MODE_HISTORY, this::showHistory);
        bindNav(remoteFavoritesButton, MODE_REMOTE_FAVORITES, this::showRemoteFavorites);
        bindNav(remotePlaylistsButton, MODE_REMOTE_PLAYLISTS, this::showRemotePlaylists);
        bindNav(remoteHistoryButton, MODE_REMOTE_HISTORY, this::showRemoteHistory);
        navLocalTab.setOnClickListener(v -> switchNavSide(false));
        navRemoteTab.setOnClickListener(v -> switchNavSide(true));
        // Con el mando, Local | Remoto cambian solo con mover el foco (sin pulsar OK), como las
        // pestañas de los modales. Un foco automático (sin tecla) no cambia de lado.
        View.OnFocusChangeListener sideOnFocus = (v, has) -> {
            if (!has || getWindow().getDecorView().isInTouchMode()) return;
            if (android.os.SystemClock.uptimeMillis() - lastNavKeyAt > 400L) return;
            boolean remote = v == navRemoteTab;
            if (remote != remoteSide) switchNavSide(remote, false);
        };
        navLocalTab.setOnFocusChangeListener(sideOnFocus);
        navRemoteTab.setOnFocusChangeListener(sideOnFocus);
        // D-pad: entre Local y Remoto a izquierda/derecha (sin esto, izquierda desde Remoto
        // saltaba a la tarjeta de "reproduciendo"); a la izquierda de Local no hay nada.
        navRemoteTab.setNextFocusLeftId(R.id.nav_local_tab);
        navLocalTab.setNextFocusRightId(R.id.nav_remote_tab);
        navLocalTab.setNextFocusLeftId(R.id.nav_local_tab);
        navLocalTab.setNextFocusUpId(R.id.nav_local_tab);
        navRemoteTab.setNextFocusUpId(R.id.nav_remote_tab);
        // ▲ desde la primera sección sube a la pestaña de su lado (no a la otra).
        songsButton.setNextFocusUpId(R.id.nav_local_tab);
        onlineButton.setNextFocusUpId(R.id.nav_remote_tab);
        applyNavSide();
        scanButton.setOnClickListener(v -> {
            if (isRemoteMode(mode)) reloadRemote(); else refreshLibrary();
        });
        usbButton.setOnClickListener(v -> pickUsbFolder());
        settingsButton.setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
        managerButton.setOnClickListener(v -> showDownloadManager());
        backButton.setOnClickListener(v -> {
            if (mode == MODE_REMOTE_PLAYLISTS) {
                showRemotePlaylists();
                remotePlaylistsButton.requestFocus();
                return;
            }
            showPlaylists();
            playlistsButton.requestFocus();
        });

        setupSearchBar();
        // Se dispara antes que el OnFocusChangeListener de la vista que gana el foco.
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener(
                (oldF, newF) -> {
                    previousFocus = oldF;
                    // Local | Remoto son lo primero enfocable de la ventana: cuando la vista con
                    // el foco desaparece (la lista se recarga, una fila se quita), Android lo
                    // manda ahí sin que el usuario lo pida. Si no vino de una tecla, se devuelve
                    // a la sección actual del menú.
                    if ((newF == navLocalTab || newF == navRemoteTab) && !getWindow().getDecorView().isInTouchMode()
                            && android.os.SystemClock.uptimeMillis() - lastNavKeyAt > 400L) {
                        handler.post(() -> {
                            View cur = getCurrentFocus();
                            if (cur != navLocalTab && cur != navRemoteTab) return;
                            View nav = currentNavButton();
                            if (nav.getVisibility() == View.VISIBLE) nav.requestFocus();
                        });
                    }
                });

        if (nowPlayingBoxView != null) {
            nowPlayingBoxView.setOnClickListener(v -> showPlayerDialog());
            // OK mantenido sobre la tarjeta: cerrar la reproducción.
            nowPlayingBoxView.setOnLongClickListener(v -> {
                closePlayback();
                return true;
            });
        }
        if (playPauseButton != null) {
            playPauseButton.setOnClickListener(v -> {
                if (playerController != null) playerController.togglePlayPause();
            });
        }
        permissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                granted -> {
                    if (granted) {
                        startScan();
                    } else {
                        showError(getString(R.string.permission_denied));
                    }
                });

        usbFolderLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                    Uri treeUri = result.getData().getData();
                    if (treeUri == null) return;
                    try {
                        getContentResolver().takePersistableUriPermission(treeUri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (SecurityException ignored) {
                        // Sin permiso persistente, la carpeta solo vale en esta sesión.
                    }
                    getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE).edit()
                            .putString(KEY_USB_TREE, treeUri.toString()).apply();
                    startScan();
                });

        playerController = new PlayerController(this, this);
        playerController.connect();
        handler.post(progressRunnable);

        registerUsbReceivers();
        getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(hudListener);
        syncUiWithSettings();
        updateUsbButtonVisibility();
        showEmpty();
        startScan();
        SharedPreferences main = getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE);
        if (main.getBoolean(AppSettings.KEY_JUST_RESET, false)) {
            main.edit().remove(AppSettings.KEY_JUST_RESET).apply();
            handler.postDelayed(() -> Notice.makeText(this, R.string.reset_all_done, Toast.LENGTH_LONG).show(), 600);
        }
        // Al abrir, el foco empieza en la sección actual (sin esto quedaba en el contenedor del
        // menú y la primera tecla lo llevaba a "Local").
        songsButton.post(() -> {
            View cur = getCurrentFocus();
            if (cur == null || cur instanceof android.widget.ScrollView) currentNavButton().requestFocus();
        });
        // Sesión guardada: se reconecta en segundo plano (el inicio de sesión vive en Avanzado).
        if (appSettings.isOnlineSearchEnabled()) {
            com.directozfy.spotify.SpotifySessionManager.getInstance(this).reconnectQuietly(null);
        }
        // Nueva versión en GitHub Releases: aviso unos segundos después de abrir (sin estorbar el arranque).
        handler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) com.directozfy.update.UpdatePrompt.checkOnLaunch(this);
        }, 4000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Al volver (p. ej. tras el reposo de la TV) se revive la sesión de Spotify si se cayó.
        if (appSettings != null && appSettings.isOnlineSearchEnabled()) {
            com.directozfy.spotify.SpotifySessionManager.getInstance(this).reconnectQuietly(null);
        }
        if (Math.abs(appSettings.getHudScale() - appliedHudScale) > 0.01f) {
            recreate();
            return;
        }
        if (metadataRepository != null) metadataRepository.syncPreferences();
        syncUiWithSettings();
        updateDownloadBadge();
        // Configuración pudo cambiar la función rápida o activar/desactivar las descargas.
        refreshRowButtons();
        boolean previousUsb = usbButton.getVisibility() == View.VISIBLE;
        boolean currentUsb = updateUsbButtonVisibility();
        if (previousUsb && !currentUsb && hasUsbSongsInLibrary()) {
            startScan();
        } else if (!previousUsb && currentUsb && getSavedUsbTreeUri() != null) {
            startScan();
        }
    }

    /** Tamaño de interfaz cambiado en Configuración: se aplica ya, aunque el modal siga abierto. */
    private final SharedPreferences.OnSharedPreferenceChangeListener hudListener = (prefs, key) -> {
        if (AppSettings.KEY_HUD_SCALE.equals(key)
                && Math.abs(appSettings.getHudScale() - appliedHudScale) > 0.01f) {
            handler.post(this::recreate);
        }
    };

    @Override
    protected void onDestroy() {
        getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(hudListener);
        Notice.corner(this, null);
        hideSleepBlackout();
        unregisterUsbReceivers();
        handler.removeCallbacks(progressRunnable);
        handler.removeCallbacks(downloadBadgeTick);
        hidePlayerDialog(false);
        scanExecutor.shutdownNow();
        onlineExecutor.shutdownNow();
        prefetchExecutor.shutdownNow();
        remoteExecutor.shutdownNow();
        downloadExecutor.shutdownNow();
        if (metadataRepository != null) metadataRepository.shutdown();
        if (onlineSearchCoordinator != null) onlineSearchCoordinator.shutdown();
        if (playerController != null) playerController.disconnect();
        super.onDestroy();
    }

    private boolean downloadsAvailable() {
        return appSettings.isOnlineSearchEnabled() && appSettings.isDownloadsEnabled()
                && onlinePlaybackUnavailable() == null;
    }

    /** Motivo por el que la cuenta solo puede buscar (gratuita o sin clave de audio); si no, null. */
    @androidx.annotation.Nullable
    private String onlinePlaybackUnavailable() {
        return com.directozfy.spotify.SpotifySessionManager.getInstance(this).playbackUnavailableMessage();
    }

    @NonNull
    private String onlineCountLabel() {
        String count = getString(R.string.online_results_count, onlineTracks.size());
        return onlinePlaybackUnavailable() != null ? count + " · " + getString(R.string.online_playback_short) : count;
    }

    /** Error al reproducir: el aviso de Premium tal cual; el resto, con el texto genérico. */
    @NonNull
    private String extractErrorMessage(@NonNull Exception e) {
        if (e instanceof com.directozfy.core.spotify.PlaybackUnavailableException) {
            return getString(((com.directozfy.core.spotify.PlaybackUnavailableException) e).reason
                    == com.directozfy.core.spotify.PlaybackUnavailableException.Reason.FREE
                    ? R.string.online_playback_free : R.string.online_playback_blocked);
        }
        return getString(R.string.online_extract_error, errorText(e));
    }

    private void syncUiWithSettings() {
        boolean onlineEnabled = appSettings.isOnlineSearchEnabled();
        applyNavSide();
        managerButton.setVisibility(downloadsAvailable() ? View.VISIBLE : View.GONE);
        if (!onlineEnabled && (mode == MODE_ONLINE || isRemoteMode(mode))) {
            if (getCurrentFocus() == null || !isInside(getCurrentFocus(), listView)) {
                songsButton.requestFocus();
            }
            showSongs();
        }
    }

    // ---- Buscador (uno por sección) ----

    private void setupSearchBar() {
        onlineSearchSubmit.setOnClickListener(v -> submitSearch());
        onlineQueryInput.setOnEditorActionListener((v, actionId, event) -> {
            boolean isSearchAction = actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN);
            if (isSearchAction) {
                submitSearch();
                return true;
            }
            return false;
        });
        onlineQueryInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override
            public void afterTextChanged(Editable s) {
                updateClearButton();
            }
        });
        searchClearButton.setOnClickListener(v -> clearSearch());
        searchHistoryButton.setOnClickListener(v -> showSearchHistory());
    }

    private void updateClearButton() {
        boolean hasText = onlineQueryInput.getText() != null && onlineQueryInput.getText().length() > 0;
        boolean applied = !sectionQuery[mode].isEmpty();
        boolean show = hasText || applied;
        if (!show && searchClearButton.hasFocus()) onlineQueryInput.requestFocus();
        searchClearButton.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /** Pone en el campo la búsqueda propia de la sección actual. */
    private void loadSectionQuery() {
        String q = sectionQuery[mode];
        String cur = onlineQueryInput.getText() == null ? "" : onlineQueryInput.getText().toString();
        if (!cur.equals(q)) onlineQueryInput.setText(q);
        onlineQueryInput.setHint(mode == MODE_ONLINE ? R.string.online_search_hint : R.string.online_search_action);
        updateClearButton();
    }

    @NonNull
    private String inputText() {
        return onlineQueryInput.getText() != null ? onlineQueryInput.getText().toString().trim() : "";
    }

    private void submitSearch() {
        onlineQueryInput.stopEditing();
        if (mode == MODE_ONLINE) {
            performOnlineSearch();
        } else {
            performLocalSearch();
        }
    }

    private void clearSearch() {
        onlineQueryInput.setText("");
        sectionQuery[mode] = "";
        if (mode == MODE_ONLINE) {
            onlineTracks = new ArrayList<>();
            onlineSearchCompleted = false;
            onlineHasMore = false;
            lastOnlineQuery = "";
            renderOnlineState();
        } else {
            rerenderSection();
        }
        updateClearButton();
        onlineQueryInput.requestFocus();
    }

    private void showSearchHistory() {
        String section = SECTION_KEYS[mode];
        List<String> items = searchHistory.get(section);
        com.directozfy.ui.Modals.ListBuilder lb = com.directozfy.ui.Modals.list(this, getString(R.string.search_history))
                .items(items)
                .empty(getString(R.string.search_history_empty))
                // Más ancho que el ajustado al contenido: con búsquedas cortas, Borrar y Cerrar
                // quedaban pegados.
                .width(460)
                // Bajar por la lista lleva a Cerrar, no a Borrar.
                .downToClose()
                .onPick(which -> {
                    onlineQueryInput.setText(items.get(which));
                    submitSearch();
                });
        if (!items.isEmpty()) {
            lb.startAction(getString(R.string.clear_confirm), () ->
                    com.directozfy.ui.Modals.confirm(this, getString(R.string.search_history_clear),
                            getString(R.string.search_history_clear_confirm), getString(R.string.clear_confirm),
                            () -> searchHistory.clear(section)));
        }
        lb.show();
    }

    private void rerenderSection() {
        switch (mode) {
            case MODE_PLAYLISTS:
                if (openPlaylistId != null) openPlaylist(openPlaylistId, false); else showPlaylists();
                break;
            case MODE_FAVORITES: showFavorites(); break;
            case MODE_HISTORY: showHistory(); break;
            case MODE_ONLINE: renderOnlineState(); break;
            case MODE_REMOTE_FAVORITES: showRemoteFavorites(); break;
            case MODE_REMOTE_HISTORY: showRemoteHistory(); break;
            case MODE_REMOTE_PLAYLISTS:
                PlaylistManager.Playlist open = findRemotePlaylist(openRemotePlaylistUri);
                if (open != null) openRemotePlaylist(open, false); else showRemotePlaylists();
                break;
            default: applySongFilter(false); break;
        }
    }

    // ---- Detección segura de USB ----

    private void registerUsbReceivers() {
        if (receiversRegistered) return;
        IntentFilter mediaFilter = new IntentFilter();
        mediaFilter.addAction(Intent.ACTION_MEDIA_MOUNTED);
        mediaFilter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        mediaFilter.addAction(Intent.ACTION_MEDIA_EJECT);
        mediaFilter.addAction(Intent.ACTION_MEDIA_REMOVED);
        mediaFilter.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
        mediaFilter.addDataScheme("file");
        ContextCompat.registerReceiver(this, usbStateReceiver, mediaFilter, ContextCompat.RECEIVER_EXPORTED);

        IntentFilter usbDeviceFilter = new IntentFilter();
        usbDeviceFilter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        usbDeviceFilter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        ContextCompat.registerReceiver(this, usbStateReceiver, usbDeviceFilter, ContextCompat.RECEIVER_EXPORTED);
        receiversRegistered = true;
    }

    private void unregisterUsbReceivers() {
        if (!receiversRegistered) return;
        try {
            unregisterReceiver(usbStateReceiver);
        } catch (IllegalArgumentException ignored) {
            // El receptor ya no estaba registrado.
        }
        receiversRegistered = false;
    }

    private boolean updateUsbButtonVisibility() {
        boolean available = UsbStorageHelper.hasMountedRemovableStorage(this);
        if (!available && usbButton.hasFocus()) scanButton.requestFocus();
        usbButton.setVisibility(available ? View.VISIBLE : View.GONE);
        updateNavFocusEdges();
        return available;
    }

    @Nullable
    private String getSavedUsbTreeUri() {
        return getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE).getString(KEY_USB_TREE, null);
    }

    private boolean hasUsbSongsInLibrary() {
        for (Song s : allSongs) {
            if ("usb".equals(s.source)) return true;
        }
        return false;
    }

    private void pickUsbFolder() {
        if (!updateUsbButtonVisibility()) {
            Notice.makeText(this, R.string.usb_not_available, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent pickerIntent = UsbStorageHelper.createOpenDocumentTreeIntent(this);
        if (pickerIntent == null) {
            Notice.makeText(this, R.string.usb_picker_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            usbFolderLauncher.launch(pickerIntent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Notice.makeText(this, R.string.usb_picker_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    // ---- Biblioteca ----

    private String audioPermission() {
        return Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private void startScan() {
        if (ContextCompat.checkSelfPermission(this, audioPermission()) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(audioPermission());
            return;
        }
        if (!scanInProgress.compareAndSet(false, true)) return;
        if (mode == MODE_SONGS) setLoading(true, getString(R.string.loading));

        try {
            final Context appContext = getApplicationContext();
            scanExecutor.execute(() -> {
                try {
                    List<Song> found = new ArrayList<>(LibraryScanner.scanMediaStore(appContext));
                    SharedPreferences prefs = appContext.getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE);
                    String tree = prefs.getString(KEY_USB_TREE, null);
                    if (tree != null && UsbStorageHelper.hasMountedRemovableStorage(appContext)) {
                        Uri treeUri = Uri.parse(tree);
                        try {
                            List<Song> usb = LibraryScanner.scanDocumentTree(appContext, treeUri);
                            for (Song song : usb) {
                                boolean duplicate = false;
                                for (Song existing : found) {
                                    if (existing.uri.equals(song.uri)) {
                                        duplicate = true;
                                        break;
                                    }
                                }
                                if (!duplicate) found.add(song);
                            }
                        } catch (Exception e) {
                            if (!UsbStorageHelper.hasPersistedReadPermission(appContext, treeUri)) {
                                prefs.edit().remove(KEY_USB_TREE).apply();
                            }
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    Notice.makeText(MainActivity.this, getString(R.string.usb_folder_error),
                                            Toast.LENGTH_SHORT).show();
                                }
                            });
                        }
                    }
                    List<Song> enrichedFromCache = metadataRepository.applyCachedMetadata(found);
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) onScanFinished(enrichedFromCache);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed() && mode == MODE_SONGS) {
                            showError(getString(R.string.scan_error) + ": " + e.getMessage());
                        }
                    });
                } finally {
                    scanInProgress.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            scanInProgress.set(false);
            if (!isFinishing() && !isDestroyed() && mode == MODE_SONGS) {
                setLoading(false, null);
                showError(getString(R.string.scan_error));
            }
        }
    }

    /**
     * "Actualizar biblioteca": pide a Android indexar la carpeta de descargas (por si una
     * descarga terminó sin indexarse, p. ej. si la app se cerró) y vuelve a escanear.
     */
    private void refreshLibrary() {
        File[] files = DownloadHelper.getDownloadDir().listFiles();
        if (files == null || files.length == 0) {
            startScan();
            return;
        }
        setLoading(true, getString(R.string.loading));
        final Context app = getApplicationContext();
        final boolean online = appSettings.isOnlineSearchEnabled();
        try {
            downloadExecutor.execute(() -> {
                // 1) Descargas antiguas sin etiquetas: título, artista y carátula dentro del archivo.
                List<File> pending = new ArrayList<>();
                for (File f : files) {
                    String n = f.getName().toLowerCase(Locale.ROOT);
                    if ((n.endsWith(".m4a") || n.endsWith(".mp3")) && !n.contains(".retag.")
                            && !DownloadHelper.hasTagsAndCover(f)) pending.add(f);
                }
                int done = 0, tagged = 0;
                for (File f : pending) {
                    done++;
                    final int shown = done, all = pending.size();
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) statusText.setText(getString(R.string.refresh_tagging, shown, all));
                    });
                    String base = f.getName().replaceAll("\\.[^.]+$", "");
                    String[] ta = DownloadHelper.parseDownloadName(base);
                    byte[] cover = null;
                    File coverDir = DownloadHelper.getCoverDir(app);
                    File saved = coverDir == null ? null : new File(coverDir, base + ".jpg");
                    if (saved != null && saved.exists() && saved.length() > 0) {
                        try {
                            cover = DownloadHelper.squareJpeg(java.nio.file.Files.readAllBytes(saved.toPath()));
                        } catch (Exception ignored) { }
                    }
                    if (cover == null && online) {
                        // Sin carátula guardada: buscar la canción y usar su miniatura.
                        OnlineSearchCoordinator.SearchOutcome r = onlineSearchCoordinator.search(ta[1] + " " + ta[0]);
                        for (OnlineTrack t : r.tracks) {
                            if (t.thumbnailUrl == null) continue;
                            cover = DownloadHelper.fetchCoverJpeg(t.thumbnailUrl);
                            if (cover != null) break;
                        }
                    }
                    if (DownloadHelper.retag(app, f, ta[0], ta[1], cover)) tagged++;
                }
                final int count = tagged;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (count > 0) Notice.makeText(this, getString(R.string.refresh_tagged, count), Toast.LENGTH_LONG).show();
                    // 2) Reindexar la carpeta de descargas (por si alguna quedó fuera) y escanear.
                    File[] now = DownloadHelper.getDownloadDir().listFiles();
                    if (now == null || now.length == 0) { startScan(); return; }
                    String[] paths = new String[now.length];
                    for (int i = 0; i < now.length; i++) paths[i] = now[i].getAbsolutePath();
                    AtomicInteger left = new AtomicInteger(paths.length);
                    android.media.MediaScannerConnection.scanFile(this, paths, null, (path, uri) -> {
                        if (left.decrementAndGet() == 0) {
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) startScan();
                            });
                        }
                    });
                });
            });
        } catch (RejectedExecutionException e) {
            startScan();
        }
    }

    private void onScanFinished(List<Song> found) {
        allSongs = new ArrayList<>(found);
        setLoading(false, null);
        updateNavCounts();
        if (mode != MODE_ONLINE) rerenderSection();
        metadataRepository.enrichLibraryAsync(allSongs, this::onSongEnriched);
        tryRestoreSession(0);
    }

    /** Retoma la última cola local (en pausa) si no hay nada sonando. */
    private void tryRestoreSession(int attempt) {
        if (sessionRestored || isFinishing() || isDestroyed()) return;
        if (playerController == null || !playerController.isConnected()) {
            if (attempt < 10) handler.postDelayed(() -> tryRestoreSession(attempt + 1), 500L);
            return;
        }
        sessionRestored = true;
        if (!playerController.getQueue().isEmpty()) return;
        SessionStore.Session s = sessionStore.load();
        if (s == null) return;
        List<Song> songs = new ArrayList<>();
        int index = 0;
        for (int i = 0; i < s.uris.size(); i++) {
            Song local = findLocalSong(s.uris.get(i));
            if (local == null) continue;
            if (i == s.index) index = songs.size();
            songs.add(local);
        }
        if (!songs.isEmpty()) playerController.restoreQueue(songs, index, s.positionMs);
    }

    private void onSongEnriched(@NonNull Song updated) {
        if (isFinishing() || isDestroyed()) return;
        boolean anyChanged = false;
        for (int i = 0; i < allSongs.size(); i++) {
            if (allSongs.get(i).equals(updated)) {
                allSongs.set(i, updated);
                anyChanged = true;
                break;
            }
        }
        if (!anyChanged) return;
        for (int i = 0; i < shownSongs.size(); i++) {
            if (shownSongs.get(i).equals(updated)) {
                shownSongs.set(i, updated);
                if (listView.getAdapter() == songAdapter) songAdapter.updateSong(updated);
                break;
            }
        }
        if (playerController != null) playerController.updateSongMetadata(updated);
    }

    private void selectNav() {
        songsButton.setSelected(mode == MODE_SONGS);
        playlistsButton.setSelected(mode == MODE_PLAYLISTS);
        onlineButton.setSelected(mode == MODE_ONLINE);
        favoritesButton.setSelected(mode == MODE_FAVORITES);
        historyButton.setSelected(mode == MODE_HISTORY);
        remoteFavoritesButton.setSelected(mode == MODE_REMOTE_FAVORITES);
        remotePlaylistsButton.setSelected(mode == MODE_REMOTE_PLAYLISTS);
        remoteHistoryButton.setSelected(mode == MODE_REMOTE_HISTORY);
    }

    /** Cambia de sección: título, botones del buscador y su búsqueda propia. */
    private void enterMode(int newMode) {
        mode = newMode;
        if (newMode != MODE_PLAYLISTS) openPlaylistId = null;
        if (newMode != MODE_REMOTE_PLAYLISTS) openRemotePlaylistUri = null;
        backButton.setVisibility(View.GONE);
        sectionTitle.setVisibility(View.VISIBLE);
        addSongsButton.setVisibility(View.GONE);
        // Playlists: "＋ Nueva playlist" arriba, a la izquierda del Gestor, con separador.
        newPlaylistButton.setVisibility(newMode == MODE_PLAYLISTS ? View.VISIBLE : View.GONE);
        addSongsSeparator.setVisibility(newMode == MODE_PLAYLISTS ? View.VISIBLE : View.GONE);
        // "Actualizar" (biblioteca y metadatos) a la derecha de la lupa: en Canciones y en
        // Playlists (lista y dentro de una playlist).
        // En Remoto, el mismo botón recarga desde Spotify.
        scanButton.setVisibility(newMode == MODE_SONGS || newMode == MODE_PLAYLISTS || isRemoteMode(newMode)
                ? View.VISIBLE : View.GONE);
        scanButton.setContentDescription(getString(isRemoteMode(newMode) ? R.string.remote_refresh : R.string.scan_music));
        onlineSearchBar.setVisibility(View.VISIBLE);
        selectNav();
        int title;
        switch (newMode) {
            case MODE_PLAYLISTS: title = R.string.playlists; break;
            case MODE_ONLINE: title = R.string.songs; break;
            case MODE_FAVORITES:
            case MODE_REMOTE_FAVORITES: title = R.string.favorites; break;
            case MODE_REMOTE_PLAYLISTS: title = R.string.playlists; break;
            case MODE_HISTORY:
            case MODE_REMOTE_HISTORY: title = R.string.history; break;
            default: title = R.string.songs; break;
        }
        sectionTitle.setText(title);
        loadSectionQuery();
    }

    /**
     * Antes de ocultar la lista: si tiene el foco, pasarlo a la barra de búsqueda. Si no, Android
     * lo manda al primer botón del menú ("Canciones") y, como enfocar una sección la abre, se
     * salía de la playlist (bug de la playlist vacía "Q").
     */
    private void parkFocusBeforeHidingList() {
        if (listView == null || !listView.hasFocus()) return;
        swappingList = true;
        try {
            if (addSongsButton.getVisibility() == View.VISIBLE) addSongsButton.requestFocus();
            else onlineQueryInput.requestFocus();
        } finally {
            swappingList = false;
        }
    }

    /** Última tecla pulsada (para distinguir un cambio de foco del usuario de uno automático). */
    private long lastNavKeyAt = 0L;

    /** Vista que tenía el foco justo antes del cambio actual (lo anota un oyente global). */
    @Nullable private View previousFocus;

    /** true mientras se cambia el contenido de la lista: el foco que se mueve no es del usuario. */
    private boolean swappingList = false;

    /**
     * Cambia el adaptador de la lista sin perder el foco hacia el menú: si una fila enfocada
     * desaparece, Android enfoca "Canciones", eso abría esa sección en mitad del cambio y la
     * app se cerraba (IllegalStateException en RecyclerView.setAdapter; bug de la playlist "Q").
     */
    private void swapAdapter(@NonNull RecyclerView.Adapter<?> adapter) {
        if (listView.getAdapter() == adapter) return;
        swappingList = true;
        try {
            if (listView.hasFocus()) onlineQueryInput.requestFocus();
            listView.setAdapter(adapter);
        } finally {
            swappingList = false;
        }
    }

    /** Muestra canciones en la lista (o un mensaje si no hay). */
    private void showSongList(@NonNull List<Song> songs, @NonNull String count, int emptyRes,
                              boolean focusFirstItem) {
        setLoading(false, null);
        updateNavCounts();
        shownSongs = songs;
        if (songs.isEmpty()) {
            parkFocusBeforeHidingList();
            listView.setVisibility(View.GONE);
            statusText.setVisibility(View.VISIBLE);
            statusText.setText(emptyRes);
            countText.setText(count);
            return;
        }
        swapAdapter(songAdapter);
        songAdapter.setSongs(shownSongs);
        countText.setText(count);
        statusText.setVisibility(View.GONE);
        listView.setVisibility(View.VISIBLE);
        markPlayingRow();
        if (focusFirstItem) focusFirstRow();
    }

    @NonNull
    private String countLabel(int n, int oneRes, int manyRes) {
        return n == 1 ? getString(oneRes) : getString(manyRes, n);
    }

    private void focusFirstRow() {
        listView.post(() -> {
            View first = listView.getChildAt(0);
            if (first != null) first.requestFocus();
        });
    }

    private void applySongFilter(boolean focusFirstItem) {
        String q = sectionQuery[MODE_SONGS].toLowerCase(Locale.ROOT);
        List<Song> out = new ArrayList<>();
        for (Song song : allSongs) {
            if (matchesQuery(q, song.title, song.artist, song.album)) out.add(song);
        }
        int empty = allSongs.isEmpty() ? R.string.empty_library_detail
                : R.string.online_search_empty;
        if (out.isEmpty() && !allSongs.isEmpty()) {
            setLoading(false, null);
            shownSongs = out;
            parkFocusBeforeHidingList();
            listView.setVisibility(View.GONE);
            statusText.setVisibility(View.VISIBLE);
            statusText.setText(getString(R.string.online_search_empty, sectionQuery[MODE_SONGS]));
            countText.setText("");
            return;
        }
        showSongList(out, countLabel(out.size(), R.string.count_one_song, R.string.songs_count_only), empty, focusFirstItem);
    }

    private void showSongs() {
        enterMode(MODE_SONGS);
        applySongFilter(false);
    }

    // ---- Número de elementos en el menú lateral ----

    private final CountDrawable[] navCounts = new CountDrawable[8];

    /** Texto dibujado a la derecha del botón (como drawableEnd), alineado al borde. */
    private static final class CountDrawable extends android.graphics.drawable.Drawable {
        final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        String text = "";

        @Override
        public void draw(@NonNull android.graphics.Canvas c) {
            if (text.isEmpty()) return;
            android.graphics.Rect b = getBounds();
            float y = b.exactCenterY() - (paint.descent() + paint.ascent()) / 2f;
            c.drawText(text, b.right - paint.measureText(text), y, paint);
        }

        @Override public int getIntrinsicWidth() { return (int) Math.ceil(paint.measureText(text)); }
        @Override public int getIntrinsicHeight() { return (int) Math.ceil(paint.descent() - paint.ascent()); }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(@Nullable android.graphics.ColorFilter cf) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    @NonNull
    private CountDrawable attachCount(@NonNull Button b) {
        CountDrawable d = new CountDrawable();
        d.paint.setTextSize(b.getTextSize() * 0.92f);
        d.paint.setColor(ContextCompat.getColor(this, R.color.text2));
        if (b.getTypeface() != null) d.paint.setTypeface(b.getTypeface());
        return d;
    }

    private void setNavCount(int m, @NonNull String text) {
        CountDrawable d = navCounts[m];
        if (d == null || d.text.equals(text)) return;
        d.text = text;
        Button b = (Button) navButtonFor(m);
        d.setBounds(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        android.graphics.drawable.Drawable[] cd = b.getCompoundDrawablesRelative();
        b.setCompoundDrawablesRelative(cd[0], null, text.isEmpty() ? null : d, null);
    }

    /** Actualiza los números del menú (canciones, favoritos, playlists, resultados, historial). */
    private void updateNavCounts() {
        if (navCounts[0] == null) return;
        setNavCount(MODE_SONGS, String.valueOf(allSongs.size()));
        int fav = 0;
        for (FavoritesManager.Entry e : favoritesManager.getEntries()) if (songFromEntry(e) != null) fav++;
        setNavCount(MODE_FAVORITES, String.valueOf(fav));
        setNavCount(MODE_PLAYLISTS, String.valueOf(playlistManager.getAll().size()));
        setNavCount(MODE_ONLINE, onlineTracks.isEmpty() ? "" : String.valueOf(onlineTracks.size()));
        setNavCount(MODE_HISTORY, String.valueOf(historyManager.getAll().size()));
        setNavCount(MODE_REMOTE_FAVORITES, remoteSaved == null ? "" : String.valueOf(remoteSaved.size()));
        setNavCount(MODE_REMOTE_PLAYLISTS, remotePlaylists == null ? "" : String.valueOf(remotePlaylists.size()));
        setNavCount(MODE_REMOTE_HISTORY, remoteRecent == null ? "" : String.valueOf(remoteRecent.size()));
    }

    /** Enfocar una sección cambia el contenido sin mover el foco; confirmar lleva al buscador. */
    private void bindNav(@NonNull View button, int targetMode, @NonNull Runnable show) {
        button.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus || swappingList || (mode == targetMode && openPlaylistId == null
                    && openRemotePlaylistUri == null)) return;
            // Solo si el usuario se mueve dentro del menú (o sube desde la tarjeta). Un foco que
            // Android reasigna tras perderse (fila quitada, lista oculta) llega sin foco previo.
            View from = previousFocus;
            boolean fromMenu = from != null && (isNavButton(from) || from == nowPlayingBoxView
                    || from == playPauseButton);
            if (!fromMenu) return;
            navPreview = true;
            try {
                show.run();
            } finally {
                navPreview = false;
            }
        });
        button.setOnClickListener(v -> {
            if (!(mode == targetMode && openPlaylistId == null && openRemotePlaylistUri == null)) show.run();
            if (onlineSearchBar.getVisibility() == View.VISIBLE) onlineQueryInput.requestFocus();
        });
    }

    /** El último elemento del menú no debe saltar a la lista al pulsar abajo: baja a la tarjeta o se queda. */
    private void updateNavFocusEdges() {
        if (historyButton == null || usbButton == null) return;
        boolean usbVisible = usbButton.getVisibility() == View.VISIBLE;
        boolean cardVisible = nowPlayingBoxView != null && nowPlayingBoxView.getVisibility() == View.VISIBLE;
        historyButton.setNextFocusDownId(usbVisible ? View.NO_ID
                : (cardVisible ? R.id.now_playing_box : R.id.history_button));
        if (remoteHistoryButton != null) {
            remoteHistoryButton.setNextFocusDownId(cardVisible ? R.id.now_playing_box : R.id.remote_history_button);
        }
        usbButton.setNextFocusDownId(cardVisible ? R.id.now_playing_box : R.id.usb_button);
    }

    @Nullable
    private Song findLocalSong(@NonNull String uri) {
        for (Song s : allSongs) {
            if (s.uri.toString().equals(uri)) return s;
        }
        return null;
    }

    private static boolean matchesQuery(@NonNull String q, @NonNull String... parts) {
        if (q.isEmpty()) return true;
        StringBuilder sb = new StringBuilder();
        for (String s : parts) sb.append(s).append(' ');
        return sb.toString().toLowerCase(Locale.ROOT).contains(q);
    }

    private Song onlineSavedSong(@NonNull String pageUrl, @NonNull String title,
                                 @NonNull String artist, @NonNull String provider,
                                 long durationMs, @Nullable String thumb) {
        return new Song(pageUrl.hashCode(), title, artist, provider, durationMs,
                Uri.parse(pageUrl), "online", thumb, pageUrl);
    }

    @Nullable
    private Song songFromEntry(@NonNull FavoritesManager.Entry e) {
        if (e.isOnline()) {
            return onlineSavedSong(e.key, e.title, e.artist, e.provider, e.durationMs, e.thumbnail);
        }
        return findLocalSong(e.key);
    }

    @NonNull
    private static FavoritesManager.Entry entryOf(@NonNull Song s) {
        if (s.isOnline()) {
            return new FavoritesManager.Entry(s.favoriteKey(), s.title, s.artist, s.album, s.album,
                    s.artworkUrl, s.durationMs);
        }
        return new FavoritesManager.Entry(s.uri.toString(), s.title, s.artist, s.album, "local",
                s.artworkUrl, s.durationMs);
    }

    @NonNull
    private static FavoritesManager.Entry entryOf(@NonNull OnlineTrack t) {
        return new FavoritesManager.Entry(t.pageUrl, t.title, t.artistOrChannel, t.providerName,
                t.providerName, t.thumbnailUrl, t.durationMs);
    }

    @NonNull
    private OnlineTrack trackOf(@NonNull Song s) {
        String provider = s.album;
        return new OnlineTrack(provider.toLowerCase(Locale.ROOT), provider, s.title, s.artist,
                s.durationMs, s.artworkUrl, Objects.requireNonNull(s.pageUrl));
    }

    /** Canción local que ya no existe: se conserva el nombre para buscarla online al pulsarla. */
    @NonNull
    private Song missingSong(@NonNull HistoryManager.HistoryEntry e) {
        return new Song(e.uri.hashCode(), e.title, e.artist, getString(R.string.missing_tag),
                e.durationMs, Uri.EMPTY, "missing", e.artworkUrl);
    }

    /** Busca online "artista título" de una canción borrada y reproduce el primer resultado. */
    private void playMissingOnline(@NonNull Song missing) {
        if (!appSettings.isOnlineSearchEnabled()) {
            Notice.makeText(this, R.string.song_not_found, Toast.LENGTH_SHORT).show();
            return;
        }
        String query = (Song.isUnknownArtist(missing.artist) ? "" : missing.artist + " ") + missing.displayTitle();
        Notice searching = Notice.makeText(this, getString(R.string.missing_searching, query.trim()),
                Toast.LENGTH_LONG).sticky();
        searching.show();
        setCardBusy(true);
        try {
            onlineExecutor.execute(() -> {
                OnlineSearchCoordinator.SearchOutcome r = onlineSearchCoordinator.search(query.trim());
                runOnUiThread(() -> {
                    searching.dismiss();
                    setCardBusy(false);
                    if (isFinishing() || isDestroyed()) return;
                    if (r.tracks.isEmpty()) {
                        Notice.makeText(this, R.string.song_not_found, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    onOnlineTrackClicked(-1, r.tracks.get(0));
                });
            });
        } catch (RejectedExecutionException ignored) {
            searching.dismiss();
            setCardBusy(false);
        }
    }

    /** ¿Es la canción actual del reproductor (suene o esté en pausa)? */
    private boolean isCurrentSong(@NonNull Song s) {
        Song current = playerController == null ? null : playerController.getCurrentSong();
        if (current == null || "missing".equals(s.source)) return false;
        return s.equals(current) || (current.pageUrl != null && current.pageUrl.equals(s.pageUrl));
    }

    private boolean isCurrentUrl(@Nullable String pageUrl) {
        Song current = playerController == null ? null : playerController.getCurrentSong();
        return pageUrl != null && current != null && pageUrl.equals(current.pageUrl);
    }

    /** Clic en una canción de cualquier lista de canciones. */
    private void onSongClicked(int position) {
        if (position < 0 || position >= shownSongs.size()) return;
        Song selected = shownSongs.get(position);
        if (isCurrentSong(selected)) {
            showPlayerDialog();
            return;
        }
        if (mode == MODE_HISTORY || isRemoteMode(mode)) {
            // Historial y listas de Spotify: reproduce desde aquí todas las de la lista, en orden.
            playSequence(shownSongs, position);
            return;
        }
        if ("missing".equals(selected.source)) {
            playMissingOnline(selected);
            return;
        }
        if (selected.isOnline()) {
            // Favorito/historial/playlist online: el stream guardado caducó; se vuelve a extraer.
            onOnlineTrackClicked(-1, trackOf(selected));
            return;
        }
        // La cola solo lleva las canciones locales de la lista (las online se extraen al pulsarlas).
        List<Song> queue = new ArrayList<>();
        int index = 0;
        for (Song s : shownSongs) {
            if (s.isOnline() || "missing".equals(s.source)) continue;
            if (s.equals(selected)) index = queue.size();
            queue.add(s);
        }
        autoplayList = null;
        cancelSequence();
        playerController.playQueue(queue, index);
        songAdapter.setPlayingPosition(position);
        historyManager.recordPlay(selected.title, selected.artist, selected.album,
                selected.uri.toString(), selected.uri.toString(), "local", selected.artworkUrl,
                selected.durationMs);
        if (selected.needsMetadataEnrichment()) {
            metadataRepository.enrichSongPriority(selected, this::onSongEnriched);
        }
    }

    // ---- Favoritos ----

    private void showFavorites() {
        enterMode(MODE_FAVORITES);
        String q = sectionQuery[MODE_FAVORITES].toLowerCase(Locale.ROOT);
        List<Song> favSongs = new ArrayList<>();
        for (FavoritesManager.Entry e : favoritesManager.getEntries()) {
            Song s = songFromEntry(e);
            if (s == null || !matchesQuery(q, s.title, s.artist, s.album)) continue;
            favSongs.add(s);
        }
        showSongList(favSongs, favSongs.isEmpty() ? "" : countLabel(favSongs.size(), R.string.count_one_favorite, R.string.favorites_count),
                R.string.no_favorites, false);
    }

    // ---- Historial ----

    private void showHistory() {
        enterMode(MODE_HISTORY);
        String q = sectionQuery[MODE_HISTORY].toLowerCase(Locale.ROOT);
        List<Song> histSongs = new ArrayList<>();
        for (HistoryManager.HistoryEntry entry : historyManager.getAll()) {
            Song s = historySong(entry);
            if (!matchesQuery(q, s.title, s.artist, s.album)) continue;
            histSongs.add(s);
        }
        showSongList(histSongs, histSongs.isEmpty() ? "" : getString(R.string.history_count, histSongs.size()),
                R.string.no_history, false);
    }

    /** Canción de una entrada del historial: online, local o "borrada" (se busca online). */
    @NonNull
    private Song historySong(@NonNull HistoryManager.HistoryEntry entry) {
        boolean online = !"local".equals(entry.provider)
                && (entry.originalUrl.startsWith("http://") || entry.originalUrl.startsWith("https://")
                || entry.originalUrl.startsWith("spotify:"));
        if (online) {
            return onlineSavedSong(entry.originalUrl, entry.title, entry.artist, entry.provider,
                    entry.durationMs, entry.artworkUrl);
        }
        Song local = findLocalSong(entry.uri);
        return local != null ? local : missingSong(entry);
    }

    /** ¿Esa entrada del historial es la canción actual? (local por URI; online por página). */
    private static boolean historyMatches(@NonNull HistoryManager.HistoryEntry e, @Nullable Song current) {
        if (current == null) return false;
        if (current.pageUrl != null) return current.pageUrl.equals(e.originalUrl);
        return current.uri.toString().equals(e.uri);
    }

    // ---- Reproducir el historial en el orden visible ----

    /** Lista que se está reproduciendo en orden (historial), o null. */
    @Nullable private List<Song> seqList;
    /** Siguiente posición de {@link #seqList} que falta añadir a la cola. */
    private int seqNext = -1;
    private boolean seqExtracting = false;
    private final AtomicInteger seqGeneration = new AtomicInteger(0);

    private void cancelSequence() {
        seqList = null;
        seqNext = -1;
        seqExtracting = false;
        seqGeneration.incrementAndGet();
    }

    /**
     * Reproduce {@code list[index]} y sigue con las demás en el orden visible. Las locales
     * consecutivas entran a la cola enseguida; cada online se extrae justo antes de hacer falta
     * (sus enlaces caducan). Las canciones borradas se saltan.
     */
    private void playSequence(@NonNull List<Song> original, int index) {
        if (index < 0 || index >= original.size() || playerController == null) return;
        // Las canciones online ya descargadas se reproducen desde el archivo, sin buscar la fuente.
        List<Song> list = preferDownloaded(original);
        Song selected = list.get(index);
        if ("missing".equals(selected.source)) {
            cancelSequence();
            playMissingOnline(selected);
            return;
        }
        List<Song> copy = new ArrayList<>(list);
        if (selected.isOnline()) {
            onOnlineTrackClicked(-1, trackOf(selected));
            seqList = copy;
            seqNext = index + 1;
            return;
        }
        cancelSequence();
        autoplayList = null;
        autoplayGeneration.incrementAndGet();
        List<Song> queue = new ArrayList<>();
        queue.add(selected);
        int i = index + 1;
        for (; i < copy.size(); i++) {
            Song s = copy.get(i);
            if ("missing".equals(s.source)) continue;
            if (s.isOnline()) break;
            queue.add(s);
        }
        seqList = copy;
        seqNext = i;
        playerController.playQueue(queue, 0);
        historyManager.recordPlay(selected.title, selected.artist, selected.album,
                selected.uri.toString(), selected.uri.toString(), "local", selected.artworkUrl,
                selected.durationMs);
        if (selected.needsMetadataEnrichment()) {
            metadataRepository.enrichSongPriority(selected, this::onSongEnriched);
        }
    }

    /** Copia de la lista en la que cada canción online ya descargada pasa a ser su archivo. */
    @NonNull
    private List<Song> preferDownloaded(@NonNull List<Song> list) {
        List<Song> out = new ArrayList<>(list.size());
        for (Song s : list) {
            Song d = s.isOnline() ? downloadedCopy(s) : null;
            out.add(d != null ? d : s);
        }
        return out;
    }

    /**
     * La descarga de esa canción online: la de la biblioteca (álbum "directo-zfy") si ya está
     * indexada; si no, el archivo directamente. {@code null} si no está descargada.
     */
    @Nullable
    private Song downloadedCopy(@NonNull Song s) {
        if (!isDownloaded(s.title, s.artist)) return null;
        String[] clean = DownloadHelper.splitTitle(s.title, s.artist);
        for (Song l : allSongs) {
            if (l.isOnline() || !DownloadHelper.DIR_NAME.equalsIgnoreCase(l.album)) continue;
            boolean title = l.title.equalsIgnoreCase(s.title) || l.title.equalsIgnoreCase(clean[0]);
            boolean artist = l.artist.equalsIgnoreCase(s.artist) || l.artist.equalsIgnoreCase(clean[1]);
            if (title && artist) return l;
        }
        for (String name : downloadNames(s.title, s.artist)) {
            File f = DownloadHelper.findExisting(name);
            if (f != null) {
                return new Song(f.getAbsolutePath().hashCode(), s.title, s.artist, DownloadHelper.DIR_NAME,
                        s.durationMs, Uri.fromFile(f), "local", s.artworkUrl);
            }
        }
        return null;
    }

    /** Cuando la canción actual es la última de la cola, añade las siguientes de la secuencia. */
    private void extendSequence() {
        List<Song> list = seqList;
        if (list == null || playerController == null || seqExtracting) return;
        if (playerController.getQueuePosition() < playerController.getQueueSize() - 1) return;
        int i = seqNext;
        List<Song> locals = new ArrayList<>();
        while (i < list.size()) {
            Song s = list.get(i);
            if ("missing".equals(s.source)) { i++; continue; }
            if (s.isOnline()) break;
            locals.add(s);
            i++;
        }
        if (!locals.isEmpty()) {
            for (Song s : locals) playerController.addToQueue(s);
            seqNext = i;
            return;
        }
        if (i >= list.size()) {
            seqList = null;
            return;
        }
        OnlineTrack next = trackOf(list.get(i));
        seqNext = i + 1;
        seqExtracting = true;
        final int gen = seqGeneration.get();
        try {
            prefetchExecutor.execute(() -> {
                try {
                    Song playable = playableOf(next, onlineSourceExtractor.extract(next));
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || gen != seqGeneration.get()) return;
                        seqExtracting = false;
                        playerController.addToQueue(playable);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || gen != seqGeneration.get()) return;
                        seqExtracting = false;
                        extendSequence(); // no se pudo: la siguiente
                    });
                }
            });
        } catch (RejectedExecutionException ignored) {
            seqExtracting = false;
        }
    }

    // ---- Menú Local | Remoto (biblioteca de la cuenta de Spotify) ----

    private static boolean isRemoteMode(int m) {
        return m == MODE_REMOTE_FAVORITES || m == MODE_REMOTE_PLAYLISTS || m == MODE_REMOTE_HISTORY;
    }

    @NonNull
    private View navButtonFor(int m) {
        switch (m) {
            case MODE_PLAYLISTS: return playlistsButton;
            case MODE_ONLINE: return onlineButton;
            case MODE_FAVORITES: return favoritesButton;
            case MODE_HISTORY: return historyButton;
            case MODE_REMOTE_FAVORITES: return remoteFavoritesButton;
            case MODE_REMOTE_PLAYLISTS: return remotePlaylistsButton;
            case MODE_REMOTE_HISTORY: return remoteHistoryButton;
            default: return songsButton;
        }
    }

    /** Muestra las secciones del lado elegido; Remoto solo existe con lo online activado. */
    private void applyNavSide() {
        if (navSideTabs == null) return;
        boolean online = appSettings.isOnlineSearchEnabled();
        boolean remote = online && remoteSide;
        navSideTabs.setVisibility(online ? View.VISIBLE : View.GONE);
        sectionLibraryLabel.setVisibility(online ? View.GONE : View.VISIBLE);
        navLocalTab.setSelected(!remote);
        navRemoteTab.setSelected(remote);
        int local = remote ? View.GONE : View.VISIBLE;
        int rem = remote ? View.VISIBLE : View.GONE;
        songsButton.setVisibility(local);
        favoritesButton.setVisibility(local);
        playlistsButton.setVisibility(local);
        historyButton.setVisibility(local);
        onlineButton.setVisibility(rem);
        remoteFavoritesButton.setVisibility(rem);
        remotePlaylistsButton.setVisibility(rem);
        remoteHistoryButton.setVisibility(rem);
        // Otra cuenta (o sesión cerrada): la caché remota ya no vale.
        String user = com.directozfy.spotify.SpotifySessionManager.getInstance(this).getCurrentUsername();
        if (!Objects.equals(user, remoteCacheUser)) {
            remoteSaved = null;
            remoteRecent = null;
            remotePlaylists = null;
            remoteCacheUser = user;
        }
        updateNavCounts();
        updateNavFocusEdges();
    }

    private void switchNavSide(boolean remote) {
        switchNavSide(remote, true);
    }

    /** @param moveFocus {@code false} si el foco debe quedarse en la pestaña (cambio al enfocar). */
    private void switchNavSide(boolean remote, boolean moveFocus) {
        remoteSide = remote;
        applyNavSide();
        if (remote) {
            showOnlineSearch();
            if (moveFocus) onlineButton.requestFocus();
        } else {
            showSongs();
            if (moveFocus) songsButton.requestFocus();
        }
    }

    private interface RemoteFetch<T> {
        T fetch() throws Exception;
    }

    /** Carga algo de la cuenta en segundo plano; solo se pinta si sigue siendo la petición vigente. */
    private <T> void fetchRemote(int forMode, @NonNull RemoteFetch<T> fetch, @NonNull Consumer<T> onResult) {
        if (!com.directozfy.spotify.SpotifySessionManager.getInstance(this).hasStoredCredentials()) {
            showRemoteMessage(getString(R.string.remote_login_required));
            return;
        }
        setLoading(true, getString(R.string.remote_loading));
        final int gen = remoteGeneration.incrementAndGet();
        try {
            remoteExecutor.execute(() -> {
                try {
                    T result = fetch.fetch();
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        onResult.accept(result);
                        if (gen == remoteGeneration.get() && mode == forMode) setLoading(false, null);
                    });
                } catch (Exception e) {
                    android.util.Log.w("MainActivity", "Biblioteca remota", e);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || gen != remoteGeneration.get() || mode != forMode) return;
                        showRemoteMessage(getString(R.string.remote_error, errorText(e)));
                    });
                }
            });
        } catch (RejectedExecutionException ignored) {
            setLoading(false, null);
        }
    }

    private void showRemoteMessage(@NonNull String message) {
        setLoading(false, null);
        shownSongs = new ArrayList<>();
        parkFocusBeforeHidingList();
        listView.setVisibility(View.GONE);
        statusText.setVisibility(View.VISIBLE);
        statusText.setText(message);
        countText.setText("");
    }

    @NonNull
    private List<Song> songsOf(@NonNull List<OnlineTrack> tracks) {
        List<Song> out = new ArrayList<>();
        for (OnlineTrack t : tracks) {
            out.add(onlineSavedSong(t.pageUrl, t.title, t.artistOrChannel, t.providerName,
                    t.durationMs, t.thumbnailUrl));
        }
        return out;
    }

    /** Lista de canciones de Spotify con el filtro de la sección. */
    private void renderRemoteSongs(int m, @NonNull List<Song> all, int emptyRes, @Nullable String note) {
        String q = sectionQuery[m].toLowerCase(Locale.ROOT);
        List<Song> out = new ArrayList<>();
        for (Song s : all) if (matchesQuery(q, s.title, s.artist)) out.add(s);
        String count = countLabel(out.size(), R.string.count_one_song, R.string.songs_count_only);
        if (note != null && !out.isEmpty()) count = count + "  ·  " + note;
        if (out.isEmpty() && !all.isEmpty()) {
            showRemoteMessage(getString(R.string.online_search_empty, sectionQuery[m]));
            return;
        }
        showSongList(out, count, emptyRes, false);
    }

    private void showRemoteFavorites() {
        enterMode(MODE_REMOTE_FAVORITES);
        if (remoteSaved != null) {
            renderRemoteSongs(MODE_REMOTE_FAVORITES, remoteSaved, R.string.remote_favorites_empty, null);
            return;
        }
        fetchRemote(MODE_REMOTE_FAVORITES, () -> songsOf(spotifyLibrary.getSavedTracks()), list -> {
            remoteSaved = list;
            updateNavCounts();
            if (mode == MODE_REMOTE_FAVORITES) {
                renderRemoteSongs(MODE_REMOTE_FAVORITES, list, R.string.remote_favorites_empty, null);
            }
        });
    }

    private void showRemoteHistory() {
        enterMode(MODE_REMOTE_HISTORY);
        if (remoteRecent != null) {
            renderRemoteSongs(MODE_REMOTE_HISTORY, remoteRecent, R.string.remote_history_empty,
                    getString(R.string.remote_history_hint));
            return;
        }
        fetchRemote(MODE_REMOTE_HISTORY, () -> songsOf(spotifyLibrary.getRecentTracks()), list -> {
            remoteRecent = list;
            updateNavCounts();
            if (mode == MODE_REMOTE_HISTORY) {
                renderRemoteSongs(MODE_REMOTE_HISTORY, list, R.string.remote_history_empty,
                        getString(R.string.remote_history_hint));
            }
        });
    }

    private void showRemotePlaylists() {
        enterMode(MODE_REMOTE_PLAYLISTS);
        if (remotePlaylists != null) {
            renderRemotePlaylists();
            return;
        }
        fetchRemote(MODE_REMOTE_PLAYLISTS, () -> {
            List<PlaylistManager.Playlist> out = new ArrayList<>();
            for (com.directozfy.core.spotify.SpotifyLibrary.RemotePlaylist rp : spotifyLibrary.getPlaylists()) {
                out.add(PlaylistManager.Playlist.remote(rp.uri, rp.name, rp.length, rp.imageUrl));
            }
            return out;
        }, list -> {
            remotePlaylists = list;
            updateNavCounts();
            if (mode == MODE_REMOTE_PLAYLISTS && openRemotePlaylistUri == null) renderRemotePlaylists();
        });
    }

    private void renderRemotePlaylists() {
        setLoading(false, null);
        List<PlaylistManager.Playlist> all = remotePlaylists != null ? remotePlaylists : new ArrayList<>();
        String q = sectionQuery[MODE_REMOTE_PLAYLISTS].toLowerCase(Locale.ROOT);
        List<PlaylistManager.Playlist> list = new ArrayList<>();
        for (PlaylistManager.Playlist p : all) if (matchesQuery(q, p.name)) list.add(p);
        countText.setText(countLabel(list.size(), R.string.count_one_playlist, R.string.playlists_count));
        if (list.isEmpty()) {
            showRemoteMessage(q.isEmpty() ? getString(R.string.remote_playlists_empty)
                    : getString(R.string.online_search_empty, sectionQuery[MODE_REMOTE_PLAYLISTS]));
            return;
        }
        swapAdapter(playlistAdapter);
        playlistAdapter.setPlaylists(list);
        statusText.setVisibility(View.GONE);
        listView.setVisibility(View.VISIBLE);
    }

    @Nullable
    private PlaylistManager.Playlist findRemotePlaylist(@Nullable String uri) {
        if (uri == null || remotePlaylists == null) return null;
        for (PlaylistManager.Playlist p : remotePlaylists) if (p.id.equals(uri)) return p;
        return null;
    }

    /** Carga (una vez) las canciones de una playlist remota y luego ejecuta {@code then}. */
    private void loadRemotePlaylist(@NonNull PlaylistManager.Playlist p, @NonNull Runnable then) {
        if (!p.entries.isEmpty()) {
            then.run();
            return;
        }
        int forMode = mode;
        fetchRemote(forMode, () -> spotifyLibrary.getPlaylistTracks(p.id), tracks -> {
            p.entries.clear();
            for (OnlineTrack t : tracks) p.entries.add(entryOf(t));
            p.remoteLength = p.entries.size();
            if (mode == MODE_REMOTE_PLAYLISTS && openRemotePlaylistUri == null) renderRemotePlaylists();
            then.run();
        });
    }

    private void openRemotePlaylist(@NonNull PlaylistManager.Playlist p, boolean focusFirst) {
        if (mode != MODE_REMOTE_PLAYLISTS) enterMode(MODE_REMOTE_PLAYLISTS);
        openRemotePlaylistUri = p.id;
        selectNav();
        backButton.setVisibility(View.VISIBLE);
        backButton.setText(p.name);
        sectionTitle.setVisibility(View.GONE);
        loadRemotePlaylist(p, () -> {
            if (mode != MODE_REMOTE_PLAYLISTS || !p.id.equals(openRemotePlaylistUri)) return;
            String q = sectionQuery[MODE_REMOTE_PLAYLISTS].toLowerCase(Locale.ROOT);
            List<Song> songs = new ArrayList<>();
            for (Song s : playlistSongs(p)) if (matchesQuery(q, s.title, s.artist)) songs.add(s);
            showSongList(songs, countLabel(songs.size(), R.string.count_one_song, R.string.playlist_songs_count),
                    R.string.playlist_empty, focusFirst);
        });
    }

    /** ⋮ de una playlist de Spotify: reproducir o copiarla como playlist local. */
    private void showRemotePlaylistMenu(@NonNull PlaylistManager.Playlist p) {
        List<String> items = java.util.Arrays.asList(getString(R.string.play),
                getString(R.string.playlist_copy_to_local));
        com.directozfy.ui.Modals.options(this, p.name, items, which -> {
            if (which == 0) {
                loadRemotePlaylist(p, () -> playPlaylist(p));
                return;
            }
            loadRemotePlaylist(p, () -> {
                PlaylistManager.Playlist created = playlistManager.upsertFromRemote(p);
                updateNavCounts();
                Notice.makeText(this, getString(R.string.playlist_copied_local, created.name, p.entries.size()),
                        Toast.LENGTH_LONG).show();
            });
        });
    }

    /** "Recargar desde Spotify" (el botón de actualizar, en las secciones remotas). */
    private void reloadRemote() {
        switch (mode) {
            case MODE_REMOTE_FAVORITES:
                remoteSaved = null;
                showRemoteFavorites();
                break;
            case MODE_REMOTE_HISTORY:
                remoteRecent = null;
                showRemoteHistory();
                break;
            case MODE_REMOTE_PLAYLISTS:
                PlaylistManager.Playlist open = findRemotePlaylist(openRemotePlaylistUri);
                if (open != null) {
                    open.entries.clear();
                    openRemotePlaylist(open, false);
                } else {
                    remotePlaylists = null;
                    showRemotePlaylists();
                }
                break;
            default:
                break;
        }
    }

    // ---- Playlists ----

    private void showPlaylists() {
        enterMode(MODE_PLAYLISTS);
        setLoading(false, null);
        String q = sectionQuery[MODE_PLAYLISTS].toLowerCase(Locale.ROOT);
        List<PlaylistManager.Playlist> list = new ArrayList<>();
        for (PlaylistManager.Playlist p : playlistManager.getAll()) {
            if (matchesQuery(q, p.name)) list.add(p);
        }
        updateNavCounts();
        countText.setText(countLabel(list.size(), R.string.count_one_playlist, R.string.playlists_count));
        if (list.isEmpty()) {
            parkFocusBeforeHidingList();
            listView.setVisibility(View.GONE);
            statusText.setVisibility(View.VISIBLE);
            statusText.setText(q.isEmpty() ? getString(R.string.playlists_empty)
                    : getString(R.string.online_search_empty, sectionQuery[MODE_PLAYLISTS]));
            return;
        }
        swapAdapter(playlistAdapter);
        playlistAdapter.setPlaylists(list);
        statusText.setVisibility(View.GONE);
        listView.setVisibility(View.VISIBLE);
    }

    /** "+ Nueva playlist" (junto a la lupa): pide el nombre, la crea y la enfoca. */
    private void createPlaylist() {
        promptPlaylistName(null, name -> {
            PlaylistManager.Playlist created = playlistManager.create(name);
            sectionQuery[MODE_PLAYLISTS] = "";
            loadSectionQuery();
            showPlaylists();
            // Foco en la playlist recién creada.
            listView.post(() -> {
                int at = -1;
                List<PlaylistManager.Playlist> all = playlistManager.getAll();
                for (int i = 0; i < all.size(); i++) if (all.get(i).id.equals(created.id)) at = i;
                if (at < 0) return;
                final int pos = at;
                listView.scrollToPosition(pos);
                listView.post(() -> {
                    RecyclerView.ViewHolder h = listView.findViewHolderForAdapterPosition(pos);
                    if (h != null) h.itemView.requestFocus();
                });
            });
        });
    }

    /**
     * Botón del menú lateral con el diseño de las filas: el icono, blanco, dentro de un bloque
     * cuadrado rosa del alto del botón, pegado al borde izquierdo.
     */
    private void styleNavIcon(@NonNull Button b) {
        android.graphics.drawable.Drawable[] cd = b.getCompoundDrawablesRelative();
        if (cd[0] == null) return;
        int size = b.getLayoutParams().height;
        if (size <= 0) size = Math.round(36 * getResources().getDisplayMetrics().density);
        android.graphics.drawable.Drawable icon = cd[0].mutate();
        // Filtro (no tinte): TextView reaplica su tinte a los compuestos y lo borraría.
        icon.setColorFilter(new android.graphics.PorterDuffColorFilter(
                ContextCompat.getColor(this, R.color.text), android.graphics.PorterDuff.Mode.SRC_IN));
        // Como el índice de las filas: rosa solo en la sección activa (o con el cursor encima).
        android.graphics.drawable.Drawable box = ContextCompat.getDrawable(this, R.drawable.selector_index);
        if (box == null) return;
        box = box.mutate();
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{box, icon});
        int inset = Math.round(size * 0.27f);
        ld.setLayerInset(1, inset, inset, inset, inset);
        ld.setBounds(0, 0, size, size);
        b.setCompoundDrawableTintList(null);
        b.setCompoundDrawablesRelative(ld, cd[1], cd[2], cd[3]);
    }

    private void openPlaylist(@NonNull String id, boolean focusFirst) {
        PlaylistManager.Playlist p = playlistManager.get(id);
        if (p == null) {
            showPlaylists();
            return;
        }
        if (mode != MODE_PLAYLISTS) enterMode(MODE_PLAYLISTS);
        openPlaylistId = id;
        selectNav();
        backButton.setVisibility(View.VISIBLE);
        addSongsButton.setVisibility(View.VISIBLE);
        addSongsSeparator.setVisibility(View.VISIBLE);
        if (newPlaylistButton.hasFocus()) addSongsButton.requestFocus();
        newPlaylistButton.setVisibility(View.GONE);
        sectionTitle.setText(p.name);
        // El nombre va dentro del botón atrás ("‹ Nombre"), no como título aparte.
        backButton.setText(p.name);
        sectionTitle.setVisibility(View.GONE);
        String q = sectionQuery[MODE_PLAYLISTS].toLowerCase(Locale.ROOT);
        List<Song> songs = new ArrayList<>();
        for (FavoritesManager.Entry e : p.entries) {
            Song s = songFromEntry(e);
            if (s == null || !matchesQuery(q, s.title, s.artist, s.album)) continue;
            songs.add(s);
        }
        showSongList(songs, countLabel(songs.size(), R.string.count_one_song, R.string.playlist_songs_count),
                R.string.playlist_empty, focusFirst);
    }

    // ---- Selector "Añadir canciones" (playlist) ----

    /**
     * Modal con secciones Canciones / Favoritos / Búsqueda / Historial para marcar rápido.
     * Lo que ya está en la playlist aparece marcado; arriba, el total; "Resumen" muestra
     * qué se añade y qué se quita antes de guardar.
     */
    private void showSongPicker(@NonNull String playlistId) {
        PlaylistManager.Playlist playlist = playlistManager.get(playlistId);
        if (playlist == null) return;
        final java.util.LinkedHashMap<String, FavoritesManager.Entry> checked = new java.util.LinkedHashMap<>();
        final java.util.Set<String> original = new java.util.HashSet<>();
        for (FavoritesManager.Entry e : playlist.entries) {
            checked.put(e.key, e);
            original.add(e.key);
        }

        // Secciones (pueden repetir canciones: una marca vale para todas). Lo que ya está en la
        // playlist no aparece: aquí solo se añade (se quita desde la playlist, con el menú ⋮).
        List<List<FavoritesManager.Entry>> sections = new ArrayList<>();
        List<FavoritesManager.Entry> songs = new ArrayList<>();
        for (Song s : allSongs) songs.add(entryOf(s));
        sections.add(songs);
        sections.add(new ArrayList<>(favoritesManager.getEntries()));
        List<FavoritesManager.Entry> search = new ArrayList<>();
        for (OnlineTrack t : onlineTracks) search.add(entryOf(t));
        sections.add(search);
        List<FavoritesManager.Entry> hist = new ArrayList<>();
        for (HistoryManager.HistoryEntry h : historyManager.getAll()) {
            boolean online = !"local".equals(h.provider)
                    && (h.originalUrl.startsWith("http://") || h.originalUrl.startsWith("https://")
                    || h.originalUrl.startsWith("spotify:"));
            if (online) {
                hist.add(new FavoritesManager.Entry(h.originalUrl, h.title, h.artist, h.provider,
                        h.provider, h.artworkUrl, h.durationMs));
            } else {
                Song local = findLocalSong(h.uri);
                if (local != null) hist.add(entryOf(local));
            }
        }
        sections.add(hist);
        for (List<FavoritesManager.Entry> sec : sections) sec.removeIf(e -> original.contains(e.key));
        int[] tabLabels = {R.string.picker_tab_songs, R.string.picker_tab_favorites,
                R.string.picker_tab_search, R.string.picker_tab_history};

        float d = getResources().getDisplayMetrics().density;
        // Modal estándar: cuerpo + barra inferior (Guardar · Resumen ··· Cancelar).
        com.directozfy.ui.Modals.Frame frame = com.directozfy.ui.Modals.custom(this,
                getString(R.string.picker_title, playlist.name));
        LinearLayout root = frame.body();
        TextView total = frame.text("", 15, R.color.accent);
        total.setPadding(0, 0, 0, (int) (10 * d));
        root.addView(total);

        LinearLayout tabs = new LinearLayout(this);
        Button[] tabButtons = new Button[4];
        for (int i = 0; i < 4; i++) {
            Button b = new Button(new androidx.appcompat.view.ContextThemeWrapper(this, R.style.Widget_Directo_Button), null, 0);
            b.setGravity(android.view.Gravity.CENTER);
            b.setId(View.generateViewId());
            // Sección activa: como en el menú lateral (barra de acento a la izquierda).
            b.setBackgroundResource(R.drawable.selector_nav);
            b.setTextSize(13);
            b.setPadding((int) (6 * d), 0, (int) (6 * d), 0);
            b.setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, (int) (44 * d), 1f);
            if (i > 0) lp.leftMargin = (int) (6 * d);
            tabs.addView(b, lp);
            tabButtons[i] = b;
        }
        tabButtons[3].setNextFocusRightId(tabButtons[3].getId());
        root.addView(tabs);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight((int) (3 * d));
        // Filas con foco propio: con itemsCanFocus=false el ListView ignora el OK del D-pad
        // cuando la fila es enfocable (AbsListView.keyPressed) y no había clic.
        list.setItemsCanFocus(true);
        // Alto fijo: el modal no crece ni se encoge al cambiar de sección. Una sección vacía
        // muestra una fila "vacía" (enfocable, con ◀ ▶) en lugar de quitar la lista.
        // A 1080p (540 dp de alto) 320 dp no cabían con el resto y Android aplastaba la barra
        // inferior: la lista ocupa como mucho la mitad del alto de la pantalla.
        int listH = Math.min((int) (320 * d), Math.round(getResources().getDisplayMetrics().heightPixels * 0.5f));
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, listH);
        listLp.topMargin = (int) (8 * d);
        root.addView(list, listLp);

        final int[] current = {-1};
        final java.util.function.IntConsumer[] switchTo = new java.util.function.IntConsumer[1];
        Runnable updateCounts = () -> {
            int added = 0;
            for (String k : checked.keySet()) if (!original.contains(k)) added++;
            total.setText(getString(R.string.picker_total, checked.size(), added));
            for (int i = 0; i < 4; i++) {
                int n = 0;
                for (FavoritesManager.Entry e : sections.get(i)) if (checked.containsKey(e.key)) n++;
                tabButtons[i].setText(getString(tabLabels[i], n) .replace(")", "/" + sections.get(i).size() + ")"));
            }
        };
        java.util.function.IntConsumer showSection = idx -> {
            if (current[0] == idx) return;
            current[0] = idx;
            for (int i = 0; i < 4; i++) tabButtons[i].setSelected(i == idx);
            List<FavoritesManager.Entry> items = sections.get(idx);
            PickerRows adapter = new PickerRows(list, items, checked, switchTo[0], idx);
            list.setAdapter(adapter);
            list.setOnItemClickListener((parent, v, position, id) -> {
                if (position < 0 || position >= items.size()) return; // fila "vacía"
                FavoritesManager.Entry e = items.get(position);
                if (checked.remove(e.key) == null) checked.put(e.key, e);
                // En sitio: la fila conserva el foco.
                v.setActivated(checked.containsKey(e.key));
                updateCounts.run();
                // Los contadores cambian el texto de las pestañas y la lista se vuelve a maquetar:
                // devolver el foco a esta misma fila si se movió.
                list.post(() -> {
                    View row = list.getChildAt(position - list.getFirstVisiblePosition());
                    if (row != null && !row.isFocused()) row.requestFocus();
                });
            });
        };
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            tabButtons[i].setOnFocusChangeListener((v, f) -> { if (f) showSection.accept(idx); });
            tabButtons[i].setOnClickListener(v -> showSection.accept(idx));
        }
        // ◀ ▶ desde una fila: sección anterior/siguiente (sin saltar del primero al último) y
        // directo al primer elemento de la nueva sección (o a su fila "vacía"). Mientras se
        // cambia la lista, el foco espera en el total (sin borde de foco, no se ve): antes pasaba
        // por la pestaña y se veía un salto título → primer elemento.
        switchTo[0] = target -> {
            if (target < 0 || target > 3 || target == current[0]) return;
            total.setFocusable(true);
            total.requestFocus();
            showSection.accept(target);
            list.setSelection(0);
            list.post(() -> {
                View c = list.getChildAt(0);
                if (c != null) c.requestFocus();
                else tabButtons[target].requestFocus();
                total.setFocusable(false);
            });
        };
        updateCounts.run();
        showSection.accept(0);

        Button save = frame.addStart(getString(R.string.picker_save));
        Button summary = frame.addStart(getString(R.string.picker_summary));
        Button cancel = frame.addEnd(getString(R.string.cancel));
        save.setOnClickListener(v -> {
            frame.dismiss();
            List<FavoritesManager.Entry> out = new ArrayList<>();
            for (FavoritesManager.Entry e : playlist.entries) if (checked.containsKey(e.key)) out.add(e);
            for (FavoritesManager.Entry e : checked.values()) if (!original.contains(e.key)) out.add(e);
            playlistManager.setEntries(playlistId, out);
            playlistManager.setLastUsed(playlistId);
            Notice.makeText(this, getString(R.string.picker_saved, out.size()), Toast.LENGTH_SHORT).show();
            if (mode == MODE_PLAYLISTS && playlistId.equals(openPlaylistId)) openPlaylist(playlistId, false);
        });
        cancel.setOnClickListener(v -> frame.dismiss());
        summary.setOnClickListener(v -> {
            StringBuilder sb = new StringBuilder();
            List<String> addedNames = new ArrayList<>();
            for (FavoritesManager.Entry e : checked.values()) if (!original.contains(e.key)) addedNames.add(e.title);
            List<String> removedNames = new ArrayList<>();
            for (FavoritesManager.Entry e : playlist.entries) if (!checked.containsKey(e.key)) removedNames.add(e.title);
            if (!addedNames.isEmpty()) {
                sb.append(getString(R.string.picker_summary_title)).append(" (").append(addedNames.size()).append("):\n");
                for (String n : addedNames) sb.append("＋ ").append(n).append('\n');
            }
            if (!removedNames.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(getString(R.string.picker_summary_removed)).append(" (").append(removedNames.size()).append("):\n");
                for (String n : removedNames) sb.append("－ ").append(n).append('\n');
            }
            com.directozfy.ui.Modals.message(this, getString(R.string.picker_summary),
                    sb.length() == 0 ? getString(R.string.picker_summary_none) : sb.toString().trim());
        });
        frame.show(560);
        frame.focus(tabButtons[0]);
    }

    /** Filas del selector "Añadir canciones": casilla a la derecha; ◀ ▶ cambian de sección. */
    private final class PickerRows extends android.widget.BaseAdapter {
        private final ListView list;
        private final List<FavoritesManager.Entry> items;
        private final java.util.Map<String, FavoritesManager.Entry> checked;
        @Nullable private final java.util.function.IntConsumer switchTo;
        private final int section;

        PickerRows(@NonNull ListView list, @NonNull List<FavoritesManager.Entry> items,
                   @NonNull java.util.Map<String, FavoritesManager.Entry> checked,
                   @Nullable java.util.function.IntConsumer switchTo, int section) {
            this.list = list;
            this.items = items;
            this.checked = checked;
            this.switchTo = switchTo;
            this.section = section;
        }

        /** Sección vacía: una sola fila que lo dice (así ◀ ▶ siguen funcionando). */
        @Override public int getCount() { return Math.max(1, items.size()); }
        @Override public Object getItem(int i) { return i < items.size() ? items.get(i) : null; }
        @Override public long getItemId(int i) { return i; }

        @NonNull
        @Override
        public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            View v = convertView != null ? convertView
                    : LayoutInflater.from(MainActivity.this).inflate(R.layout.item_picker_row, parent, false);
            boolean emptyRow = items.isEmpty();
            FavoritesManager.Entry e = emptyRow ? null : items.get(position);
            ((TextView) v.findViewById(R.id.row_index)).setText(emptyRow ? "" : String.valueOf(position + 1));
            TextView t = v.findViewById(R.id.row_text);
            t.setText(emptyRow ? getString(R.string.picker_empty)
                    : e.title + (Song.isUnknownArtist(e.artist) ? "" : "  —  " + e.artist));
            t.setTextColor(ContextCompat.getColor(MainActivity.this, emptyRow ? R.color.text2 : R.color.text));
            v.findViewById(R.id.row_check).setVisibility(emptyRow ? View.INVISIBLE : View.VISIBLE);
            v.setActivated(!emptyRow && checked.containsKey(e.key));
            v.setOnClickListener(x -> { if (!emptyRow) list.performItemClick(x, position, position); });
            com.directozfy.ui.TextScroll.bindRow(v, t);
            v.setOnKeyListener((x, code, ev) -> {
                // OK marca/desmarca al pulsar, sin esperar al clic: el texto largo de la fila
                // empieza a desplazarse, la lista se vuelve a maquetar y Android cancelaba el
                // clic pendiente (solo funcionaba en filas cortas). Se consume también al soltar
                // para que el ListView no lo trate como suyo (movía el foco a otra fila).
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                        || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0 && !emptyRow) {
                        list.performItemClick(x, position, position);
                    }
                    return true;
                }
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (switchTo != null) switchTo.accept(section + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1));
                    return true;
                }
                return false;
            });
            return v;
        }
    }

    private interface NameCallback { void onName(@NonNull String name); }

    private void promptPlaylistName(@Nullable String current, @NonNull NameCallback cb) {
        com.directozfy.ui.Modals.input(this,
                getString(current == null ? R.string.playlist_new : R.string.playlist_rename),
                current, getString(R.string.playlist_name_hint),
                getString(current == null ? R.string.playlist_create : R.string.playlist_rename),
                current == null ? nextPlaylistName() : null,
                cb::onName);
    }

    /** "Playlist N": el primer número libre a partir del total de playlists + 1. */
    @NonNull
    private String nextPlaylistName() {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (PlaylistManager.Playlist p : playlistManager.getAll()) names.add(p.name.trim().toLowerCase(Locale.ROOT));
        int n = names.size() + 1;
        while (names.contains(getString(R.string.playlist_default_name, n).toLowerCase(Locale.ROOT))) n++;
        return getString(R.string.playlist_default_name, n);
    }

    private void showPlaylistMenu(@NonNull PlaylistManager.Playlist p) {
        List<String> items = new ArrayList<>(java.util.Arrays.asList(getString(R.string.playlist_rename),
                getString(R.string.playlist_delete)));
        // Copiar a Spotify: solo con lo online activo, sesión guardada y algo que copiar.
        final boolean canCopy = appSettings.isOnlineSearchEnabled() && !p.entries.isEmpty()
                && com.directozfy.spotify.SpotifySessionManager.getInstance(this).hasStoredCredentials();
        if (canCopy) items.add(getString(R.string.playlist_copy_to_spotify));
        com.directozfy.ui.Modals.options(this, p.name, items, which -> {
            if (which == 2 && canCopy) {
                copyPlaylistToSpotify(p);
            } else if (which == 0) {
                promptPlaylistName(p.name, name -> {
                    playlistManager.rename(p.id, name);
                    showPlaylists();
                });
            } else {
                com.directozfy.ui.Modals.confirm(this, getString(R.string.playlist_delete),
                        getString(R.string.playlist_delete_confirm, p.name), getString(R.string.delete_confirm),
                        () -> {
                            playlistManager.delete(p.id);
                            showPlaylists();
                            playlistsButton.requestFocus();
                        });
            }
        });
    }

    /**
     * Crea en la cuenta de Spotify una copia privada de la playlist local. Las canciones de Spotify
     * pasan tal cual; las demás se buscan ("artista título", primer resultado) al ritmo de
     * {@link com.directozfy.core.online.SearchThrottle}. Las que no se encuentran se omiten y se avisa.
     */
    private void copyPlaylistToSpotify(@NonNull PlaylistManager.Playlist p) {
        final List<FavoritesManager.Entry> entries = new ArrayList<>(p.entries);
        final String name = p.name;
        int toSearch = 0;
        for (FavoritesManager.Entry e : entries) if (!e.key.startsWith("spotify:track:")) toSearch++;
        final long perSearch = com.directozfy.core.online.SearchThrottle.MIN_INTERVAL_MS;
        Notice.makeText(this, getString(R.string.playlist_copy_spotify_started, name, toSearch,
                (int) (toSearch * perSearch / 1000L)), Toast.LENGTH_LONG).show();
        try {
            remoteExecutor.execute(() -> {
                String message;
                try {
                    com.directozfy.core.spotify.SpotifySearchProvider search =
                            new com.directozfy.core.spotify.SpotifySearchProvider(
                                    com.directozfy.spotify.SpotifySessionManager.getInstance(getApplicationContext()));
                    com.directozfy.core.online.SearchThrottle throttle = com.directozfy.core.online.SearchThrottle.get();
                    List<String> uris = new ArrayList<>();
                    int missing = 0;
                    for (FavoritesManager.Entry e : entries) {
                        if (e.key.startsWith("spotify:track:")) {
                            uris.add(e.key);
                            continue;
                        }
                        long wait = throttle.waitMs();
                        if (wait > com.directozfy.core.online.SearchThrottle.MAX_AUTO_WAIT_MS) {
                            throw new java.io.IOException(getString(R.string.online_search_limited));
                        }
                        if (wait > 0) Thread.sleep(wait);
                        throttle.onRequest();
                        String query = (e.artist + " " + e.title).trim();
                        List<OnlineTrack> found = query.isEmpty() ? new ArrayList<>() : search.search(query, 0);
                        if (!found.isEmpty() && found.get(0).pageUrl.startsWith("spotify:track:")) {
                            uris.add(found.get(0).pageUrl);
                        } else {
                            missing++;
                        }
                    }
                    if (uris.isEmpty()) {
                        message = getString(R.string.playlist_copy_spotify_none, name);
                    } else {
                        spotifyLibrary.createPlaylist(name, uris);
                        remotePlaylists = null; // la lista remota se vuelve a pedir
                        message = missing == 0
                                ? getString(R.string.playlist_copied_spotify, name, uris.size())
                                : getString(R.string.playlist_copied_spotify_missing, name, uris.size(), missing);
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception ex) {
                    android.util.Log.w("MainActivity", "Copiar a Spotify", ex);
                    message = getString(R.string.playlist_copy_spotify_error, errorText(ex));
                }
                final String msg = message;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Notice.makeText(this, msg, Toast.LENGTH_LONG).show();
                });
            });
        } catch (RejectedExecutionException ignored) {
            // La actividad se está cerrando.
        }
    }

    /** Elige (o crea) una playlist y añade la entrada. "Nueva playlist" va abajo a la izquierda. */
    private void addToPlaylist(@NonNull FavoritesManager.Entry entry) {
        List<PlaylistManager.Playlist> all = playlistManager.getAll();
        List<String> labels = new ArrayList<>();
        for (PlaylistManager.Playlist p : all) labels.add(p.name);
        com.directozfy.ui.Modals.list(this, getString(R.string.playlist_choose))
                .items(labels)
                .empty(getString(R.string.playlist_none_yet))
                .startAction("＋ " + getString(R.string.playlist_new), () ->
                        promptPlaylistName(null, name -> {
                            PlaylistManager.Playlist created = playlistManager.create(name);
                            playlistManager.add(created.id, entry);
                            playlistManager.setLastUsed(created.id);
                            Notice.makeText(this, getString(R.string.playlist_added, created.name),
                                    Toast.LENGTH_SHORT).show();
                            if (mode == MODE_PLAYLISTS) rerenderSection();
                        }))
                .onPick(which -> addToKnownPlaylist(all.get(which), entry))
                .show();
    }

    /** Añade a una playlist concreta y la recuerda como "última" para el acceso rápido. */
    private void addToKnownPlaylist(@NonNull PlaylistManager.Playlist p, @NonNull FavoritesManager.Entry entry) {
        boolean added = playlistManager.add(p.id, entry);
        playlistManager.setLastUsed(p.id);
        Notice.makeText(this, getString(added ? R.string.playlist_added : R.string.playlist_already,
                p.name), Toast.LENGTH_SHORT).show();
        if (mode == MODE_PLAYLISTS) rerenderSection();
    }

    /** Opción rápida "Añadir a «X»" (la última playlist usada), antes de "Añadir a playlist". */
    private void addLastPlaylistOption(@NonNull List<String> labels, @NonNull List<Runnable> actions,
                                       @NonNull FavoritesManager.Entry entry) {
        PlaylistManager.Playlist last = playlistManager.getLastUsed();
        if (last == null) return;
        if (mode == MODE_PLAYLISTS && last.id.equals(openPlaylistId)) return;
        labels.add(getString(R.string.menu_add_to_last, last.name));
        actions.add(() -> addToKnownPlaylist(last, entry));
    }

    // ---- Botones de las filas: función rápida, ▶ y ⬇ de la playlist ----

    /**
     * Acción del botón rápido para una canción de la lista. En "Canciones" siempre ⭐; en las
     * demás, la de Configuración, o ⭐ si no sirve para esa canción (no se muestran botones que
     * no funcionen).
     */
    @NonNull
    private String quickFor(@NonNull Song s) {
        if (mode == MODE_SONGS || "missing".equals(s.source)) return AppSettings.QUICK_FAVORITE;
        String q = appSettings.getQuickAction();
        switch (q) {
            case AppSettings.QUICK_OTHER_PROVIDER:
                return s.isOnline() && appSettings.isOnlineSearchEnabled()
                        && com.directozfy.online.OnlineSearchCoordinator.hasAlternatives(this)
                        ? q : AppSettings.QUICK_FAVORITE;
            case AppSettings.QUICK_DOWNLOAD:
                return downloadsAvailable() ? q : AppSettings.QUICK_FAVORITE;
            default:
                return q;
        }
    }

    @NonNull
    private String quickFor(@NonNull OnlineTrack t) {
        String q = appSettings.getQuickAction();
        if (AppSettings.QUICK_DOWNLOAD.equals(q) && !downloadsAvailable()) return AppSettings.QUICK_FAVORITE;
        return q;
    }

    private void tintRowIcon(@NonNull ImageButton b, int colorRes) {
        b.setImageTintList(ContextCompat.getColorStateList(this, colorRes));
    }

    /** Icono de descarga: verde si ya está descargada, acento si está en curso. */
    private void paintDownloadIcon(@NonNull ImageButton b, boolean downloaded, boolean active) {
        // Descargada: check verde (no la flecha de descarga en verde, que parecía un botón).
        b.setImageResource(downloaded ? R.drawable.ic_mdi_check : R.drawable.ic_download);
        if (downloaded) b.setImageTintList(android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.downloaded)));
        else if (active) b.setImageTintList(android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.accent)));
        else tintRowIcon(b, R.color.item_text);
        b.setContentDescription(getString(downloaded ? R.string.download_on_device : R.string.menu_download));
    }

    /** Pinta el botón rápido. {@code song} o {@code track}: uno de los dos. */
    private void bindQuickButton(@NonNull ImageButton b, @NonNull String q, @Nullable Song song,
                                 @Nullable OnlineTrack track) {
        b.setVisibility(View.VISIBLE);
        switch (q) {
            case AppSettings.QUICK_PLAY_NEXT:
                b.setImageResource(R.drawable.ic_next);
                tintRowIcon(b, R.color.item_text);
                b.setContentDescription(getString(R.string.menu_play_next));
                return;
            case AppSettings.QUICK_QUEUE:
                b.setImageResource(R.drawable.ic_queue);
                tintRowIcon(b, R.color.item_text);
                b.setContentDescription(getString(R.string.menu_add_queue));
                return;
            case AppSettings.QUICK_PLAYLIST:
                b.setImageResource(R.drawable.ic_playlist);
                tintRowIcon(b, R.color.item_text);
                b.setContentDescription(getString(R.string.menu_add_playlist));
                return;
            case AppSettings.QUICK_OTHER_PROVIDER:
                b.setImageResource(R.drawable.ic_search);
                tintRowIcon(b, R.color.item_text);
                b.setContentDescription(getString(R.string.menu_other_provider));
                return;
            case AppSettings.QUICK_DOWNLOAD:
                if (track != null) {
                    paintDownloadIcon(b, isDownloaded(track.title, track.artistOrChannel),
                            com.directozfy.core.data.DownloadQueue.isActive(track.pageUrl));
                } else if (song != null) {
                    boolean online = song.isOnline();
                    paintDownloadIcon(b, !online || isDownloaded(song.title, song.artist),
                            online && com.directozfy.core.data.DownloadQueue.isActive(song.favoriteKey()));
                }
                return;
            default:
                boolean fav = track != null ? favoritesManager.isFavorite(track.pageUrl)
                        : song != null && favoritesManager.isFavorite(song);
                b.setImageTintList(null);
                b.setImageResource(fav ? R.drawable.ic_star : R.drawable.ic_star_outline);
                b.setContentDescription(getString(R.string.favorite_action));
        }
    }

    /** Ejecuta la función rápida y vuelve a pintar el botón en sitio. */
    private void runQuick(@NonNull ImageButton b, @NonNull String q, @Nullable Song song,
                          @Nullable OnlineTrack track) {
        if (song == null && track == null) return;
        switch (q) {
            case AppSettings.QUICK_PLAY_NEXT:
                if (track != null) playNextTrack(track); else playNextSong(song);
                return;
            case AppSettings.QUICK_QUEUE:
                if (track != null) queueTrack(track); else queueSong(song);
                return;
            case AppSettings.QUICK_PLAYLIST:
                addToPlaylist(track != null ? entryOf(track) : entryOf(song));
                return;
            case AppSettings.QUICK_OTHER_PROVIDER:
                chooseOtherProvider(track != null ? track : trackOf(song));
                return;
            case AppSettings.QUICK_DOWNLOAD:
                if (track != null) downloadOnlineTrack(track);
                else downloadFromRow(song, b);
                bindQuickButton(b, q, song, track);
                return;
            default:
                boolean on;
                if (track != null) {
                    on = favoritesManager.toggle(track.pageUrl, track.title, track.artistOrChannel,
                            track.providerName, track.thumbnailUrl, track.durationMs);
                } else {
                    on = favoritesManager.toggle(song);
                }
                Notice.makeText(this, on ? R.string.added_to_favorites : R.string.removed_from_favorites,
                        Toast.LENGTH_SHORT).show();
                updateNavCounts();
                bindQuickButton(b, q, song, track);
                if (track == null && mode == MODE_FAVORITES) {
                    swappingList = true;
                    try { showFavorites(); } finally { swappingList = false; }
                }
        }
    }

    private void downloadFromRow(@NonNull Song s, @NonNull ImageButton b) {
        if (!s.isOnline() || isDownloaded(s.title, s.artist)) {
            Notice.makeText(this, R.string.download_on_device, Toast.LENGTH_SHORT).show();
            return;
        }
        downloadOnlineTrack(trackOf(s));
    }

    /** Canciones de una playlist que existen (las locales borradas no se cuentan). */
    @NonNull
    private List<Song> playlistSongs(@NonNull PlaylistManager.Playlist p) {
        List<Song> out = new ArrayList<>();
        for (FavoritesManager.Entry e : p.entries) {
            Song s = songFromEntry(e);
            if (s != null) out.add(s);
        }
        return out;
    }

    /**
     * ⬇ de la playlist: verde si todas sus canciones ya están en el dispositivo (locales o
     * descargadas); acento si alguna se está descargando. Sin descargas activadas solo se
     * muestra si ya está completa (como indicador).
     */
    private void bindPlaylistDownload(@NonNull PlaylistManager.Playlist p, @NonNull ImageButton b) {
        // Playlist de Spotify sin abrir: se juzga por su copia local (si ya se descargó antes);
        // si no la hay, ⬇ sin marcar (al pulsarlo se cargan sus canciones y se descargan).
        PlaylistManager.Playlist judged = p;
        if (p.isRemote() && p.entries.isEmpty()) {
            PlaylistManager.Playlist copy = playlistManager.findCopyOf(p);
            if (copy == null || copy.entries.isEmpty()) {
                boolean show = downloadsAvailable();
                b.setVisibility(show ? View.VISIBLE : View.GONE);
                if (show) paintDownloadIcon(b, false, false);
                return;
            }
            judged = copy;
        }
        boolean all = true, active = false;
        for (Song s : playlistSongs(judged)) {
            if (!s.isOnline()) continue;
            if (com.directozfy.core.data.DownloadQueue.isActive(s.favoriteKey())) active = true;
            if (!isDownloaded(s.title, s.artist)) all = false;
        }
        boolean show = all || downloadsAvailable();
        b.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) paintDownloadIcon(b, all, active);
    }

    /** Descarga las canciones online de la playlist que aún no están descargadas. */
    private void downloadPlaylist(@NonNull PlaylistManager.Playlist p, @NonNull ImageButton b) {
        if (p.isRemote()) {
            // Playlist de Spotify: se cargan sus canciones, se guarda (o actualiza) su copia en
            // Playlists locales y se descargan las que falten.
            if (!downloadsAvailable()) return;
            loadRemotePlaylist(p, () -> {
                PlaylistManager.Playlist local = playlistManager.upsertFromRemote(p);
                updateNavCounts();
                Notice.makeText(this, getString(R.string.playlist_saved_local, local.name),
                        Toast.LENGTH_SHORT).show();
                downloadPlaylistSongs(p, b);
            });
            return;
        }
        downloadPlaylistSongs(p, b);
    }

    private void downloadPlaylistSongs(@NonNull PlaylistManager.Playlist p, @NonNull ImageButton b) {
        List<OnlineTrack> pending = new ArrayList<>();
        for (Song s : playlistSongs(p)) {
            if (!s.isOnline() || isDownloaded(s.title, s.artist) || com.directozfy.core.data.DownloadQueue.isActive(s.favoriteKey())) continue;
            pending.add(trackOf(s));
        }
        if (pending.isEmpty()) {
            boolean anyActive = false;
            for (Song s : playlistSongs(p)) anyActive |= s.isOnline() && com.directozfy.core.data.DownloadQueue.isActive(s.favoriteKey());
            Notice.makeText(this, anyActive ? R.string.download_in_progress : R.string.download_on_device,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (!downloadsAvailable()) return;
        for (OnlineTrack t : pending) downloadOnlineTrack(t);
        bindPlaylistDownload(p, b);
    }

    /** ▶ de la playlist: la reproduce desde la primera canción y abre el reproductor. */
    private void playPlaylist(@NonNull PlaylistManager.Playlist p) {
        // Ya con las descargas en lugar de las online: la clave que se espera es la que sonará.
        List<Song> songs = preferDownloaded(playlistSongs(p));
        if (songs.isEmpty()) {
            Notice.makeText(this, R.string.playlist_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        Song first = songs.get(0);
        playSequence(songs, 0);
        final String key = first.favoriteKey();
        showPlayerDialog();
        setPlayerPending(s -> key.equals(s.favoriteKey()));
    }

    /** Repinta los botones de las filas visibles (descarga terminada, ajustes cambiados). */
    private void refreshRowButtons() {
        if (listView == null) return;
        RecyclerView.Adapter<?> a = listView.getAdapter();
        if (a == songAdapter) songAdapter.refreshButtons(listView);
        else if (a == onlineAdapter) onlineAdapter.refreshButtons(listView);
        else if (a == playlistAdapter) playlistAdapter.refreshButtons(listView);
    }

    // ---- Número de descargas en curso (botón del gestor) ----

    @Nullable private CountDrawable managerCount;
    private int shownDownloadCount = -1;
    private final Runnable downloadBadgeTick = this::updateDownloadBadge;

    /** Actualiza el número; mientras haya descargas se revisa cada segundo. */
    private void updateDownloadBadge() {
        handler.removeCallbacks(downloadBadgeTick);
        if (managerCount == null || managerButton == null) return;
        int n = com.directozfy.core.data.DownloadQueue.activeCount();
        if (n != shownDownloadCount) {
            boolean fewer = shownDownloadCount > n;
            shownDownloadCount = n;
            String text = n > 0 ? String.valueOf(n) : "";
            managerCount.text = text;
            managerCount.setBounds(0, 0, managerCount.getIntrinsicWidth(), managerCount.getIntrinsicHeight());
            android.graphics.drawable.Drawable[] cd = managerButton.getCompoundDrawablesRelative();
            managerButton.setCompoundDrawablesRelative(cd[0], null, text.isEmpty() ? null : managerCount, null);
            // Terminó alguna: el ⬇ de su fila pasa a verde.
            if (fewer) refreshRowButtons();
        }
        if (n > 0) handler.postDelayed(downloadBadgeTick, 1000L);
    }

    // ---- Menús contextuales (OK mantenido o botón ⋮) ----

    private void playNextSong(@NonNull Song song) {
        if (song.isOnline()) { playNextTrack(trackOf(song)); return; }
        playerController.playNext(song);
        Notice.makeText(this, R.string.toast_play_next, Toast.LENGTH_SHORT).show();
    }

    private void queueSong(@NonNull Song song) {
        if (song.isOnline()) { queueTrack(trackOf(song)); return; }
        playerController.addToQueue(song);
        Notice.makeText(this, R.string.toast_added_queue, Toast.LENGTH_SHORT).show();
    }

    private void playNextTrack(@NonNull OnlineTrack track) {
        extractThen(track, s -> {
            playerController.playNext(s);
            Notice.makeText(this, R.string.toast_play_next, Toast.LENGTH_SHORT).show();
        });
    }

    private void queueTrack(@NonNull OnlineTrack track) {
        extractThen(track, s -> {
            playerController.addToQueue(s);
            Notice.makeText(this, R.string.toast_added_queue, Toast.LENGTH_SHORT).show();
        });
    }

    private void showSongMenu(@NonNull Song song) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(getString(R.string.menu_play_next));
        actions.add(() -> playNextSong(song));
        labels.add(getString(R.string.menu_add_queue));
        actions.add(() -> queueSong(song));
        addLastPlaylistOption(labels, actions, entryOf(song));
        labels.add(getString(R.string.menu_add_playlist));
        actions.add(() -> addToPlaylist(entryOf(song)));
        if (mode == MODE_PLAYLISTS && openPlaylistId != null) {
            final String pid = openPlaylistId;
            labels.add(getString(R.string.menu_remove_playlist));
            actions.add(() -> {
                playlistManager.remove(pid, song.favoriteKey());
                openPlaylist(pid, false);
            });
        }
        if (song.isOnline()) {
            if (appSettings.isOnlineSearchEnabled()
                    && com.directozfy.online.OnlineSearchCoordinator.hasAlternatives(this)) {
                labels.add(getString(R.string.menu_other_provider));
                actions.add(() -> chooseOtherProvider(trackOf(song)));
            }
            if (downloadsAvailable()) {
                labels.add(getString(R.string.menu_download));
                actions.add(() -> downloadOnlineTrack(trackOf(song)));
            }
        } else {
            labels.add(getString(R.string.menu_delete));
            actions.add(() -> deleteSong(song));
        }
        showMenu(song.displayTitle(), labels, actions);
    }

    private void showOnlineMenu(@NonNull OnlineTrack track) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(getString(R.string.menu_play_next));
        actions.add(() -> playNextTrack(track));
        labels.add(getString(R.string.menu_add_queue));
        actions.add(() -> queueTrack(track));
        addLastPlaylistOption(labels, actions, entryOf(track));
        labels.add(getString(R.string.menu_add_playlist));
        actions.add(() -> addToPlaylist(entryOf(track)));
        if (com.directozfy.online.OnlineSearchCoordinator.hasAlternatives(this)) {
            labels.add(getString(R.string.menu_other_provider));
            actions.add(() -> chooseOtherProvider(track));
        }
        if (downloadsAvailable()) {
            labels.add(getString(R.string.menu_download));
            actions.add(() -> downloadOnlineTrack(track));
        }
        showMenu(track.title, labels, actions);
    }

    /** Menú ⋮ abierto (se cierra cuando "Buscar en otro proveedor" abre su propio modal). */
    @Nullable private com.directozfy.ui.Modals.Frame openMenu;

    private void showMenu(@NonNull String title, @NonNull List<String> labels, @NonNull List<Runnable> actions) {
        List<String> hints = new ArrayList<>();
        for (String l : labels) hints.add(menuHint(l));
        String other = getString(R.string.menu_other_provider);
        openMenu = com.directozfy.ui.Modals.list(this, title)
                .items(labels)
                .hints(hints)
                .keepOpen(i -> other.equals(labels.get(i)))
                .onPick(which -> actions.get(which).run())
                .show();
    }

    /** Explicación de cada opción del menú ⋮ (panel lateral). */
    @NonNull
    private String menuHint(@NonNull String label) {
        int[][] map = {
                {R.string.menu_play_next, R.string.hint_menu_play_next},
                {R.string.menu_add_queue, R.string.hint_menu_add_queue},
                {R.string.menu_add_playlist, R.string.hint_menu_add_playlist},
                {R.string.menu_remove_playlist, R.string.hint_menu_remove_playlist},
                {R.string.menu_other_provider, R.string.hint_menu_other_provider},
                {R.string.menu_download, R.string.hint_menu_download},
                {R.string.menu_delete, R.string.hint_menu_delete}};
        for (int[] m : map) if (getString(m[0]).equals(label)) return getString(m[1]);
        return getString(R.string.hint_menu_add_last);
    }

    /** Busca la misma canción en los otros proveedores y deja elegir cuál reproducir. */
    private void chooseOtherProvider(@NonNull OnlineTrack track) {
        Notice.makeText(this, R.string.other_provider_searching, Toast.LENGTH_SHORT).show();
        String query = new Song(0, track.title, track.artistOrChannel, null, 0, Uri.EMPTY, "online")
                .displayTitle();
        try {
            onlineExecutor.execute(() -> {
                List<OnlineTrack> found = onlineSearchCoordinator.searchOtherProviders(query, track.providerId, 4);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (found.isEmpty()) {
                        Notice.makeText(this, R.string.other_provider_none, Toast.LENGTH_LONG).show();
                        return;
                    }
                    com.directozfy.ui.Modals.Frame previous = openMenu;
                    List<String> labels = new ArrayList<>();
                    for (int i = 0; i < found.size(); i++) {
                        OnlineTrack t = found.get(i);
                        labels.add((t.providerName.isEmpty() ? "" : t.providerName + "  ·  ") + t.title + " — " + t.artistOrChannel
                                + (t.durationMs > 0 ? "  (" + t.formatDuration() + ")" : ""));
                    }
                    com.directozfy.ui.Modals.options(this, getString(R.string.other_provider_title), labels,
                            which -> onOnlineTrackClicked(-1, found.get(which)));
                    if (previous != null) previous.dismiss();
                });
            });
        } catch (RejectedExecutionException ignored) { }
    }

    // ---- Eliminación ----

    private void deleteSong(@NonNull Song song) {
        com.directozfy.ui.Modals.confirm(this, getString(R.string.delete_song_title),
                getString(R.string.delete_song_message, song.displayTitle()), getString(R.string.delete_confirm),
                () -> {
                    if (!deleteSongFile(song)) {
                        Notice.makeText(this, R.string.delete_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Song playing = playerController == null ? null : playerController.getCurrentSong();
                    if (playing != null && !playing.isOnline() && playing.uri.equals(song.uri)) {
                        autoplayList = null;
                        cancelSequence();
                        playerController.stopAndClear();
                        sessionStore.clear();
                    }
                    allSongs.remove(song);
                    rerenderSection();
                    startScan();
                });
    }

    private boolean deleteSongFile(@NonNull Song song) {
        try {
            if ("usb".equals(song.source)) {
                DocumentFile f = DocumentFile.fromSingleUri(this, song.uri);
                return f != null && f.exists() && f.delete();
            }
            if ("local".equals(song.source) || "history".equals(song.source)) {
                return getContentResolver().delete(song.uri, null, null) >= 0;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---- Búsqueda online ----

    private void showOnlineSearch() {
        if (!appSettings.isOnlineSearchEnabled()) {
            Notice.makeText(this, R.string.online_disabled, Toast.LENGTH_SHORT).show();
            return;
        }
        enterMode(MODE_ONLINE);
        setLoading(false, null);
        renderOnlineState();
    }

    private void renderOnlineState() {
        updateNavCounts();
        if (mode != MODE_ONLINE) return;
        if (!onlineTracks.isEmpty()) {
            swapAdapter(onlineAdapter);
            onlineAdapter.setTracks(onlineTracks);
            listView.setVisibility(View.VISIBLE);
            statusText.setVisibility(View.GONE);
            countText.setText(onlineCountLabel());
            onlineAdapter.setMore(onlineHasMore, onlineMoreLoading, this::loadMoreOnline);
            return;
        }
        parkFocusBeforeHidingList();
            listView.setVisibility(View.GONE);
        countText.setText("");
        statusText.setVisibility(View.VISIBLE);
        if (!onlineSearchCompleted) {
            String unavailable = onlinePlaybackUnavailable();
            statusText.setText(unavailable != null
                    ? getString(R.string.online_search_prompt) + "\n\n" + unavailable
                    : getString(R.string.online_search_prompt));
        } else if (lastOnlineNoProviders) {
            statusText.setText(R.string.online_no_providers);
        } else if (lastOnlineError != null) {
            statusText.setText(getString(R.string.online_search_error, lastOnlineError));
        } else {
            statusText.setText(getString(R.string.online_search_empty, lastOnlineQuery));
        }
    }

    private void performLocalSearch() {
        String query = inputText();
        sectionQuery[mode] = query;
        if (!query.isEmpty()) searchHistory.add(SECTION_KEYS[mode], query);
        rerenderSection();
        updateClearButton();
        if (listView.getVisibility() == View.VISIBLE) focusFirstRow();
    }

    private void performOnlineSearch() {
        if (!appSettings.isOnlineSearchEnabled()) {
            Notice.makeText(this, R.string.online_disabled, Toast.LENGTH_SHORT).show();
            return;
        }
        String query = inputText();
        if (query.isEmpty()) {
            Notice.makeText(this, R.string.online_empty_query, Toast.LENGTH_SHORT).show();
            onlineQueryInput.requestFocus();
            return;
        }
        hideKeyboard();
        sectionQuery[MODE_ONLINE] = query;
        searchHistory.add(SECTION_KEYS[MODE_ONLINE], query);
        lastOnlineQuery = query;
        lastOnlineError = null;
        lastOnlineNoProviders = false;
        onlineSearchCompleted = false;
        updateClearButton();

        final int generation = onlineSearchGeneration.incrementAndGet();
        setLoading(true, getString(R.string.searching_online));
        countText.setText("");
        runOnlineSearchPaced(query, generation, true);
    }

    /**
     * Respeta el ritmo de {@link com.directozfy.core.online.SearchThrottle}: si toca esperar, avisa y
     * busca al terminar la espera (el indicador de carga sigue visible). Una búsqueda nueva
     * reemplaza a la que espera (generación).
     */
    private void runOnlineSearchPaced(@NonNull String query, int generation, boolean allowRetry) {
        com.directozfy.core.online.SearchThrottle throttle = com.directozfy.core.online.SearchThrottle.get();
        long wait = throttle.waitMs();
        if (wait <= 0) {
            runOnlineSearch(query, generation, allowRetry);
            return;
        }
        boolean limited = throttle.isLimited();
        if (limited && wait > com.directozfy.core.online.SearchThrottle.MAX_AUTO_WAIT_MS) {
            Notice.hide();
            onlineSearchCompleted = true;
            onlineTracks = new ArrayList<>();
            lastOnlineError = getString(R.string.online_search_limited);
            if (mode == MODE_ONLINE) {
                setLoading(false, null);
                renderOnlineState();
            }
            return;
        }
        int secs = (int) Math.ceil(wait / 1000.0);
        // Fijo: se quita al terminar la búsqueda (runOnlineSearch).
        Notice.makeText(this, getString(limited ? R.string.online_search_limited_retry
                : R.string.online_search_paced, secs), Toast.LENGTH_LONG).sticky().show();
        handler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed() && generation == onlineSearchGeneration.get()) {
                runOnlineSearch(query, generation, allowRetry);
            }
        }, wait);
    }

    private void runOnlineSearch(@NonNull String query, int generation, boolean allowRetry) {
        try {
            onlineExecutor.execute(() -> {
                OnlineSearchCoordinator.SearchOutcome outcome = onlineSearchCoordinator.search(query);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || generation != onlineSearchGeneration.get()) return;
                    // Límite temporal: un solo reintento automático cuando pase (si es breve).
                    if (allowRetry && outcome.isTotalFailure() && com.directozfy.core.online.SearchThrottle.get().isLimited()
                            && com.directozfy.core.online.SearchThrottle.get().waitMs()
                            <= com.directozfy.core.online.SearchThrottle.MAX_AUTO_WAIT_MS) {
                        runOnlineSearchPaced(query, generation, false);
                        return;
                    }
                    Notice.hide();
                    onlineSearchCompleted = true;
                    if (mode == MODE_ONLINE) setLoading(false, null);
                    if (outcome.noProvidersEnabled) {
                        onlineTracks = new ArrayList<>();
                        lastOnlineNoProviders = true;
                    } else if (outcome.isTotalFailure()) {
                        onlineTracks = new ArrayList<>();
                        lastOnlineError = joinErrors(outcome.errors);
                    } else {
                        onlineTracks = new ArrayList<>(outcome.tracks);
                    }
                    onlineHasMore = outcome.hasMore;
                    onlineMoreLoading = false;
                    if (mode == MODE_ONLINE) {
                        renderOnlineState();
                        if (!onlineTracks.isEmpty()) focusFirstRow();
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            if (mode == MODE_ONLINE) {
                setLoading(false, null);
                lastOnlineError = getString(R.string.scan_error);
                onlineSearchCompleted = true;
                renderOnlineState();
            }
        }
    }

    /** "Ver más": siguiente página del proveedor preferido, añadida al final de la lista. */
    private void loadMoreOnline() {
        if (onlineMoreLoading || !onlineHasMore) return;
        onlineMoreLoading = true;
        onlineAdapter.setMore(true, true, this::loadMoreOnline);
        final int generation = onlineSearchGeneration.get();
        // Se descartan repetidos ya mostrados.
        final java.util.Set<String> seen = new java.util.HashSet<>();
        for (OnlineTrack t : onlineTracks) seen.add(t.pageUrl);
        // Una página (10) por pulsación, al ritmo de SearchThrottle.
        long wait = com.directozfy.core.online.SearchThrottle.get().waitMs();
        if (wait > 0) {
            Notice.makeText(this, getString(com.directozfy.core.online.SearchThrottle.get().isLimited()
                    ? R.string.online_search_limited_retry : R.string.online_search_paced,
                    (int) Math.ceil(wait / 1000.0)), Toast.LENGTH_LONG).sticky().show();
        }
        try {
            onlineExecutor.execute(() -> {
                if (wait > 0) {
                    try {
                        Thread.sleep(Math.min(wait, com.directozfy.core.online.SearchThrottle.MAX_AUTO_WAIT_MS));
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (generation != onlineSearchGeneration.get()) return;
                List<OnlineTrack> fresh = new ArrayList<>();
                OnlineSearchCoordinator.SearchOutcome more = onlineSearchCoordinator.searchMore();
                for (OnlineTrack t : more.tracks) if (seen.add(t.pageUrl)) fresh.add(t);
                final boolean anyMore = more.hasMore && !more.tracks.isEmpty();
                runOnUiThread(() -> {
                    if (wait > 0) Notice.hide();
                    if (isFinishing() || isDestroyed() || generation != onlineSearchGeneration.get()) return;
                    onlineMoreLoading = false;
                    onlineHasMore = anyMore && !fresh.isEmpty();
                    if (fresh.isEmpty()) {
                        Notice.makeText(this, R.string.online_more_none, Toast.LENGTH_SHORT).show();
                    }
                    List<OnlineTrack> grown = new ArrayList<>(onlineTracks);
                    grown.addAll(fresh);
                    onlineTracks = grown;
                    if (autoplayList != null) autoplayList = new ArrayList<>(grown);
                    if (mode == MODE_ONLINE && listView.getAdapter() == onlineAdapter) {
                        int oldCount = grown.size() - fresh.size();
                        // Si "Ver más" tiene el foco, pasarlo a la última fila antes de quitar la
                        // fila (si no, Android lo manda al menú y cambia de sección).
                        View f = getCurrentFocus();
                        boolean moreFocused = f != null && f.getParent() == listView
                                && listView.getChildAdapterPosition(f) == oldCount;
                        if (moreFocused) {
                            RecyclerView.ViewHolder last = listView.findViewHolderForAdapterPosition(oldCount - 1);
                            if (last != null) last.itemView.requestFocus();
                        }
                        onlineAdapter.appendTracks(fresh);
                        onlineAdapter.setMore(onlineHasMore, false, this::loadMoreOnline);
                        countText.setText(onlineCountLabel());
                        if (moreFocused && !fresh.isEmpty()) {
                            listView.post(() -> {
                                RecyclerView.ViewHolder first = listView.findViewHolderForAdapterPosition(oldCount);
                                if (first != null) first.itemView.requestFocus();
                            });
                        }
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            onlineMoreLoading = false;
        }
    }

    @NonNull
    private static Song playableOf(@NonNull OnlineTrack track, @NonNull ExtractedSource source) {
        return new Song(track.pageUrl.hashCode(), track.title, track.artistOrChannel, track.providerName,
                track.durationMs, Uri.parse(source.streamUrl), "online", track.thumbnailUrl, track.pageUrl);
    }

    /** Extrae el audio en segundo plano y entrega la canción reproducible en el hilo principal. */
    private void extractThen(@NonNull OnlineTrack track, @NonNull Consumer<Song> then) {
        Notice extracting = Notice.makeText(this, R.string.extracting_audio, Toast.LENGTH_LONG).sticky();
        extracting.show();
        setCardBusy(true);
        try {
            onlineExecutor.execute(() -> {
                try {
                    Song playable = playableOf(track, onlineSourceExtractor.extract(track));
                    runOnUiThread(() -> {
                        extracting.dismiss();
                        setCardBusy(false);
                        if (isFinishing() || isDestroyed()) return;
                        then.accept(playable);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        extracting.dismiss();
                        setCardBusy(false);
                        if (isFinishing() || isDestroyed()) return;
                        Notice.makeText(this, extractErrorMessage(e),
                                Toast.LENGTH_LONG).show();
                    });
                }
            });
        } catch (RejectedExecutionException ignored) { }
    }

    @NonNull
    private static String errorText(@NonNull Exception e) {
        android.util.Log.w("DirectoOnline", "online error", e);
        String detail = e.getMessage();
        return detail == null || detail.trim().isEmpty() ? e.getClass().getSimpleName() : detail;
    }

    /**
     * Reproduce un resultado online. Si viene de la lista de resultados (position ≥ 0), al
     * terminar sigue con el siguiente resultado (se prepara por adelantado en la cola).
     */
    private void onOnlineTrackClicked(int position, @NonNull OnlineTrack track) {
        final int generation = extractGeneration.incrementAndGet();
        cancelSequence();
        if (position >= 0) onlineAdapter.setActivePosition(position);
        Notice extracting = Notice.makeText(this, R.string.extracting_audio, Toast.LENGTH_LONG).sticky();
        extracting.show();
        setCardBusy(true);
        if (position >= 0 && position < onlineTracks.size()
                && onlineTracks.get(position).pageUrl.equals(track.pageUrl)) {
            autoplayList = new ArrayList<>(onlineTracks);
            autoplayIndex = position;
        } else {
            autoplayList = null;
            autoplayIndex = -1;
        }
        autoplayPrefetchedUrl = null;
        autoplayGeneration.incrementAndGet();

        try {
            onlineExecutor.execute(() -> {
                try {
                    Song playable = playableOf(track, onlineSourceExtractor.extract(track));
                    runOnUiThread(() -> {
                        extracting.dismiss();
                        setCardBusy(false);
                        if (isFinishing() || isDestroyed() || generation != extractGeneration.get()) return;
                        if (playerController != null) {
                            playerController.playQueue(Collections.singletonList(playable), 0);
                        }
                        historyManager.recordPlay(playable.title, playable.artist, playable.album,
                                playable.uri.toString(), track.pageUrl, track.providerName,
                                track.thumbnailUrl, track.durationMs);
                        prefetchNextResult();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || generation != extractGeneration.get()) return;
                        extracting.dismiss();
                        setCardBusy(false);
                        onlineAdapter.setActivePosition(-1);
                        clearPlayerPending();
                        cancelSequence();
                        Notice.makeText(MainActivity.this, extractErrorMessage(e),
                                Toast.LENGTH_LONG).show();
                    });
                }
            });
        } catch (RejectedExecutionException ignored) {
            onlineAdapter.setActivePosition(-1);
        }
    }

    /** Añade a la cola el siguiente resultado online, para que la reproducción continúe sola. */
    private void prefetchNextResult() {
        List<OnlineTrack> list = autoplayList;
        if (list == null || playerController == null) return;
        int next = autoplayIndex + 1;
        if (next >= list.size()) return;
        // Ya hay algo después de la canción actual: no hace falta.
        if (playerController.getQueuePosition() < playerController.getQueueSize() - 1) return;
        OnlineTrack nextTrack = list.get(next);
        if (nextTrack.pageUrl.equals(autoplayPrefetchedUrl)) return;
        autoplayPrefetchedUrl = nextTrack.pageUrl;
        final int gen = autoplayGeneration.get();
        try {
            prefetchExecutor.execute(() -> {
                try {
                    Song playable = playableOf(nextTrack, onlineSourceExtractor.extract(nextTrack));
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || gen != autoplayGeneration.get()) return;
                        playerController.addToQueue(playable);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (gen != autoplayGeneration.get()) return;
                        // No se pudo preparar: saltar al siguiente resultado.
                        autoplayIndex = next;
                        autoplayPrefetchedUrl = null;
                        prefetchNextResult();
                    });
                }
            });
        } catch (RejectedExecutionException ignored) { }
    }

    /** Al pasar a la siguiente canción de los resultados: marcarla, guardarla y preparar la otra. */
    private void onCurrentSongChanged(@Nullable Song current) {
        extendSequence();
        List<OnlineTrack> list = autoplayList;
        if (current == null || list == null || current.pageUrl == null) return;
        for (int i = autoplayIndex + 1; i < list.size(); i++) {
            if (list.get(i).pageUrl.equals(current.pageUrl)) {
                autoplayIndex = i;
                if (mode == MODE_ONLINE && onlineTracks == list) onlineAdapter.setActivePosition(i);
                else if (mode == MODE_ONLINE && i < onlineTracks.size()
                        && onlineTracks.get(i).pageUrl.equals(current.pageUrl)) {
                    onlineAdapter.setActivePosition(i);
                }
                historyManager.recordPlay(current.title, current.artist, current.album,
                        current.uri.toString(), current.pageUrl, current.album,
                        current.artworkUrl, current.durationMs);
                prefetchNextResult();
                return;
            }
        }
    }

    // ---- Descargas ----

    /**
     * Actividad viva: las descargas siguen aunque esta se recree (cambio de tamaño de interfaz,
     * idioma) y avisan a la que esté en pantalla, no a la que las empezó.
     */
    @Nullable private static java.lang.ref.WeakReference<MainActivity> live;

    @Nullable
    private static MainActivity liveActivity() {
        MainActivity a = live != null ? live.get() : null;
        return a == null || a.isFinishing() || a.isDestroyed() ? null : a;
    }

    /** Ejecuta en el hilo principal sobre la actividad viva (si hay). */
    private static void onLive(@NonNull Consumer<MainActivity> r) {
        MainActivity a = liveActivity();
        if (a == null) return;
        a.runOnUiThread(() -> {
            MainActivity now = liveActivity();
            if (now != null) r.accept(now);
        });
    }

    /** Nombres de archivo posibles de una descarga: el antiguo "<título> - <canal>" y el actual. */
    @NonNull
    private static String[] downloadNames(@NonNull String title, @NonNull String channel) {
        String[] clean = DownloadHelper.splitTitle(title, channel);
        return new String[]{title + " - " + channel, clean[1] + " - " + clean[0]};
    }

    /** ¿Esa canción online ya está descargada? */
    private static boolean isDownloaded(@NonNull String title, @NonNull String channel) {
        return DownloadHelper.isDownloaded(downloadNames(title, channel));
    }

    private void downloadOnlineTrack(@NonNull OnlineTrack track) {
        String[] names = downloadNames(track.title, track.artistOrChannel);
        // Descargas antiguas se guardaban como "<título> - <canal>".
        final String fileTitle = DownloadHelper.findExisting(names[0]) != null ? names[0] : names[1];
        // Primero "en curso": el archivo a medias ya existe en disco con su nombre final.
        if (com.directozfy.core.data.DownloadQueue.isActive(track.pageUrl)) {
            Notice.makeText(this, R.string.download_in_progress, Toast.LENGTH_SHORT).show();
            return;
        }
        File existing = DownloadHelper.findExisting(fileTitle);
        if (existing != null) {
            Notice.makeText(this, getString(R.string.download_already, existing.getName()),
                    Toast.LENGTH_LONG).show();
            return;
        }
        final com.directozfy.core.data.DownloadQueue.Active job = com.directozfy.core.data.DownloadQueue.begin(track.pageUrl, track.title);
        if (job == null) {
            Notice.makeText(this, R.string.download_in_progress, Toast.LENGTH_SHORT).show();
            return;
        }
        Notice.makeText(this, R.string.download_starting, Toast.LENGTH_SHORT).show();
        updateDownloadBadge();
        refreshRowButtons();
        final Context app = getApplicationContext();
        final OnlineSourceExtractor extractor = onlineSourceExtractor;
        try {
            com.directozfy.core.data.DownloadQueue.execute(() -> {
                if (!com.directozfy.core.data.DownloadQueue.claim(job)) {
                    onLive(a -> Notice.makeText(a, R.string.download_cancelled, Toast.LENGTH_SHORT).show());
                    return;
                }
                try {
                    if (DownloadHelper.findExisting(fileTitle) != null) return;
                    ExtractedSource source = extractor.extract(track);
                    String[] tags = tagTitleArtist(track);
                    DownloadHelper.download(app, track.pageUrl, source.streamUrl, fileTitle, source.formatName,
                            track.thumbnailUrl, tags[0], tags[1],
                            new DownloadHelper.ProgressListener() {
                                @Override
                                public void onProgress(int percent) {
                                    com.directozfy.core.data.DownloadQueue.setPercent(track.pageUrl, percent);
                                }

                                @Override
                                public void onComplete(@NonNull File file) {
                                    DownloadHelper.invalidateDownloaded();
                                    onLive(a -> {
                                        Notice.makeText(a, a.getString(R.string.download_complete, file.getName()),
                                                Toast.LENGTH_LONG).show();
                                        android.media.MediaScannerConnection.scanFile(a,
                                                new String[]{file.getAbsolutePath()}, null,
                                                (path, uri) -> onLive(MainActivity::startScan));
                                    });
                                }

                                @Override
                                public void onError(@NonNull String error) {
                                    onLive(a -> Notice.makeText(a,
                                            com.directozfy.core.data.DownloadQueue.CANCELLED.equals(error)
                                                    ? a.getString(R.string.download_cancelled)
                                                    : a.getString(R.string.download_error, error),
                                            Toast.LENGTH_LONG).show());
                                }
                            });
                } catch (Exception e) {
                    onLive(a -> Notice.makeText(a, a.getString(R.string.download_error, errorText(e)),
                            Toast.LENGTH_LONG).show());
                } finally {
                    com.directozfy.core.data.DownloadQueue.end(job);
                    onLive(a -> {
                        a.updateDownloadBadge();
                        a.refreshRowButtons();
                    });
                }
            });
        } catch (RejectedExecutionException ignored) {
            com.directozfy.core.data.DownloadQueue.end(job);
            updateDownloadBadge();
        }
    }

    /**
     * Título y artista para las etiquetas del archivo: sin "(Official Video)" y separando
     * "Artista - Título" cuando el título lo trae; si no, el canal (sin " - Topic").
     */
    @NonNull
    private static String[] tagTitleArtist(@NonNull OnlineTrack track) {
        return DownloadHelper.splitTitle(track.title, track.artistOrChannel);
    }

    /**
     * Gestor: solo las descargas en curso, con su progreso (se actualiza solo). Cada una lleva a
     * la derecha pausar/reanudar y cancelar. Ancho fijo (no depende del largo de los títulos,
     * que se cortan con "…" y se desplazan al enfocar la fila); el foco empieza en
     * "cancelar" del primer elemento (o en Cerrar si no hay ninguna).
     */
    private void showDownloadManager() {
        com.directozfy.ui.Modals.Frame frame = com.directozfy.ui.Modals.custom(this,
                getString(R.string.download_manager_title));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView empty = frame.text(getString(R.string.download_manager_empty), 16, R.color.text2);
        int pad = frame.dp(12);
        empty.setPadding(0, pad, 0, pad);
        col.addView(empty);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(col, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        frame.body().addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Button close = frame.addEnd(getString(R.string.close));
        close.setOnClickListener(v -> frame.dismiss());
        java.util.Map<String, View> rows = new java.util.LinkedHashMap<>();
        Runnable refresh = new Runnable() {
            @Override
            public void run() {
                if (!frame.isShowing()) return;
                List<com.directozfy.core.data.DownloadQueue.Active> active = com.directozfy.core.data.DownloadQueue.getActive();
                java.util.Set<String> keys = new java.util.HashSet<>();
                for (com.directozfy.core.data.DownloadQueue.Active a : active) keys.add(a.key);
                // Quitar las terminadas (sin perder el foco: pasa a otra fila o a Cerrar).
                for (java.util.Iterator<java.util.Map.Entry<String, View>> it = rows.entrySet().iterator(); it.hasNext(); ) {
                    java.util.Map.Entry<String, View> e = it.next();
                    if (keys.contains(e.getKey())) continue;
                    if (e.getValue().hasFocus()) close.requestFocus();
                    col.removeView(e.getValue());
                    it.remove();
                }
                for (com.directozfy.core.data.DownloadQueue.Active a : active) {
                    View row = rows.get(a.key);
                    if (row == null) {
                        row = downloadRow(frame, a);
                        col.addView(row);
                        rows.put(a.key, row);
                    }
                    String state = a.cancelled ? getString(R.string.download_cancelling)
                            : a.paused ? getString(R.string.download_paused)
                            : a.percent == -2 ? getString(R.string.download_waiting)
                            : a.percent < 0 ? getString(R.string.download_preparing)
                            : a.percent + " %";
                    TextView st = row.findViewWithTag("state");
                    if (st != null && !state.contentEquals(st.getText())) st.setText(state);
                    ImageButton pause = row.findViewWithTag("pause");
                    if (pause != null) {
                        pause.setImageResource(a.paused ? R.drawable.ic_play : R.drawable.ic_pause);
                        pause.setContentDescription(getString(a.paused ? R.string.download_resume : R.string.download_pause));
                    }
                }
                empty.setVisibility(active.isEmpty() ? View.VISIBLE : View.GONE);
                updateDownloadBadge();
                handler.postDelayed(this, 700L);
            }
        };
        frame.onDismiss(() -> handler.removeCallbacks(refresh));
        // Primero mostrar y después llenar: refresh() no hace nada con el modal aún cerrado
        // (antes se llamaba antes de show() y el gestor salía siempre vacío).
        frame.show(DOWNLOAD_MANAGER_WIDTH_DP);
        refresh.run();
        View firstCancel = col.findViewWithTag("cancel");
        frame.focus(firstCancel != null ? firstCancel : close);
    }

    /** Ancho fijo del gestor de descargas. */
    private static final int DOWNLOAD_MANAGER_WIDTH_DP = 560;

    /** Fila del gestor: título · estado, y a la derecha ⏸/▶ y ✕ (cuadrados, como en las listas). */
    @NonNull
    private View downloadRow(@NonNull com.directozfy.ui.Modals.Frame frame, @NonNull com.directozfy.core.data.DownloadQueue.Active a) {
        int h = frame.dp(48);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = frame.dp(4);
        row.setLayoutParams(rlp);
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(android.view.Gravity.CENTER_VERTICAL);
        info.setBackgroundColor(ContextCompat.getColor(this, R.color.item));
        info.setPadding(frame.dp(14), 0, frame.dp(14), 0);
        TextView title = frame.text(a.title, 15, R.color.text);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView state = frame.text("", 13, R.color.text2);
        state.setTag("state");
        info.addView(title);
        info.addView(state);
        row.addView(info, new LinearLayout.LayoutParams(0, h, 1f));
        ImageButton pause = squareButton(R.drawable.ic_pause, R.string.download_pause);
        pause.setTag("pause");
        pause.setOnClickListener(v -> {
            boolean paused = com.directozfy.core.data.DownloadQueue.togglePause(a.key);
            Notice.makeText(this, paused ? R.string.download_paused : R.string.download_resumed,
                    Toast.LENGTH_SHORT).show();
        });
        ImageButton cancel = squareButton(R.drawable.ic_clear, R.string.download_cancel);
        cancel.setTag("cancel");
        cancel.setOnClickListener(v -> {
            com.directozfy.core.data.DownloadQueue.cancel(a.key);
            updateDownloadBadge();
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(h, h);
        blp.setMarginStart(frame.dp(4));
        row.addView(pause, blp);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(h, h);
        clp.setMarginStart(frame.dp(4));
        row.addView(cancel, clp);
        // El nombre se desplaza solo mientras el cursor está en ⏸/✕ de esa fila.
        com.directozfy.ui.TextScroll.bindGroup(row, title, pause, cancel);
        return row;
    }

    @NonNull
    private ImageButton squareButton(int icon, int desc) {
        ImageButton b = new ImageButton(this);
        b.setId(View.generateViewId());
        b.setImageResource(icon);
        b.setBackgroundResource(R.drawable.selector_icon);
        b.setImageTintList(ContextCompat.getColorStateList(this, R.color.item_text));
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int p = Math.round(13 * getResources().getDisplayMetrics().density);
        b.setPadding(p, p, p, p);
        b.setContentDescription(getString(desc));
        b.setFocusable(true);
        return b;
    }

    // ---- Cerrar reproducción ----

    private void closePlayback() {
        if (playerController == null) return;
        boolean hadFocus = nowPlayingBoxView != null && nowPlayingBoxView.hasFocus();
        autoplayList = null;
        autoplayGeneration.incrementAndGet();
        cancelSequence();
        playerController.stopAndClear();
        sessionStore.clear();
        if (hadFocus) songsButton.requestFocus();
        Notice.makeText(this, R.string.playback_closed, Toast.LENGTH_SHORT).show();
    }

    // ---- Reproductor completo ----

    private void setPlayerPending(@NonNull Predicate<Song> match) {
        playerPending = match;
        playerPendingDeadline = System.currentTimeMillis() + 15_000L;
        updateLoader();
        if (playerOverlay != null) {
            TextView progress = playerOverlay.findViewById(R.id.player_progress);
            if (progress != null) progress.setText(R.string.player_loading);
        }
    }

    private void clearPlayerPending() {
        playerPending = null;
        updateLoader();
    }

    /** Vistas del reproductor abierto (null si está cerrado). */
    @Nullable private View hudTop;
    @Nullable private View hudControls;
    @Nullable private View playerListPanel;
    @Nullable private TextView playerHint;
    @Nullable private View playerEye;
    @Nullable private View playerSeekForward;
    @Nullable private View playerListView;
    @Nullable private View[] playerTabs;
    @Nullable private com.directozfy.ui.DynamicCoverView playerDynamic;

    private void showPlayerDialog() {
        if (playerController == null) return;
        hidePlayerDialog(false);

        ViewGroup content = findViewById(android.R.id.content);
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_player, content, false);
        content.addView(view, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        playerOverlay = view;
        View mainRoot = findViewById(R.id.main_root);
        if (mainRoot != null) mainRoot.setVisibility(View.INVISIBLE);

        ImageView artBg = view.findViewById(R.id.player_art_bg);
        final int artPx = 1280;
        hudTop = view.findViewById(R.id.player_top);
        hudControls = view.findViewById(R.id.player_controls);
        playerListPanel = view.findViewById(R.id.player_list_panel);
        playerHint = view.findViewById(R.id.player_hint);
        // La pista activa (junto al botón enfocado) se desplaza sola si no cabe.
        if (playerHint != null) com.directozfy.ui.TextScroll.always(playerHint);
        hudHidden = false;

        ListView playerList = view.findViewById(R.id.player_list_view);
        playerList.setItemsCanFocus(true);
        View listPanel = playerListPanel;
        ImageButton eye = view.findViewById(R.id.player_eye);
        Button backBtn = view.findViewById(R.id.player_back);
        ImageView playerArt = view.findViewById(R.id.player_art);
        TextView playerTitle = view.findViewById(R.id.player_title);
        TextView playerArtist = view.findViewById(R.id.player_artist);
        TextView playerProgress = view.findViewById(R.id.player_progress);
        ProgressBar playerProgressBar = view.findViewById(R.id.player_progress_bar);
        ImageButton pShuffle = view.findViewById(R.id.p_shuffle);
        ImageButton pRepeat = view.findViewById(R.id.p_repeat);
        ImageButton pFavorite = view.findViewById(R.id.p_favorite);
        ImageButton pSleep = view.findViewById(R.id.p_sleep);
        ImageButton pSeekBack = view.findViewById(R.id.p_seek_back);
        ImageButton pPrev = view.findViewById(R.id.p_prev);
        ImageButton pPlayPause = view.findViewById(R.id.p_playpause);
        ImageButton pNext = view.findViewById(R.id.p_next);
        ImageButton pSeekForward = view.findViewById(R.id.p_seek_forward);
        Button fSearch = view.findViewById(R.id.filter_search_button);
        Button fQueue = view.findViewById(R.id.filter_queue_button);
        Button fHistory = view.findViewById(R.id.filter_history_button);
        playerEye = eye;
        playerSeekForward = pSeekForward;
        playerListView = playerList;
        playerTabs = new View[]{fSearch, fQueue, fHistory};

        // Opción "Carátula a pantalla completa": la imagen nítida cubre toda la pantalla.
        final boolean fullArt = appSettings.isPlayerFullArt();
        playerFullArt = fullArt;
        playerBack = backBtn;
        if (fullArt) {
            playerArt.setVisibility(View.INVISIBLE);
            View dim = view.findViewById(R.id.player_dim);
            if (dim != null) dim.setBackgroundColor(0x66000000);
            // Sobre la imagen: nombre de pista, barra y botones en un solo contenedor; todo el
            // HUD al 90 % de opacidad para que se lea.
            if (hudControls != null) hudControls.setBackgroundColor(0xE6000000);
            // Todos los botones con un borde gris al 75 % (la barra de progreso no).
            View[] icons = {backBtn, pShuffle, pRepeat, pFavorite, pSleep, eye,
                    pSeekBack, pPrev, pPlayPause, pNext, pSeekForward};
            for (View b : icons) b.setBackgroundResource(R.drawable.selector_player_icon_border);
            listPanel.setBackgroundColor(0xE61B1920);
        }
        // Título y artista: con "…" si no caben, sin desplazarse (solo la tarjeta del menú y la
        // pista activa se desplazan solas).

        backBtn.setOnClickListener(v -> hidePlayerDialog(true));

        // Ojo (barra superior, fuera de la lista): muestra u oculta la lista.
        // Con la lista visible, "Volver" queda solo como icono.
        final boolean hasResults = !onlineTracks.isEmpty() && autoplayList != null;
        final int firstTabId = hasResults ? R.id.filter_search_button : R.id.filter_queue_button;
        Runnable applyListVisibility = () -> {
            listPanel.setVisibility(playerListVisible ? View.VISIBLE : View.GONE);
            eye.setImageResource(playerListVisible ? R.drawable.ic_mdi_eye_off : R.drawable.ic_mdi_eye);
            eye.setContentDescription(getString(playerListVisible ? R.string.hint_list_hide : R.string.hint_list_show));
            backBtn.setText(playerListVisible ? "" : getString(R.string.player_back));
            backBtn.setCompoundDrawablePadding(playerListVisible ? 0 : Math.round(10 * getResources().getDisplayMetrics().density));
            pSeekForward.setNextFocusRightId(playerListVisible ? R.id.player_list_view : R.id.p_seek_forward);
            // Subir desde los controles de abajo (barra de progreso): con la lista abierta, al ojo
            // (es lo que se usa para cerrarla); sin lista, a Volver.
            playerProgressBar.setNextFocusUpId(playerListVisible ? R.id.player_eye : R.id.player_back);
            // Con la lista abierta, derecha desde el ojo entra en sus pestañas.
            eye.setNextFocusRightId(playerListVisible ? firstTabId : R.id.player_eye);
            // El ojo (cerrar la lista) sigue visible aunque se oculten los controles.
            if (hudHidden) eye.setAlpha(playerListVisible ? listIdleAlpha() : 0f);
            pPlayPause.setNextFocusRightId(R.id.p_next);
            // Abajo desde la barra superior: siempre a los controles de abajo. A la lista solo se
            // entra hacia la derecha (desde el ojo tachado y desde "avanzar 10 s").
            int down = R.id.player_progress_bar;
            pShuffle.setNextFocusDownId(R.id.player_progress_bar);
            pRepeat.setNextFocusDownId(R.id.player_progress_bar);
            pFavorite.setNextFocusDownId(down);
            pSleep.setNextFocusDownId(down);
            eye.setNextFocusDownId(down);
            if (eye.hasFocus()) {
                showHintFor(eye);
                // El ojo cambia de sitio al abrir/cerrar la lista: recolocar la pista tras el layout.
                eye.getViewTreeObserver().addOnGlobalLayoutListener(
                        new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                            @Override
                            public void onGlobalLayout() {
                                eye.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                                if (eye.hasFocus()) showHintFor(eye);
                            }
                        });
            }
        };
        eye.setOnClickListener(v -> {
            playerListVisible = !playerListVisible;
            applyListVisibility.run();
        });
        backBtn.setNextFocusLeftId(R.id.player_back);
        backBtn.setNextFocusDownId(R.id.player_progress_bar);
        fSearch.setNextFocusUpId(R.id.player_eye);
        fQueue.setNextFocusUpId(R.id.player_eye);
        fSearch.setNextFocusLeftId(R.id.player_eye);
        fHistory.setNextFocusUpId(R.id.player_eye);
        pSeekBack.setNextFocusLeftId(R.id.p_seek_back);
        applyListVisibility.run();

        // Barra de progreso: izquierda/derecha saltan ±10 s (±30 s si se mantiene pulsado).
        playerProgressBar.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            long step = event.getRepeatCount() > 0 ? 30_000L : 10_000L;
            playerController.seekRelative(keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -step : step);
            return true;
        });

        Runnable refresh = () -> updatePlayerDialog(playerTitle, playerArtist, playerProgress,
                playerProgressBar, pPlayPause, pShuffle, pRepeat, pFavorite, pSleep);
        pPlayPause.setOnClickListener(v -> {
            playerController.togglePlayPause();
            refresh.run();
            showHintFor(pPlayPause);
        });
        pPrev.setOnClickListener(v -> {
            int target = playerController.getQueuePosition() - 1;
            if (target >= 0) setPlayerPending(s -> playerController.getQueuePosition() == target);
            playerController.previous();
            refresh.run();
        });
        pNext.setOnClickListener(v -> {
            int target = playerController.getQueuePosition() + 1;
            if (target < playerController.getQueueSize()) {
                setPlayerPending(s -> playerController.getQueuePosition() == target);
            }
            playerController.next();
            refresh.run();
        });
        pSeekBack.setOnClickListener(v -> playerController.seekRelative(-10_000));
        pSeekForward.setOnClickListener(v -> playerController.seekRelative(10_000));
        // Iconos secundarios: sin texto; el estado se avisa con una notificación.
        pShuffle.setOnClickListener(v -> {
            boolean on = playerController.toggleShuffle();
            Notice.makeText(this, on ? R.string.shuffle_on : R.string.shuffle_off, Toast.LENGTH_SHORT).show();
            refresh.run();
        });
        pRepeat.setOnClickListener(v -> {
            int m = playerController.toggleRepeatMode();
            Notice.makeText(this, m == Player.REPEAT_MODE_ALL ? R.string.repeat_status_all
                    : m == Player.REPEAT_MODE_ONE ? R.string.repeat_status_one
                    : R.string.repeat_status_off, Toast.LENGTH_SHORT).show();
            refresh.run();
        });
        pFavorite.setOnClickListener(v -> {
            Song current = playerController.getCurrentSong();
            if (current == null) return;
            boolean on = favoritesManager.toggle(current);
            Notice.makeText(this, on ? R.string.added_to_favorites : R.string.removed_from_favorites,
                    Toast.LENGTH_SHORT).show();
            updateNavCounts();
            refresh.run();
        });
        pSleep.setOnClickListener(v -> {
            sleepIndex = (sleepIndex + 1) % SLEEP_MINUTES.length;
            int min = SLEEP_MINUTES[sleepIndex];
            sleepAtMs = min == 0 ? 0L : System.currentTimeMillis() + min * 60_000L;
            Notice.makeText(this, min == 0 ? getString(R.string.sleep_off)
                    : getString(R.string.sleep_on, min), Toast.LENGTH_SHORT).show();
            refresh.run();
        });

        // Pestañas: 0 = resultados online (solo si lo que suena viene de ellos), 1 = cola,
        // 2 = historial. Cambian al enfocarlas, sin confirmar.
        final int[] tab = {-1};
        final int[] shownQueueIndex = {-2};
        final int[] shownQueueSize = {-1};
        final String[] shownOnlineKey = {null};
        final String[] shownHistoryKey = {null};
        fSearch.setVisibility(hasResults ? View.VISIBLE : View.GONE);
        fQueue.setNextFocusLeftId(hasResults ? R.id.filter_search_button : R.id.player_eye);
        final List<HistoryManager.HistoryEntry> historyRows = new ArrayList<>();

        Runnable showSearchList = () -> {
            tab[0] = 0;
            fSearch.setSelected(true);
            fQueue.setSelected(false);
            fHistory.setSelected(false);
            List<String> labels = new ArrayList<>();
            Song playing = playerController.getCurrentSong();
            int cur = -1;
            for (int i = 0; i < onlineTracks.size(); i++) {
                OnlineTrack tr = onlineTracks.get(i);
                boolean on = playing != null && tr.pageUrl.equals(playing.pageUrl);
                if (on) cur = i;
                String[] ta = Song.splitOnline(tr.title, tr.artistOrChannel);
                labels.add(rowLabel(ta[0], ta[1]));
            }
            shownOnlineKey[0] = playing == null ? "" : String.valueOf(playing.pageUrl);
            setPlayerRows(playerList, labels, tab[0], cur);
            if (cur >= 0 && !playerList.hasFocus()) playerList.setSelection(cur);
            playerList.setOnItemClickListener((parent, v2, position, id) -> {
                if (position < 0 || position >= onlineTracks.size()) return;
                OnlineTrack t = onlineTracks.get(position);
                Song playingNow = playerController.getCurrentSong();
                if (playingNow != null && t.pageUrl.equals(playingNow.pageUrl)) return;
                // ¿Ya está en la cola (preparada)? Saltar directo, sin volver a extraer.
                List<Song> q = playerController.getQueue();
                for (int i = 0; i < q.size(); i++) {
                    if (t.pageUrl.equals(q.get(i).pageUrl)) {
                        final int qi = i;
                        setPlayerPending(s -> playerController.getQueuePosition() == qi);
                        autoplayIndex = position;
                        playerController.seekToQueueIndex(i);
                        return;
                    }
                }
                setPlayerPending(s -> t.pageUrl.equals(s.pageUrl));
                onOnlineTrackClicked(position, t);
            });
        };
        Runnable showQueueList = () -> {
            tab[0] = 1;
            fSearch.setSelected(false);
            fQueue.setSelected(true);
            fHistory.setSelected(false);
            List<String> labels = new ArrayList<>();
            List<Song> queue = playerController.getQueue();
            int cur = playerController.getQueuePosition();
            for (int i = 0; i < queue.size(); i++) {
                Song s = queue.get(i);
                String who = s.isOnline() ? Song.splitOnline(s.title, s.artist)[1]
                        : (Song.isUnknownArtist(s.artist) ? "" : s.artist);
                labels.add(rowLabel(s.displayTitle(), who));
            }
            shownQueueIndex[0] = cur;
            shownQueueSize[0] = queue.size();
            setPlayerRows(playerList, labels, tab[0], cur);
            if (cur >= 0 && !playerList.hasFocus()) playerList.setSelection(cur);
            playerList.setOnItemClickListener((parent, v2, position, id) -> {
                // La que ya suena: no se reinicia.
                if (position == playerController.getQueuePosition()) return;
                setPlayerPending(s -> playerController.getQueuePosition() == position);
                playerController.seekToQueueIndex(position);
                shownQueueIndex[0] = -2;
            });
        };
        Runnable showHistoryList = () -> {
            tab[0] = 2;
            fSearch.setSelected(false);
            fQueue.setSelected(false);
            fHistory.setSelected(true);
            historyRows.clear();
            historyRows.addAll(historyManager.getAll());
            Song playing = playerController.getCurrentSong();
            int cur = -1;
            List<String> labels = new ArrayList<>();
            for (int i = 0; i < historyRows.size(); i++) {
                HistoryManager.HistoryEntry e = historyRows.get(i);
                if (cur < 0 && historyMatches(e, playing)) cur = i;
                Song tmp = new Song(0, e.title, e.artist, e.album, 0, Uri.EMPTY, "local");
                labels.add(rowLabel(tmp.displayTitle(), Song.isUnknownArtist(e.artist) ? "" : e.artist));
            }
            shownHistoryKey[0] = playing == null ? "" : playing.favoriteKey();
            setPlayerRows(playerList, labels, tab[0], cur);
            if (cur >= 0 && !playerList.hasFocus()) playerList.setSelection(cur);
            playerList.setOnItemClickListener((parent, v2, position, id) -> {
                if (position < 0 || position >= historyRows.size()) return;
                HistoryManager.HistoryEntry e = historyRows.get(position);
                if (historyMatches(e, playerController.getCurrentSong())) return; // ya suena
                // Todas las del historial, desde esta y en el orden visible.
                List<Song> seq = new ArrayList<>();
                for (HistoryManager.HistoryEntry h2 : historyRows) seq.add(historySong(h2));
                Song sel = seq.get(position);
                if (!"missing".equals(sel.source)) setPlayerPending(s -> historyMatches(e, s));
                playSequence(seq, position);
            });
        };

        Runnable[] tabShow = {showSearchList, showQueueList, showHistoryList};
        Button[] tabButtons = {fSearch, fQueue, fHistory};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            tabButtons[i].setOnFocusChangeListener((v, f) -> { if (f && tab[0] != idx) tabShow[idx].run(); });
            tabButtons[i].setOnClickListener(v -> { if (tab[0] != idx) tabShow[idx].run(); });
        }

        refresh.run();
        if (!playerController.getQueue().isEmpty() || !hasResults) {
            showQueueList.run();
        } else {
            showSearchList.run();
        }

        // Pista del botón enfocado (solo botones de los controles, no la lista).
        view.getViewTreeObserver().addOnGlobalFocusChangeListener((oldF, newF) -> {
            if (playerOverlay != view) return;
            if (newF != null && (isInside(newF, hudTop) || isInside(newF, hudControls))) {
                showHintFor(newF);
            } else if (playerHint != null) {
                playerHint.setVisibility(View.INVISIBLE);
            }
        });

        final String[] lastArt = {"__none__"};
        // Portada dinámica (solo con carátula a pantalla completa): fotos del artista (Wikimedia
        // Commons). Siempre en lo online; en lo local solo si está activada en Configuración. Mismo artista = sigue la misma secuencia.
        com.directozfy.ui.DynamicCoverView dynamic = view.findViewById(R.id.player_dynamic);
        playerDynamic = dynamic;
        dynamic.setPeekUnderlay(appSettings.isDynamicCoverPeek());
        // Logo abajo a la derecha (como la pantalla del temporizador): aparece si la música
        // terminó y pasan 15 s más sin tocar nada.
        ImageView afk = new ImageView(this);
        afk.setImageResource(R.drawable.logo_transparent);
        afk.setAdjustViewBounds(true);
        afk.setScaleType(ImageView.ScaleType.FIT_END);
        afk.setAlpha(0f);
        afk.setVisibility(View.GONE);
        afk.setFocusable(false);
        float dd = getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams((int) (150 * dd), (int) (40 * dd),
                android.view.Gravity.BOTTOM | android.view.Gravity.END);
        alp.rightMargin = (int) (40 * dd);
        alp.bottomMargin = (int) (32 * dd);
        ((ViewGroup) view).addView(afk, alp);
        playerAfkLogo = afk;
        playerEndedSince = 0L;
        lastPlayerInteraction = android.os.SystemClock.uptimeMillis();
        View dimView = view.findViewById(R.id.player_dim);
        final int dimNormal = fullArt ? 0x66000000 : 0xA6000000;
        final String[] dynArtist = {null};
        dynamic.setOnFirstImage(() -> {
            if (dimView != null) dimView.setBackgroundColor(fullArt ? 0x33000000 : 0x80000000);
        });
        java.util.function.Consumer<Song> updateDynamic = cur -> {
            String who = "";
            // Solo con la carátula a pantalla completa; si no, se ve la carátula reducida.
            if (cur != null && fullArt) {
                // Las descargas de Spotify (álbum "directo-zfy" en MediaStore) siguen la regla online.
                boolean downloadedFile = !cur.isOnline() && "directo-zfy".equalsIgnoreCase(cur.album);
                boolean allowed = cur.isOnline() || downloadedFile ? appSettings.isOnlineSearchEnabled()
                        : appSettings.isDynamicCoverLocal();
                if (allowed) {
                    who = cur.isOnline() ? Song.splitOnline(cur.title,
                            Song.isUnknownArtist(cur.artist) ? "" : cur.artist)[1]
                            : (Song.isUnknownArtist(cur.artist) ? "" : cur.artist);
                }
            }
            String clean = com.directozfy.core.online.ArtistImages.cleanArtist(who);
            if (dynArtist[0] != null && clean.equalsIgnoreCase(dynArtist[0])) return;
            dynArtist[0] = clean;
            if (clean.isEmpty()) {
                dynamic.setImages(new ArrayList<>());
                if (dimView != null) dimView.setBackgroundColor(dimNormal);
                return;
            }
            com.directozfy.core.online.ArtistImages.fetch(clean, (artist, images) -> {
                if (playerOverlay != view || !clean.equalsIgnoreCase(dynArtist[0])) return;
                dynamic.setImages(images);
                if (images.isEmpty() && dimView != null) dimView.setBackgroundColor(dimNormal);
            });
        };
        Handler h = new Handler(Looper.getMainLooper());
        Runnable updater = new Runnable() {
            @Override
            public void run() {
                if (playerOverlay != view) return;
                Song current = playerController.getCurrentSong();
                if (playerPending != null) {
                    boolean done = current != null && playerController.isPlaying() && playerPending.test(current);
                    if (done || System.currentTimeMillis() > playerPendingDeadline) clearPlayerPending();
                }
                refresh.run();
                if (playerPending != null) playerProgress.setText(R.string.player_loading);
                updateDynamic.accept(current);
                updatePlayerIdle(dynamic);
                if (current != null) {
                    String art = current.artworkUrl;
                    if (art == null && !current.isOnline() && "content".equals(current.uri.getScheme())) {
                        art = current.uri.toString();
                    }
                    String key = art == null ? "" : art;
                    if (!key.equals(lastArt[0])) {
                        lastArt[0] = key;
                        if (fullArt) {
                            ThumbnailLoader.getInstance().load(view.getContext(), artBg, art,
                                    R.drawable.art_placeholder, artPx);
                        } else {
                            ThumbnailLoader.getInstance().load(view.getContext(), playerArt, art,
                                    R.drawable.art_placeholder, artPx);
                            ThumbnailLoader.getInstance().loadBlurred(view.getContext(), artBg, art);
                        }
                    }
                }
                if (tab[0] == 1 && (shownQueueIndex[0] != playerController.getQueuePosition()
                        || shownQueueSize[0] != playerController.getQueueSize())) {
                    showQueueList.run();
                }
                if (tab[0] == 0) {
                    String k = current == null ? "" : String.valueOf(current.pageUrl);
                    if (!k.equals(shownOnlineKey[0])) showSearchList.run();
                }
                if (tab[0] == 2) {
                    String k = current == null ? "" : current.favoriteKey();
                    if (!k.equals(shownHistoryKey[0])) showHistoryList.run();
                }
                h.postDelayed(this, 400);
            }
        };
        playerHandler = h;
        playerUpdater = updater;
        h.post(updater);
        pPlayPause.post(pPlayPause::requestFocus);
        bumpHud();
    }

    // ---- Reproductor sin música: presentación detenida y logo ----

    @Nullable private ImageView playerAfkLogo;
    /** Desde cuándo la reproducción está terminada (0 = no lo está). */
    private long playerEndedSince = 0L;
    /** Última tecla o toque con el reproductor abierto. */
    private long lastPlayerInteraction = 0L;
    /** Margen antes de dar la música por terminada (la cola online puede estar añadiendo la siguiente). */
    private static final long ENDED_GRACE_MS = 2500L;
    private static final long AFK_MS = 15_000L;

    /**
     * Música terminada (no queda nada por delante; una pausa voluntaria no cuenta): la
     * presentación se detiene en una foto. Si además pasan 15 s sin interacción, aparece el
     * logo abajo a la derecha. Cualquier tecla lo quita; si vuelve a sonar algo, la
     * presentación sigue.
     */
    private void updatePlayerIdle(@NonNull com.directozfy.ui.DynamicCoverView dynamic) {
        long now = android.os.SystemClock.uptimeMillis();
        boolean ended = playerController != null && playerController.isEnded()
                && playerPending == null && !seqExtracting;
        if (!ended) playerEndedSince = 0L;
        else if (playerEndedSince == 0L) playerEndedSince = now;
        boolean stopped = playerEndedSince != 0L && now - playerEndedSince >= ENDED_GRACE_MS;
        if (stopped && dynamic.hasImages() && !dynamic.isFrozen()) dynamic.freeze();
        if (!stopped && dynamic.isFrozen()) dynamic.resume();
        long idleFrom = Math.max(playerEndedSince + ENDED_GRACE_MS, lastPlayerInteraction);
        setAfkLogoVisible(stopped && now - idleFrom >= AFK_MS);
    }

    private void setAfkLogoVisible(boolean visible) {
        ImageView logo = playerAfkLogo;
        if (logo == null) return;
        boolean shown = logo.getVisibility() == View.VISIBLE;
        if (visible == shown) return;
        logo.animate().cancel();
        if (visible) {
            logo.setVisibility(View.VISIBLE);
            logo.animate().alpha(0.6f).setDuration(1200).start();
        } else {
            logo.animate().alpha(0f).setDuration(200)
                    .withEndAction(() -> logo.setVisibility(View.GONE)).start();
        }
    }

    /** Hubo interacción con el reproductor abierto: quita el logo enseguida. */
    private void notePlayerInteraction() {
        lastPlayerInteraction = android.os.SystemClock.uptimeMillis();
        setAfkLogoVisible(false);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (playerOverlay != null) notePlayerInteraction();
        return super.dispatchTouchEvent(ev);
    }

    /** Fila de la lista del reproductor: título y artista (la que suena ilumina su índice). */
    @NonNull
    private static String rowLabel(@NonNull String title, @NonNull String artist) {
        return title + (artist.isEmpty() ? "" : " — " + artist);
    }

    /** Coloca junto al botón una pista con lo que hace (su descripción). */
    private void showHintFor(@NonNull View target) {
        TextView hint = playerHint;
        View root = playerOverlay;
        if (hint == null || root == null || hudHidden) return;
        CharSequence text = target.getContentDescription();
        if (target instanceof TextView && ((TextView) target).getText().length() > 0) text = null;
        if (text == null || text.length() == 0) {
            hint.setVisibility(View.INVISIBLE);
            return;
        }
        hint.setText(text);
        hint.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int[] rootLoc = new int[2];
        int[] loc = new int[2];
        root.getLocationInWindow(rootLoc);
        target.getLocationInWindow(loc);
        float d = getResources().getDisplayMetrics().density;
        int x = loc[0] - rootLoc[0] + target.getWidth() / 2 - hint.getMeasuredWidth() / 2;
        if (isInside(target, hudTop)) {
            // Barra superior: justo debajo y centrada en el botón; solo si se sale por la
            // derecha se alinea al borde derecho del ojo. Volver, a su borde izquierdo.
            if (target == playerBack) {
                x = loc[0] - rootLoc[0];
            } else if (playerEye != null) {
                int[] el = new int[2];
                playerEye.getLocationInWindow(el);
                int eyeRight = el[0] - rootLoc[0] + playerEye.getWidth();
                if (x + hint.getMeasuredWidth() > eyeRight) x = eyeRight - hint.getMeasuredWidth();
            }
        }
        // Límite derecho: el de la columna de controles (si la lista está abierta, no la invade).
        int right = root.getWidth();
        View column = hudTop != null && hudTop.getParent() instanceof View ? (View) hudTop.getParent() : null;
        if (column != null && isInside(target, column)) {
            int[] cl = new int[2];
            column.getLocationInWindow(cl);
            right = cl[0] - rootLoc[0] + column.getWidth();
        }
        if (!isInside(target, hudTop)) {
            x = Math.max((int) (8 * d), Math.min(x, right - hint.getMeasuredWidth() - (int) (8 * d)));
        }
        boolean top = isInside(target, hudTop);
        int y = top ? loc[1] - rootLoc[1] + target.getHeight() + (int) (6 * d)
                : loc[1] - rootLoc[1] - hint.getMeasuredHeight() - (int) (6 * d);
        hint.setTranslationX(x);
        hint.setTranslationY(y);
        hint.setAlpha(1f);
        hint.setVisibility(View.VISIBLE);
    }

    // ---- Controles del reproductor que se ocultan solos ----

    private boolean hudHidden = false;
    /** Carátula a pantalla completa: con los controles inactivos la lista se oculta (invisible). */
    private boolean playerFullArt = false;
    @Nullable private View playerBack;
    /** La tecla que solo mostró los controles: su ACTION_UP tampoco debe actuar. */
    private int swallowKeyUp = -1;
    private final Runnable hideHudTask = () -> setHudVisible(false);
    /** Carátula completa: la lista se vuelve invisible tras 5 s sin tocarla. */
    private final Runnable listIdleTask = () -> setPlayerListIdle(true);

    /**
     * Opacidad de la lista (y del ojo que la cierra) en reposo: con carátula completa, invisible
     * (antes 20 %); vuelve al navegar por ella. Sin carátula completa, siempre visible.
     */
    private float listIdleAlpha() {
        return playerFullArt ? 0f : 1f;
    }

    private void setPlayerListIdle(boolean idle) {
        handler.removeCallbacks(listIdleTask);
        if (playerListPanel == null) return;
        if (idle && !hudHidden) return;
        float a = idle ? listIdleAlpha() : 1f;
        playerListPanel.animate().alpha(a).setDuration(idle ? 400 : 150).start();
        if (playerEye != null && hudHidden && playerListVisible) {
            playerEye.animate().alpha(a).setDuration(idle ? 400 : 150).start();
        }
    }

    /** Se navega en la lista: a opacidad completa y, en reposo, de nuevo invisible. */
    private void bumpPlayerList() {
        if (!playerFullArt) return;
        setPlayerListIdle(false);
        if (hudHidden) handler.postDelayed(listIdleTask, 5000L);
    }

    /** Hubo interacción en los controles: mostrarlos y reiniciar la cuenta de 5 s. */
    private void bumpHud() {
        handler.removeCallbacks(hideHudTask);
        if (playerOverlay == null) return;
        if (hudHidden) setHudVisible(true);
        handler.postDelayed(hideHudTask, 5000L);
    }

    /** Ocultar deja la imagen y la lista; mostrar devuelve barra superior, controles y pista. */
    private void setHudVisible(boolean visible) {
        if (playerOverlay == null) return;
        if (!visible) handler.removeCallbacks(hideHudTask);
        hudHidden = !visible;
        // Oculto = invisible (también con carátula completa; la lista también, en reposo).
        float hiddenAlpha = 0f;
        if (hudControls != null) {
            hudControls.animate().alpha(visible ? 1f : hiddenAlpha).setDuration(visible ? 150 : 400).start();
        }
        // Avisos: con los controles ocultos bajan a su sitio (no se quedan flotando a media altura).
        View noticeHost = playerOverlay.findViewById(R.id.notice_host);
        if (noticeHost != null && hudControls != null) {
            noticeHost.animate().translationY(visible ? 0f : hudControls.getHeight())
                    .setDuration(visible ? 150 : 400).start();
        }
        setPlayerListIdle(!visible);
        if (hudTop instanceof ViewGroup) {
            // Uno a uno: con la lista abierta el ojo tachado sigue visible (es como se cierra).
            ViewGroup top = (ViewGroup) hudTop;
            for (int i = 0; i < top.getChildCount(); i++) {
                View c = top.getChildAt(i);
                boolean keep = c == playerEye && playerListVisible;
                float a = visible ? 1f : keep ? listIdleAlpha() : hiddenAlpha;
                c.animate().alpha(a).setDuration(visible ? 150 : 400).start();
            }
        }
        if (playerHint != null) {
            if (visible) {
                View f = getCurrentFocus();
                if (f != null && (isInside(f, hudTop) || isInside(f, hudControls))) showHintFor(f);
            } else {
                playerHint.setVisibility(View.INVISIBLE);
            }
        }
    }

    /**
     * Pone las filas en la lista del reproductor. Si es la misma pestaña, actualiza en sitio
     * (no se pierde el foco ni la posición al cambiar de canción).
     */
    private void setPlayerRows(@NonNull ListView list, @NonNull List<String> labels, int tabId,
                               int playing) {
        android.widget.ListAdapter current = list.getAdapter();
        if (current instanceof PlayerRows && Integer.valueOf(tabId).equals(list.getTag())) {
            PlayerRows a = (PlayerRows) current;
            a.playing = playing;
            a.setNotifyOnChange(false);
            a.clear();
            a.addAll(labels);
            a.notifyDataSetChanged();
            return;
        }
        list.setTag(tabId);
        PlayerRows rows = playerRows(list, new ArrayList<>(labels));
        rows.playing = playing;
        list.setAdapter(rows);
    }

    /**
     * Filas enfocables que sí disparan el OnItemClickListener (clic con D-pad o táctil). La que
     * suena va "activada" (índice iluminado, como en las listas principales); se usa activated
     * y no selected porque ListView reescribe el estado selected de sus filas.
     */
    private final class PlayerRows extends ArrayAdapter<String> {
        private final ListView list;
        int playing = -1;

        PlayerRows(@NonNull ListView list, @NonNull List<String> labels) {
            super(MainActivity.this, R.layout.item_player_row, R.id.row_text, labels);
            this.list = list;
        }

        @NonNull
        @Override
        public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            // Sin super.getView: ArrayAdapter vuelve a poner el texto en cada maquetado, y con el
            // título desplazándose eso reiniciaba la fila (parte del parpadeo de títulos largos).
            View v = convertView != null ? convertView
                    : LayoutInflater.from(MainActivity.this).inflate(R.layout.item_player_row, parent, false);
            TextView text = v.findViewById(R.id.row_text);
            String label = String.valueOf(getItem(position));
            if (!label.contentEquals(text.getText())) text.setText(label);
            TextView index = v.findViewById(R.id.row_index);
            String n = String.valueOf(position + 1);
            if (!n.contentEquals(index.getText())) index.setText(n);
            v.setActivated(position == playing);
            v.setOnClickListener(x -> list.performItemClick(x, position, getItemId(position)));
            com.directozfy.ui.TextScroll.bindRow(v, text);
            return v;
        }
    }

    private PlayerRows playerRows(@NonNull ListView list, @NonNull List<String> labels) {
        return new PlayerRows(list, labels);
    }

    private void hidePlayerDialog(boolean returnFocus) {
        handler.removeCallbacks(hideHudTask);
        handler.removeCallbacks(listIdleTask);
        if (playerDynamic != null) playerDynamic.stop();
        playerDynamic = null;
        playerAfkLogo = null;
        playerEndedSince = 0L;
        hudTop = null;
        hudControls = null;
        playerListPanel = null;
        playerHint = null;
        playerEye = null;
        playerSeekForward = null;
        playerListView = null;
        playerTabs = null;
        playerBack = null;
        hudHidden = false;
        swallowKeyUp = -1;
        if (playerHandler != null && playerUpdater != null) playerHandler.removeCallbacks(playerUpdater);
        playerHandler = null;
        playerUpdater = null;
        playerPending = null;
        updateLoader();
        // Primero devolver la pantalla principal y su foco; después quitar la capa. Si se quita
        // con el foco dentro, Android enfoca el primer botón visible del menú y abre esa sección.
        View mainRoot = findViewById(R.id.main_root);
        swappingList = true;
        try {
            if (mainRoot != null) mainRoot.setVisibility(View.VISIBLE);
            if (playerOverlay != null) {
                View target = nowPlayingBoxView != null && nowPlayingBoxView.getVisibility() == View.VISIBLE
                        ? nowPlayingBoxView : currentNavButton();
                if (returnFocus || playerOverlay.hasFocus()) target.requestFocus();
                ViewGroup parent = (ViewGroup) playerOverlay.getParent();
                if (parent != null) parent.removeView(playerOverlay);
                playerOverlay = null;
            }
        } finally {
            swappingList = false;
        }
    }

    private void updatePlayerDialog(TextView title, TextView artist, TextView progress,
                                    ProgressBar progressBar, ImageButton playPause,
                                    ImageButton shuffle, ImageButton repeat,
                                    ImageButton favorite, ImageButton sleep) {
        if (playerController == null) return;
        Song current = playerController.getCurrentSong();
        String t = current != null ? current.displayTitle() : getString(R.string.no_song_playing);
        String a = current != null ? current.displaySubtitle() : "";
        if (!t.contentEquals(title.getText())) title.setText(t);
        if (!a.contentEquals(artist.getText())) artist.setText(a);
        boolean playing = playerController.isPlaying();
        playPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        CharSequence desc = getString(playing ? R.string.pause : R.string.play);
        if (!desc.equals(playPause.getContentDescription())) {
            playPause.setContentDescription(desc);
            if (playPause.hasFocus()) showHintFor(playPause);
        }
        shuffle.setActivated(playerController.isShuffleEnabled());
        int rm = playerController.getRepeatMode();
        repeat.setActivated(rm != Player.REPEAT_MODE_OFF);
        repeat.setImageResource(rm == Player.REPEAT_MODE_ONE ? R.drawable.ic_mdi_repeat_one
                : rm == Player.REPEAT_MODE_ALL ? R.drawable.ic_mdi_repeat : R.drawable.ic_mdi_repeat_off);
        boolean fav = current != null && favoritesManager.isFavorite(current);
        if (favorite.isActivated() != fav || favorite.getTag() == null) {
            favorite.setTag(Boolean.TRUE);
            favorite.setActivated(fav);
            favorite.setImageResource(fav ? R.drawable.ic_mdi_star : R.drawable.ic_mdi_star_outline);
            favorite.setImageTintList(fav ? favoriteTint() : ContextCompat.getColorStateList(this, R.color.player_toggle));
        }
        sleep.setActivated(sleepAtMs > 0);
        TextView badge = playerOverlay == null ? null : playerOverlay.findViewById(R.id.p_sleep_badge);
        if (badge != null) {
            long left = sleepAtMs - System.currentTimeMillis();
            if (sleepAtMs > 0 && left > 0) {
                badge.setText(String.valueOf((left + 59_999L) / 60_000L));
                badge.setVisibility(View.VISIBLE);
            } else {
                badge.setVisibility(View.GONE);
            }
        }
        long pos = playerController.getCurrentPositionMs();
        long dur = playerController.getDurationMs();
        if (dur <= 0 && current != null) dur = current.durationMs;
        progress.setText(formatTime(pos) + " / " + formatTime(dur));
        progressBar.setProgress(dur > 0 ? (int) Math.min(1000, pos * 1000 / dur) : 0);
    }

    /** Estrella activa: amarillo-naranja (también con foco: el foco ya es oscuro). */
    @NonNull
    private android.content.res.ColorStateList favoriteTint() {
        return android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.favorite));
    }

    @NonNull
    private static String joinErrors(@NonNull List<String> errors) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < errors.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(errors.get(i));
        }
        return sb.toString();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && onlineQueryInput != null) {
            imm.hideSoftInputFromWindow(onlineQueryInput.getWindowToken(), 0);
        }
    }

    // ---- Estados ----

    private void setLoading(boolean loading, @Nullable String message) {
        // Animación global; al terminar no se corta: los puntos acaban su pasada.
        listLoading = loading;
        updateLoader();
        if (loading) {
            statusText.setVisibility(View.VISIBLE);
            statusText.setText(message != null ? message : getString(R.string.loading));
            parkFocusBeforeHidingList();
            listView.setVisibility(View.GONE);
        }
    }

    private void showEmpty() {
        setLoading(false, null);
        statusText.setVisibility(View.VISIBLE);
        statusText.setText(R.string.empty_library_detail);
        countText.setText("");
        parkFocusBeforeHidingList();
            listView.setVisibility(View.GONE);
    }

    private void showError(String message) {
        setLoading(false, null);
        statusText.setVisibility(View.VISIBLE);
        statusText.setText(message);
        countText.setText("");
        parkFocusBeforeHidingList();
            listView.setVisibility(View.GONE);
        scanButton.requestFocus();
    }

    // ---- Reproducción (PlayerController.Listener) ----

    private void markPlayingRow() {
        if (playerController == null || listView.getAdapter() != songAdapter) return;
        Song current = playerController.getCurrentSong();
        int index = -1;
        if (current != null) {
            for (int i = 0; i < shownSongs.size(); i++) {
                Song s = shownSongs.get(i);
                if (s.equals(current) || (current.pageUrl != null && current.pageUrl.equals(s.pageUrl))) {
                    index = i;
                    break;
                }
            }
        }
        songAdapter.setPlayingPosition(index);
    }

    @Override
    public void onStateChanged(boolean isPlaying, Song current, long positionMs, long durationMs) {
        if (nowPlayingBoxView != null) {
            boolean show = current != null;
            if (!show && nowPlayingBoxView.hasFocus()) songsButton.requestFocus();
            nowPlayingBoxView.setVisibility(show ? View.VISIBLE : View.GONE);
            updateNavFocusEdges();
        }
        String key = current == null ? null : current.favoriteKey();
        if (!Objects.equals(key, lastCurrentKey)) {
            lastCurrentKey = key;
            onCurrentSongChanged(current);
            markPlayingRow();
            updateNavCounts();
        }
        if (!isPlaying && current != null && playerController != null) {
            sessionStore.save(playerController.getQueue(), playerController.getQueuePosition(), positionMs);
        }
        if (nowPlayingProgress != null) {
            nowPlayingProgress.setProgress(durationMs > 0
                    ? (int) Math.min(1000, positionMs * 1000 / durationMs) : 0);
        }
        if (current != null) {
            // Solo si cambia: volver a poner el mismo texto reinicia el carrusel.
            String dt = current.displayTitle();
            String ds = current.displaySubtitle();
            if (!dt.contentEquals(nowPlayingTitle.getText())) nowPlayingTitle.setText(dt);
            if (!ds.contentEquals(nowPlayingArtist.getText())) nowPlayingArtist.setText(ds);
            if (playPauseButton != null) {
                playPauseButton.setImageResource(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
                playPauseButton.setContentDescription(getString(isPlaying ? R.string.pause : R.string.play));
            }
            progressText.setText(formatTime(positionMs) + " / " + formatTime(durationMs));
            String art = current.artworkUrl;
            if (art == null && !current.isOnline() && "content".equals(current.uri.getScheme())) {
                art = current.uri.toString();
            }
            String artKey = art == null ? "" : art;
            if (!Objects.equals(lastNowPlayingArtKey, artKey)) {
                lastNowPlayingArtKey = artKey;
                ThumbnailLoader.getInstance().load(this, nowPlayingArt, art, R.drawable.art_placeholder, 448);
            }
        } else {
            nowPlayingTitle.setText(R.string.no_song_playing);
            nowPlayingArtist.setText("");
            if (playPauseButton != null) {
                playPauseButton.setImageResource(R.drawable.ic_play);
                playPauseButton.setContentDescription(getString(R.string.play));
            }
            progressText.setText("");
            if (lastNowPlayingArtKey != null) {
                lastNowPlayingArtKey = null;
                nowPlayingArt.setImageResource(R.drawable.art_placeholder);
            }
        }
    }

    @Override
    public void onError(String message) {
        // Error de reproducción: se avisa, pero no se oculta la biblioteca.
        clearPlayerPending();
        Notice.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private String formatTime(long ms) {
        if (ms <= 0) return "0:00";
        long totalSeconds = ms / 1000;
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60);
    }

    // ---- Teclas: multimedia, atrás ----

    @NonNull
    private View currentNavButton() {
        switch (mode) {
            case MODE_PLAYLISTS: return playlistsButton;
            case MODE_ONLINE: return onlineButton;
            case MODE_FAVORITES: return favoritesButton;
            case MODE_HISTORY: return historyButton;
            case MODE_REMOTE_FAVORITES: return remoteFavoritesButton;
            case MODE_REMOTE_PLAYLISTS: return remotePlaylistsButton;
            case MODE_REMOTE_HISTORY: return remoteHistoryButton;
            default: return songsButton;
        }
    }

    /**
     * Teclas globales.
     * Reproductor: si los controles están ocultos, la primera tecla solo los muestra (no
     * acciona el botón enfocado); navegar por la lista no los muestra, solo cuando el cursor
     * pasa a un control; Atrás oculta los controles y, si ya están ocultos, cierra.
     * Pantalla principal: izquierda hacia el menú lleva a la sección actual; arriba desde la
     * lista va al campo de búsqueda; abajo en la última fila se queda ahí.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int k = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN) lastNavKeyAt = android.os.SystemClock.uptimeMillis();
        if (sleepBlackout != null) {
            // Cualquier tecla "enciende": quita la pantalla negra (sin hacer nada más).
            if (event.getAction() == KeyEvent.ACTION_UP) hideSleepBlackout();
            return true;
        }
        if (playerOverlay != null) {
            notePlayerInteraction();
            if (event.getAction() == KeyEvent.ACTION_UP && k == swallowKeyUp) {
                swallowKeyUp = -1;
                return true;
            }
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    if (!hudHidden) setHudVisible(false); else hidePlayerDialog(true);
                }
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                View f = getCurrentFocus();
                boolean inList = f != null && playerListPanel != null && isInside(f, playerListPanel);
                if (inList && k == KeyEvent.KEYCODE_DPAD_LEFT) {
                    // Izquierda: desde la primera pestaña o desde cualquier fila, siempre al ojo.
                    View target = null;
                    if (f == firstPlayerTab()) target = playerEye;
                    else if (playerListView != null && (f == playerListView || isInside(f, playerListView))) target = playerEye;
                    if (target != null) {
                        target.requestFocus();
                        bumpHud();
                        return true;
                    }
                }
                if (inList) {
                    bumpPlayerList();
                    boolean r = super.dispatchKeyEvent(event);
                    View nf = getCurrentFocus();
                    if (nf != null && playerListPanel != null && !isInside(nf, playerListPanel)) bumpHud();
                    return r;
                }
                // A la lista solo se entra hacia la derecha desde el ojo tachado y desde
                // "avanzar 10 s"; desde otros botones no se cae en ella.
                int pdir = k == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                        : k == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                        : k == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                        : k == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN : 0;
                // En la barra de progreso ◀ ▶ son retroceder/adelantar: no se filtran (antes, con
                // la lista abierta, ▶ "apuntaba" a la lista y se descartaba sin adelantar).
                boolean onBar = f != null && f.getId() == R.id.player_progress_bar
                        && (pdir == View.FOCUS_LEFT || pdir == View.FOCUS_RIGHT);
                if (!hudHidden && f != null && pdir != 0 && playerListPanel != null && !onBar
                        && !(pdir == View.FOCUS_RIGHT && (f == playerEye || f == playerSeekForward))) {
                    View next = f.focusSearch(pdir);
                    if (next != null && isInside(next, playerListPanel)) {
                        bumpHud();
                        if (pdir == View.FOCUS_DOWN && hudTop != null && isInside(f, hudTop)) {
                            View bar = playerOverlay.findViewById(R.id.player_progress_bar);
                            if (bar != null) bar.requestFocus();
                        }
                        return true;
                    }
                }
                boolean wasHidden = hudHidden;
                bumpHud();
                boolean nav = k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN
                        || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
                        || k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                        || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
                if (wasHidden && nav) {
                    swallowKeyUp = k;
                    return true;
                }
            }
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            View f = getCurrentFocus();
            // Búsquedas recientes (a la izquierda del buscador): solo se llega desde el propio
            // buscador moviéndose a la izquierda; desde cualquier otro sitio se va al campo.
            int dir = k == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                    : k == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                    : k == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                    : k == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN : 0;
            if (f != null && dir != 0 && f != searchHistoryButton
                    && !(dir == View.FOCUS_LEFT && isInside(f, onlineSearchBar))
                    && !(f == onlineQueryInput && onlineQueryInput.isEditing())) {
                View next = f.focusSearch(dir);
                if (next == searchHistoryButton) {
                    onlineQueryInput.requestFocus();
                    return true;
                }
            }
            if (f != null && (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN)
                    && isInside(f, listView)) {
                View row = f;
                while (row.getParent() != listView && row.getParent() instanceof View) row = (View) row.getParent();
                int pos = listView.getChildAdapterPosition(row);
                RecyclerView.Adapter<?> ad = listView.getAdapter();
                if (k == KeyEvent.KEYCODE_DPAD_DOWN && ad != null && pos == ad.getItemCount() - 1) {
                    return true; // última fila (p. ej. "Ver más resultados"): se queda
                }
                if (k == KeyEvent.KEYCODE_DPAD_UP && pos == 0 && onlineSearchBar.getVisibility() == View.VISIBLE) {
                    onlineQueryInput.requestFocus();
                    return true;
                }
            }
            if (f != null && k == KeyEvent.KEYCODE_DPAD_DOWN && listView.getVisibility() != View.VISIBLE
                    && (f == onlineQueryInput || isInside(f, onlineSearchBar))) {
                return true; // sección vacía: el buscador es lo último; abajo no sale al menú
            }
            if (f != null && k == KeyEvent.KEYCODE_DPAD_UP && (f == onlineQueryInput || isInside(f, onlineSearchBar))) {
                // Arriba desde el buscador: a la barra superior, no al menú. Dentro de una
                // playlist, a "‹ Nombre" (volver); en la lista de playlists, a "＋ Nueva
                // playlist"; en lo demás, al Gestor o a Configuración.
                View target;
                if (backButton.getVisibility() == View.VISIBLE) target = backButton;
                else if (newPlaylistButton.getVisibility() == View.VISIBLE) target = newPlaylistButton;
                else if (f == onlineQueryInput && managerButton.getVisibility() == View.VISIBLE) target = managerButton;
                else target = settingsButton;
                target.requestFocus();
                return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && k == KeyEvent.KEYCODE_DPAD_LEFT) {
            View f = getCurrentFocus();
            // Botones dentro de una fila (⭐, ⋮): su propia navegación vuelve a la fila.
            if (f != null && f.getParent() != listView && isInside(f, listView)) {
                return super.dispatchKeyEvent(event);
            }
            // ◀ en Remoto: a Local (las pestañas Local | Remoto van lado a lado).
            if (f == navRemoteTab) {
                navLocalTab.requestFocus();
                return true;
            }
            // ◀ desde el menú lateral: a la tarjeta del reproductor (si hay algo sonando).
            if (f != null && (isNavButton(f) || f == usbButton) && nowPlayingBoxView != null
                    && nowPlayingBoxView.getVisibility() == View.VISIBLE) {
                nowPlayingBoxView.requestFocus();
                return true;
            }
            if (f != null) {
                View next = f.focusSearch(View.FOCUS_LEFT);
                View nav = currentNavButton();
                boolean toCard = (next == nowPlayingBoxView || next == playPauseButton)
                        && f != nowPlayingBoxView && f != playPauseButton;
                // Desde el contenido, ◀ nunca cae en Local | Remoto: va a la sección actual.
                if ((next == navLocalTab || next == navRemoteTab) && !isNavButton(f)) {
                    nav.requestFocus();
                    return true;
                }
                if (((next == songsButton || next == playlistsButton || next == onlineButton
                        || next == favoritesButton || next == historyButton || next == remoteFavoritesButton
                        || next == remotePlaylistsButton || next == remoteHistoryButton) && next != nav
                        && !isNavButton(f)) || toCard) {
                    nav.requestFocus();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Nullable
    private View firstPlayerTab() {
        if (playerTabs == null) return null;
        for (View t : playerTabs) if (t.getVisibility() == View.VISIBLE) return t;
        return null;
    }

    private static boolean isInside(@NonNull View v, @Nullable View ancestor) {
        if (ancestor == null) return false;
        android.view.ViewParent p = v.getParent();
        while (p instanceof View) {
            if (p == ancestor) return true;
            p = p.getParent();
        }
        return false;
    }

    private boolean isNavButton(@NonNull View v) {
        return v == songsButton || v == playlistsButton || v == onlineButton
                || v == favoritesButton || v == historyButton || v == usbButton
                || v == remoteFavoritesButton || v == remotePlaylistsButton || v == remoteHistoryButton
                || v == navLocalTab || v == navRemoteTab;
    }

    @Override
    public boolean onKeyDown(int keyCode, @NonNull KeyEvent event) {
        if (playerController != null) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    playerController.togglePlayPause();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                    if (!playerController.isPlaying()) playerController.togglePlayPause();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                case KeyEvent.KEYCODE_MEDIA_STOP:
                    playerController.pause();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    playerController.next();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    playerController.previous();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    playerController.seekRelative(10_000);
                    return true;
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    playerController.seekRelative(-10_000);
                    return true;
                default:
                    break;
            }
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (playerOverlay != null) {
                hidePlayerDialog(true);
                return true;
            }
            if (mode == MODE_PLAYLISTS && openPlaylistId != null) {
                showPlaylists();
                playlistsButton.requestFocus();
                return true;
            }
            if (mode == MODE_REMOTE_PLAYLISTS && openRemotePlaylistUri != null) {
                showRemotePlaylists();
                remotePlaylistsButton.requestFocus();
                return true;
            }
            if (isRemoteMode(mode)) {
                showOnlineSearch();
                onlineButton.requestFocus();
                return true;
            }
            if (mode == MODE_ONLINE && remoteSide) {
                switchNavSide(false);
                return true;
            }
            if (mode != MODE_SONGS) {
                showSongs();
                songsButton.requestFocus();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }
}
