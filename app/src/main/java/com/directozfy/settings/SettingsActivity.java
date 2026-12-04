package com.directozfy.settings;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.os.LocaleListCompat;

import com.directozfy.BuildConfig;
import com.directozfy.R;
import com.directozfy.metadata.MetadataCoordinator;
import com.directozfy.metadata.MetadataRepository;
import com.directozfy.spotify.LoginActivity;
import com.directozfy.spotify.SpotifySessionManager;
import com.directozfy.ui.ThumbnailLoader;

/**
 * Configuración con dos pestañas: General y Avanzado. Navegable con D-pad.
 * Lo experimental (búsqueda online, descargas) vive en Avanzado, desactivado por defecto.
 */
public class SettingsActivity extends AppCompatActivity {

    /** Abre directamente "Acerca de" (Configuración se cierra al abrirlo). */
    public static final String EXTRA_ABOUT = "about";

    private AppSettings settings;
    private LinearLayout content;
    private Button tabGeneral;
    private Button tabPlayer;
    private Button tabAdvanced;
    private TextView spotifyAccountValue;
    private int currentTab = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        com.directozfy.ui.Hud.apply(this);
        super.onCreate(savedInstanceState);
        settings = new AppSettings(this);
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_ABOUT, false)) {
            showAboutAsScreen();
            return;
        }

        // A la izquierda, el modal (pestañas + opciones y su barra inferior); a la derecha, a todo
        // el alto, el panel con la explicación de la opción enfocada (no lo cruza la barra).
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(getColor(R.color.bg));
        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);
        root.addView(main, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // Pestañas: dentro del área desplazable, se mueven con el contenido.
        ScrollView scroll = new ScrollView(this);
        scroll.setFadingEdgeLength(0);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(dp(24), dp(18), dp(24), 0);
        // General | Reproductor | Avanzado. "Reproductor" (01-12-2026) reúne lo del reproductor
        // que antes estaba en General y la transición suave entre canciones.
        tabGeneral = tab(R.string.settings_tab_general);
        tabPlayer = tab(R.string.settings_tab_player);
        tabAdvanced = tab(R.string.settings_tab_advanced);
        tabGeneral.setId(View.generateViewId());
        tabPlayer.setId(View.generateViewId());
        tabAdvanced.setId(View.generateViewId());
        tabAdvanced.setNextFocusRightId(tabAdvanced.getId());
        Button[] allTabs = {tabGeneral, tabPlayer, tabAdvanced};
        int[][] tabHints = {
                {R.string.settings_tab_general, R.string.settings_hint_tab_general},
                {R.string.settings_tab_player, R.string.settings_hint_tab_player},
                {R.string.settings_tab_advanced, R.string.settings_hint_tab_advanced}};
        for (int i = 0; i < allTabs.length; i++) {
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            if (i > 0) tlp.leftMargin = dp(8);
            tabs.addView(allTabs[i], tlp);
            final int idx = i;
            // Cambian al enfocarlas, sin confirmar.
            allTabs[i].setOnFocusChangeListener((v, f) -> {
                if (f) showHint(tabHints[idx][0], tabHints[idx][1]);
                if (f && currentTab != idx) showTab(idx);
            });
            allTabs[i].setOnClickListener(v -> showTab(idx));
        }
        body.addView(tabs);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(16), dp(24), dp(24));
        body.addView(content);
        scroll.addView(body);
        main.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        settingsScroll = scroll;
        // Al bajar por las opciones, la enfocada no queda pegada al borde inferior: se deja
        // a la vista el margen de abajo (el último elemento ya no toca el borde).
        scroll.getViewTreeObserver().addOnGlobalFocusChangeListener((o, n) -> keepMarginBelow(n));

        // Barra inferior, siempre visible y con borde: Acerca de (izquierda) ··· Volver (derecha,
        // con el foco). A "Acerca de" solo se llega desde Volver (flecha izquierda).
        LinearLayout bar = com.directozfy.ui.Modals.bar(this);
        aboutButton = barButton(R.string.settings_about_title);
        backButton = barButton(R.string.settings_back);
        bar.addView(aboutButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        bar.addView(backButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        main.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(hintPanel(), new LinearLayout.LayoutParams(dp(250), ViewGroup.LayoutParams.MATCH_PARENT));
        backButton.setNextFocusLeftId(aboutButton.getId());
        backButton.setNextFocusRightId(backButton.getId());
        backButton.setNextFocusDownId(backButton.getId());
        aboutButton.setNextFocusRightId(backButton.getId());
        aboutButton.setNextFocusLeftId(aboutButton.getId());
        aboutButton.setNextFocusDownId(aboutButton.getId());
        backButton.setOnClickListener(v -> finish());
        aboutButton.setOnClickListener(v -> {
            startActivity(new android.content.Intent(this, SettingsActivity.class)
                    .putExtra(EXTRA_ABOUT, true));
            finish();
        });
        hinted(backButton, R.string.settings_back, R.string.settings_hint_back);
        hinted(aboutButton, R.string.settings_about_title, R.string.settings_hint_about);

        setContentView(root);
        if (getWindow() != null) {
            // Tamaño de modal ajustado al contenido, sin pasar del 92 % de la pantalla.
            // El ancho sigue al tamaño de la interfaz: 640 dp (0,8×), 750 dp (1×), 860 dp (1,2×).
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            float hud = Math.max(0.8f, Math.min(1.2f, new AppSettings(this).getHudScale()));
            int widthDp = Math.round(640 + (hud - 0.8f) * 550);
            getWindow().setLayout(Math.min(dp(widthDp), Math.round(dm.widthPixels * 0.92f)),
                    Math.min(dp(540), Math.round(dm.heightPixels * 0.92f)));
        }
        int startTab = savedInstanceState != null ? savedInstanceState.getInt("tab", 0) : 0;
        if (startTab < 0 || startTab > 2) startTab = 0;
        showTab(startTab);
        // Al abrir, el foco va a la pestaña (General, o la que estaba abierta).
        allTabs[startTab].requestFocus();
        showHint(tabHints[startTab][0], tabHints[startTab][1]);
    }

    @Nullable private ScrollView settingsScroll;

    /** Si la vista enfocada está en las opciones, deja 24 dp visibles por debajo de ella. */
    private void keepMarginBelow(@Nullable View focused) {
        ScrollView sv = settingsScroll;
        if (sv == null || focused == null || content == null) return;
        View p = focused;
        while (p != null && p != content) p = p.getParent() instanceof View ? (View) p.getParent() : null;
        if (p == null) return;
        sv.post(() -> {
            android.graphics.Rect r = new android.graphics.Rect();
            focused.getDrawingRect(r);
            try {
                sv.offsetDescendantRectToMyCoords(focused, r);
            } catch (IllegalArgumentException e) {
                return;
            }
            int want = r.bottom + dp(24) - sv.getHeight();
            if (want > sv.getScrollY()) sv.smoothScrollTo(0, want);
        });
    }

    private Button aboutButton;
    private Button backButton;
    private TextView hintTitle;
    private TextView hintBody;

    /** Panel lateral con el título y la explicación de la opción enfocada. */
    private View hintPanel() {
        LinearLayout hc = new LinearLayout(this);
        hc.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(getColor(R.color.surface));
        bg.setStroke(Math.max(1, dp(1)), getColor(R.color.line));
        hc.setBackground(bg);
        hc.setPadding(dp(18), dp(20), dp(18), dp(18));
        hintTitle = text(R.string.settings_title, 16, R.color.accent, false);
        hintTitle.setPadding(0, 0, 0, dp(10));
        // Título de la pista activa: una línea que se desplaza sola si no cabe.
        com.directozfy.ui.TextScroll.always(hintTitle);
        hintBody = text(R.string.settings_title, 14, R.color.text2, false);
        hintBody.setLineSpacing(dp(3), 1f);
        hintBody.setText("");
        hc.addView(hintTitle);
        hc.addView(hintBody);
        return hc;
    }

    private void showHint(@StringRes int title, @StringRes int body) {
        showHint(getString(title), getString(body));
    }

    private void showHint(CharSequence title, CharSequence body) {
        if (hintTitle == null) return;
        hintTitle.setText(title);
        hintBody.setText(body);
    }

    /** Al enfocar la vista, el panel lateral explica qué hace. */
    private void hinted(View v, @StringRes int title, @StringRes int body) {
        hinted(v, getString(title), getString(body));
    }

    private void hinted(View v, CharSequence title, CharSequence body) {
        View.OnFocusChangeListener prev = v.getOnFocusChangeListener();
        v.setOnFocusChangeListener((x, has) -> {
            if (prev != null) prev.onFocusChange(x, has);
            if (has) showHint(title, body);
        });
    }

    /** A "Acerca de" solo se llega desde Volver: desde cualquier otro sitio se va a Volver. */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (aboutButton != null && backButton != null && e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            int k = e.getKeyCode();
            int dir = k == android.view.KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                    : k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                    : k == android.view.KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                    : k == android.view.KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN : 0;
            View f = getCurrentFocus();
            if (dir != 0 && f != null && f != backButton && f != aboutButton
                    && f.focusSearch(dir) == aboutButton) {
                backButton.requestFocus();
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", currentTab);
    }

    private void showTab(int tab) {
        currentTab = tab;
        tabGeneral.setSelected(tab == 0);
        tabPlayer.setSelected(tab == 1);
        tabAdvanced.setSelected(tab == 2);
        content.removeAllViews();
        spotifyAccountValue = null;
        if (tab == 0) buildGeneral(); else if (tab == 1) buildPlayer(); else buildAdvanced();
        // Subir desde el contenido vuelve a la pestaña activa (no a otra).
        int activeId = (tab == 0 ? tabGeneral : tab == 1 ? tabPlayer : tabAdvanced).getId();
        pointUpTo(content, activeId);
    }

    private void pointUpTo(ViewGroup group, int id) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View c = group.getChildAt(i);
            if (c.isFocusable()) {
                c.setNextFocusUpId(id);
                return;
            }
            if (c instanceof ViewGroup && c.getVisibility() == View.VISIBLE) {
                // Primer elemento enfocable dentro de un contenedor.
                ViewGroup g = (ViewGroup) c;
                for (int k = 0; k < g.getChildCount(); k++) {
                    if (g.getChildAt(k).isFocusable()) {
                        g.getChildAt(k).setNextFocusUpId(id);
                        return;
                    }
                }
            }
        }
    }

    // ---------------- General ----------------

    private void buildGeneral() {
        TextView[] langValue = new TextView[1];
        View langRow = valueRow(R.string.settings_language_title, languageLabel(), v -> {
            String[] labels = {getString(R.string.language_auto), getString(R.string.language_es),
                    getString(R.string.language_en), getString(R.string.language_pt)};
            String[] tags = {"", "es", "en", "pt"};
            int checked = 0;
            LocaleListCompat cur = AppCompatDelegate.getApplicationLocales();
            if (!cur.isEmpty() && cur.get(0) != null) {
                for (int i = 1; i < tags.length; i++) {
                    if (tags[i].equals(cur.get(0).getLanguage())) checked = i;
                }
            }
            com.directozfy.ui.Modals.list(this, getString(R.string.settings_language_title))
                    .items(checkedLabels(labels, checked))
                    .focusIndex(checked)
                    .wrap()
                    .onPick(which -> AppCompatDelegate.setApplicationLocales(tags[which].isEmpty()
                            ? LocaleListCompat.getEmptyLocaleList()
                            : LocaleListCompat.forLanguageTags(tags[which])))
                    .show();
        }, langValue);
        hinted(langRow, R.string.settings_language_title, R.string.settings_hint_language);
        content.addView(langRow);

        TextView[] hudValue = new TextView[1];
        float[] scales = {0.8f, 1f, 1.2f};
        String[] hudLabels = {getString(R.string.hud_small), getString(R.string.hud_normal),
                getString(R.string.hud_large)};
        int hudIndex = 1;
        for (int i = 0; i < scales.length; i++) {
            if (Math.abs(scales[i] - settings.getHudScale()) < 0.01f) hudIndex = i;
        }
        final int checkedHud = hudIndex;
        // Se aplica al momento: la pantalla principal (detrás) se recrea al cambiar la preferencia.
        View hudRow = valueRow(R.string.settings_hud_title, hudLabels[hudIndex], v ->
                com.directozfy.ui.Modals.list(this, getString(R.string.settings_hud_title))
                        .items(checkedLabels(hudLabels, checkedHud))
                        .focusIndex(checkedHud)
                        .wrap()
                        .onPick(which -> {
                            if (which == checkedHud) return;
                            settings.setHudScale(scales[which]);
                            recreate();
                        })
                        .show(), hudValue);
        hinted(hudRow, R.string.settings_hud_title, R.string.settings_hint_hud);
        content.addView(hudRow);

        // Función rápida: el botón de cada fila (salvo en Canciones). Solo se ofrecen las
        // acciones que funcionan ahora (otro proveedor y descargar dependen de Avanzado).
        TextView[] quickValue = new TextView[1];
        View quickRow = valueRow(R.string.settings_quick_title, quickLabel(settings.getQuickAction()), v -> {
            java.util.List<String> ids = new java.util.ArrayList<>();
            for (String q : AppSettings.QUICK_ACTIONS) {
                if (AppSettings.QUICK_OTHER_PROVIDER.equals(q) && !(settings.isOnlineSearchEnabled()
                        && com.directozfy.online.OnlineSearchCoordinator.hasAlternatives(this))) continue;
                if (AppSettings.QUICK_DOWNLOAD.equals(q)
                        && !(settings.isOnlineSearchEnabled() && settings.isDownloadsEnabled())) continue;
                ids.add(q);
            }
            String[] labels = new String[ids.size()];
            int checked = 0;
            for (int i = 0; i < ids.size(); i++) {
                labels[i] = quickLabel(ids.get(i));
                if (ids.get(i).equals(settings.getQuickAction())) checked = i;
            }
            com.directozfy.ui.Modals.list(this, getString(R.string.settings_quick_title))
                    .items(checkedLabels(labels, checked))
                    .focusIndex(checked)
                    .wrap()
                    .onPick(which -> {
                        settings.setQuickAction(ids.get(which));
                        if (quickValue[0] != null) quickValue[0].setText(labels[which]);
                    })
                    .show();
        }, quickValue);
        hinted(quickRow, R.string.settings_quick_title, R.string.settings_hint_quick);
        content.addView(quickRow);

        content.addView(section(R.string.settings_section_metadata));
        content.addView(toggle(R.string.settings_auto_metadata_title,
                R.string.settings_auto_metadata_desc, settings.isAutoMetadataEnabled(),
                settings::setAutoMetadataEnabled));

        // Actualizaciones: GitHub Releases del repositorio público (BuildConfig.REPO_SLUG).
        content.addView(section(R.string.settings_section_updates));
        content.addView(toggle(R.string.settings_updates_auto_title,
                R.string.settings_updates_auto_desc, settings.isUpdateAutoCheck(),
                settings::setUpdateAutoCheck));
        View checkRow = valueRow(R.string.settings_updates_check_title, BuildConfig.VERSION_NAME,
                v -> com.directozfy.update.UpdatePrompt.checkNow(this), new TextView[1]);
        hinted(checkRow, R.string.settings_updates_check_title, R.string.settings_hint_updates_check);
        content.addView(checkRow);
    }

    // ---------------- Reproductor ----------------

    private void buildPlayer() {
        // Transición suave entre canciones (desactivada por defecto): 5, 10 o 15 s.
        int[] secs = {0, 5, 10, 15};
        String[] labels = {getString(R.string.crossfade_off), getString(R.string.crossfade_seconds, 5),
                getString(R.string.crossfade_seconds, 10), getString(R.string.crossfade_seconds, 15)};
        int cur = 0;
        for (int i = 0; i < secs.length; i++) if (secs[i] == settings.getCrossfadeSeconds()) cur = i;
        final int[] checked = {cur};
        TextView[] fadeValue = new TextView[1];
        View fadeRow = valueRow(R.string.settings_crossfade_title, labels[cur], v ->
                com.directozfy.ui.Modals.list(this, getString(R.string.settings_crossfade_title))
                        .items(checkedLabels(labels, checked[0]))
                        .focusIndex(checked[0])
                        .wrap()
                        .onPick(which -> {
                            checked[0] = which;
                            settings.setCrossfadeSeconds(secs[which]);
                            if (fadeValue[0] != null) fadeValue[0].setText(labels[which]);
                        })
                        .show(), fadeValue);
        hinted(fadeRow, R.string.settings_crossfade_title, R.string.settings_crossfade_desc);
        content.addView(fadeRow);

        // "Portada dinámica" solo existe con la carátula a pantalla completa: si se apaga esta,
        // la opción se oculta (el reproductor muestra solo la carátula reducida).
        View dynamicRow = toggle(R.string.settings_dynamic_cover_title, R.string.settings_dynamic_cover_desc,
                settings.isDynamicCoverLocal(), settings::setDynamicCoverLocal);
        dynamicRow.setVisibility(settings.isPlayerFullArt() ? View.VISIBLE : View.GONE);
        // Carátula visible durante el fundido entre fotos (desactivado por defecto).
        View peekRow = toggle(R.string.settings_dynamic_peek_title, R.string.settings_dynamic_peek_desc,
                settings.isDynamicCoverPeek(), settings::setDynamicCoverPeek);
        peekRow.setVisibility(settings.isPlayerFullArt() ? View.VISIBLE : View.GONE);
        content.addView(toggle(R.string.settings_full_art_title, R.string.settings_full_art_desc,
                settings.isPlayerFullArt(), on -> {
                    settings.setPlayerFullArt(on);
                    dynamicRow.setVisibility(on ? View.VISIBLE : View.GONE);
                    peekRow.setVisibility(on ? View.VISIBLE : View.GONE);
                }));
        content.addView(dynamicRow);
        content.addView(peekRow);
    }

    @NonNull
    private String quickLabel(@NonNull String q) {
        switch (q) {
            case AppSettings.QUICK_PLAY_NEXT: return getString(R.string.menu_play_next);
            case AppSettings.QUICK_QUEUE: return getString(R.string.menu_add_queue);
            case AppSettings.QUICK_PLAYLIST: return getString(R.string.menu_add_playlist);
            case AppSettings.QUICK_OTHER_PROVIDER: return getString(R.string.menu_other_provider);
            case AppSettings.QUICK_DOWNLOAD: return getString(R.string.menu_download);
            default: return getString(R.string.favorite_action);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateSpotifyAccountLabel();
        SpotifySessionManager.getInstance(this).addStateListener(accountListener);
    }

    @Override
    protected void onPause() {
        SpotifySessionManager.getInstance(this).removeStateListener(accountListener);
        super.onPause();
    }

    /** Refresca la etiqueta de la cuenta (p. ej. al terminar la comprobación de reproducción). */
    private final SpotifySessionManager.StateListener accountListener =
            (state, username) -> updateSpotifyAccountLabel();

    private void updateSpotifyAccountLabel() {
        if (spotifyAccountValue != null) {
            spotifyAccountValue.setText(spotifyAccountLabel());
        }
    }

    private String spotifyAccountLabel() {
        SpotifySessionManager mgr = SpotifySessionManager.getInstance(this);
        if (mgr.isConnected()) {
            String user = mgr.getCurrentUsername();
            String name = user != null && !user.isEmpty() ? user : "Spotify";
            switch (mgr.getPlayback()) {
                case CHECKING:
                    return getString(R.string.settings_spotify_checking, name);
                case ALLOWED:
                    return getString(R.string.settings_spotify_allowed, name);
                case FREE:
                    return getString(R.string.settings_spotify_free_account, name);
                case BLOCKED:
                    return getString(R.string.settings_spotify_blocked, name);
                default:
                    return name;
            }
        }
        if (mgr.getSessionState() == com.directozfy.core.spotify.SessionKeeper.SessionState.RECONNECTING) {
            return getString(R.string.settings_spotify_reconnecting);
        }
        if (mgr.hasStoredCredentials()) {
            String user = mgr.getSavedUsername();
            return user != null && !user.isEmpty() ? user : getString(R.string.settings_spotify_reconnecting);
        }
        return getString(R.string.settings_spotify_disconnected);
    }

    private String languageLabel() {
        LocaleListCompat cur = AppCompatDelegate.getApplicationLocales();
        if (cur.isEmpty() || cur.get(0) == null) return getString(R.string.language_auto);
        switch (cur.get(0).getLanguage()) {
            case "es": return getString(R.string.language_es);
            case "en": return getString(R.string.language_en);
            case "pt": return getString(R.string.language_pt);
            default: return getString(R.string.language_auto);
        }
    }

    // ---------------- Avanzado ----------------

    private void buildAdvanced() {
        content.addView(section(R.string.settings_section_online));
        LinearLayout onlineBox = new LinearLayout(this);
        onlineBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(toggle(R.string.settings_online_enabled_title,
                R.string.settings_online_enabled_desc, settings.isOnlineSearchEnabled(), on -> {
                    settings.setOnlineSearchEnabled(on);
                    onlineBox.setVisibility(on ? View.VISIBLE : View.GONE);
                    if (on) SpotifySessionManager.getInstance(this).reconnectQuietly(this::updateSpotifyAccountLabel);
                }));
        // Cuenta (inicio de sesión e información de la sesión): solo aquí, en Avanzado.
        TextView[] acctValue = new TextView[1];
        View acctRow = valueRow(R.string.settings_spotify_account_title, spotifyAccountLabel(), v -> {
            SpotifySessionManager mgr = SpotifySessionManager.getInstance(this);
            if (mgr.isConnected() || mgr.hasStoredCredentials()) {
                String user = mgr.getCurrentUsername();
                String display = user != null && !user.isEmpty() ? user : "Spotify";
                String[] actions = {getString(R.string.settings_spotify_logout_action)};
                com.directozfy.ui.Modals.list(this, getString(R.string.settings_spotify_logout_title))
                        .items(java.util.Arrays.asList(actions))
                        .onPick(which -> mgr.logout(() -> {
                            updateSpotifyAccountLabel();
                            com.directozfy.ui.Notice.makeText(this, R.string.settings_spotify_logged_out, Toast.LENGTH_SHORT).show();
                        }))
                        .show();
            } else {
                startActivity(new Intent(this, LoginActivity.class));
            }
        }, acctValue);
        spotifyAccountValue = acctValue[0];
        // El estado de la cuenta puede ser largo: valor debajo del título, no a su derecha.
        LinearLayout acctShell = (LinearLayout) acctRow;
        acctShell.setOrientation(LinearLayout.VERTICAL);
        acctShell.setGravity(Gravity.START);
        acctShell.getChildAt(0).setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        spotifyAccountValue.setPadding(0, dp(4), 0, 0);
        hinted(acctRow, R.string.settings_spotify_account_title, R.string.settings_hint_spotify_account);
        onlineBox.addView(acctRow);
        onlineBox.addView(toggle(R.string.settings_provider_spotify_title,
                R.string.settings_provider_spotify_desc,
                settings.isOnlineProviderEnabled(AppSettings.ONLINE_PROVIDER_SPOTIFY),
                on -> settings.setOnlineProviderEnabled(AppSettings.ONLINE_PROVIDER_SPOTIFY, on)));
        onlineBox.addView(section(R.string.settings_section_downloads));
        onlineBox.addView(toggle(R.string.advanced_downloads_title,
                R.string.advanced_downloads_desc, settings.isDownloadsEnabled(),
                settings::setDownloadsEnabled));
        onlineBox.setVisibility(settings.isOnlineSearchEnabled() ? View.VISIBLE : View.GONE);
        content.addView(onlineBox);
        addStorageSection();
    }

    /**
     * Música descargada: espacio usado › espacio disponible › pistas › carátulas › carpeta;
     * debajo, "Limpiar caché de metadatos".
     */
    private void addStorageSection() {
        content.addView(section(R.string.settings_section_storage));
        java.io.File dir = com.directozfy.data.DownloadHelper.getDownloadDir();
        int audioCount = 0;
        long audioBytes = 0;
        java.io.File[] files = dir.listFiles();
        if (files != null) {
            for (java.io.File f : files) {
                if (f.isFile() && f.getName().matches("(?i).+\\.(m4a|mp3|opus|ogg|webm|flac|wav|aac)$")) {
                    audioCount++;
                    audioBytes += f.length();
                }
            }
        }
        int coverCount = 0;
        java.io.File coverDir = com.directozfy.data.DownloadHelper.getCoverDir(this);
        java.io.File[] covers = coverDir == null ? null : coverDir.listFiles();
        if (covers != null) coverCount = covers.length;
        long free = -1;
        try {
            java.io.File base = dir.exists() ? dir : android.os.Environment.getExternalStorageDirectory();
            free = new android.os.StatFs(base.getAbsolutePath()).getAvailableBytes();
        } catch (Exception ignored) { }
        // Un solo elemento con todas las cifras, separadas por líneas finas.
        LinearLayout card = rowShell();
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(4), dp(14), dp(4));
        java.util.List<String[]> lines = new java.util.ArrayList<>();
        lines.add(new String[]{getString(R.string.storage_size),
                android.text.format.Formatter.formatShortFileSize(this, audioBytes)});
        if (free >= 0) {
            lines.add(new String[]{getString(R.string.storage_free),
                    android.text.format.Formatter.formatShortFileSize(this, free)});
        }
        lines.add(new String[]{getString(R.string.storage_files), String.valueOf(audioCount)});
        lines.add(new String[]{getString(R.string.storage_covers), String.valueOf(coverCount)});
        lines.add(new String[]{getString(R.string.storage_folder), "Music/directo-zfy"});
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                View sep = new View(this);
                sep.setBackgroundColor(0x33FFFFFF);
                card.addView(sep, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        Math.max(1, dp(1) / 2 + 1)));
            }
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setDuplicateParentStateEnabled(true);
            line.setPadding(0, dp(8), 0, dp(8));
            TextView l = new TextView(this);
            l.setText(lines.get(i)[0]);
            l.setTextSize(16);
            l.setTextColor(getColorStateList(R.color.item_text));
            l.setDuplicateParentStateEnabled(true);
            applyFont(l, false);
            line.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView v = new TextView(this);
            v.setText(lines.get(i)[1]);
            v.setTextSize(16);
            v.setTextColor(getColorStateList(R.color.value_text));
            v.setDuplicateParentStateEnabled(true);
            applyFont(v, false);
            line.addView(v);
            card.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        hinted(card, R.string.settings_section_storage, R.string.settings_hint_storage);
        content.addView(card);

        content.addView(clickRow(R.string.settings_clear_cache_title,
                R.string.settings_clear_cache_desc, v -> {
                    MetadataRepository.clearPersistentCache(this);
                    ThumbnailLoader.getInstance().clear();
                    MetadataCoordinator coordinator = new MetadataCoordinator(this);
                    coordinator.clearCache();
                    coordinator.resetAllCircuitBreakers();
                    coordinator.shutdown();
                    settings.markMetadataCacheCleared();
                    com.directozfy.ui.Notice.makeText(this, R.string.settings_cache_cleared, Toast.LENGTH_SHORT).show();
                }));
    }

    /** Etiquetas con ✓ en la opción actual (selectores de idioma, tamaño, proveedor). */
    private static java.util.List<String> checkedLabels(String[] labels, int checked) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < labels.length; i++) out.add((i == checked ? "✓  " : "     ") + labels[i]);
        return out;
    }

    private String providerLabel(String id) {
        if (AppSettings.ONLINE_PROVIDER_SPOTIFY.equals(id)) return "Spotify";
        return getString(R.string.provider_none);
    }

    // ---------------- Acerca de (modal) ----------------

    private void showAboutAsScreen() {
        showAbout();
    }

    private void showAbout() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(getColor(R.color.surface));
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(28), dp(18), dp(28), dp(12));
        box.addView(inner);

        // Pestañas: Información | Créditos (cambian al enfocarlas). El QR del repositorio va en
        // Información, a la derecha del logo (antes tenía su propia pestaña "Enlaces").
        LinearLayout tabs = new LinearLayout(this);
        Button tInfo = tab(R.string.about_tab_info);
        Button tCredits = tab(R.string.about_tab_credits);
        Button[] all = {tInfo, tCredits};
        for (int i = 0; i < all.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            if (i > 0) lp.leftMargin = dp(8);
            tabs.addView(all[i], lp);
        }
        for (Button b : all) b.setId(View.generateViewId());
        tCredits.setNextFocusRightId(tCredits.getId());
        inner.addView(tabs);

        // Mismo alto en las dos secciones, contenido centrado.
        FrameLayout page = new FrameLayout(this);
        inner.addView(page, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(272)));

        // Barra inferior estándar de los modales (como "Restablecer todo"): RESTABLECER TODO
        // (izquierda) ··· Cerrar (derecha). Al restablecer solo se llega desde Cerrar con la
        // flecha izquierda (bajar desde las pestañas va a Cerrar).
        // Borde que separa el contenido de los botones inferiores.
        View sep = new View(this);
        sep.setBackgroundColor(getColor(R.color.line));
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        sepLp.topMargin = dp(8);
        box.addView(sep, sepLp);
        LinearLayout bottom = com.directozfy.ui.Modals.bar(this);
        Button reset = barButton(R.string.reset_all_btn);
        bottom.addView(reset, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        bottom.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        Button close = barButton(R.string.about_close);
        bottom.addView(close, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        box.addView(bottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        close.setNextFocusLeftId(reset.getId());
        close.setNextFocusRightId(close.getId());
        close.setNextFocusDownId(close.getId());
        reset.setNextFocusRightId(close.getId());
        reset.setNextFocusLeftId(reset.getId());
        reset.setNextFocusDownId(reset.getId());
        reset.setOnClickListener(v -> com.directozfy.ui.Modals.confirm(this,
                getString(R.string.reset_all_title), getString(R.string.reset_all_warn),
                getString(R.string.reset_all_confirm), this::resetEverything));

        int[] current = {-1};
        java.util.function.IntConsumer show = idx -> {
            if (current[0] == idx) return;
            current[0] = idx;
            for (int i = 0; i < all.length; i++) all[i].setSelected(i == idx);
            close.setNextFocusUpId(all[idx].getId());
            reset.setNextFocusUpId(all[idx].getId());
            for (Button b : all) b.setNextFocusDownId(close.getId());
            page.removeAllViews();
            page.addView(idx == 0 ? aboutInfo() : aboutCredits());
        };
        for (int i = 0; i < all.length; i++) {
            final int idx = i;
            all[i].setOnFocusChangeListener((v, f) -> { if (f) show.accept(idx); });
            all[i].setOnClickListener(v -> show.accept(idx));
        }
        show.accept(0);
        // Créditos (más largos que la página): ▼ ▲ en su pestaña desplazan el texto; al llegar
        // al final, ▼ baja a Cerrar como en las otras pestañas.
        tCredits.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != android.view.KeyEvent.ACTION_DOWN || current[0] != 1) return false;
            if (code != android.view.KeyEvent.KEYCODE_DPAD_DOWN && code != android.view.KeyEvent.KEYCODE_DPAD_UP) return false;
            View c = page.getChildCount() > 0 ? page.getChildAt(0) : null;
            if (!(c instanceof ScrollView)) return false;
            int dir = code == android.view.KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
            if (!c.canScrollVertically(dir)) return false;
            ((ScrollView) c).smoothScrollBy(0, dir * dp(90));
            return true;
        });

        close.setOnClickListener(v -> finish());
        setContentView(box);
        if (getWindow() != null) {
            getWindow().setLayout(Math.min(dp(760),
                    Math.round(getResources().getDisplayMetrics().widthPixels * 0.92f)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        tInfo.requestFocus();
    }

    private View aboutInfo() {
        // A la izquierda logo, versión, licencia y aviso; a la derecha, a todo el alto, el QR
        // del repositorio.
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo_transparent);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        col.addView(logo, new LinearLayout.LayoutParams(dp(320), dp(80)));
        TextView version = text(R.string.settings_version_value, 16, R.color.text2, false);
        version.setText(getString(R.string.settings_version_value,
                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        version.setGravity(Gravity.CENTER);
        col.addView(version, margin(0, 12, 0, 0));
        TextView lic = text(R.string.about_license, 16, R.color.text, false);
        lic.setGravity(Gravity.CENTER);
        col.addView(lic, margin(0, 4, 0, 0));
        TextView disc = text(R.string.about_disclaimer, 14, R.color.text2, false);
        disc.setGravity(Gravity.CENTER);
        col.addView(disc, margin(0, 14, 0, 0));
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.leftMargin = dp(28);
        row.addView(qrCell(BuildConfig.REPO_URL, R.string.about_qr_repo,
                BuildConfig.REPO_URL.replaceFirst("^https://", ""), 140), qlp);
        return centered(row);
    }

    private View aboutCredits() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(8), 0, dp(8));
        col.addView(text(R.string.about_credits_title, 18, R.color.accent, true));
        col.addView(text(R.string.about_credits_body, 16, R.color.text2, false), margin(0, 8, 0, 0));
        // Fotos de la Portada dinámica: el reproductor no lleva texto encima, así que el crédito
        // de cada foto mostrada (autor · licencia · archivo) va aquí.
        col.addView(text(R.string.about_photos_title, 18, R.color.accent, true), margin(0, 16, 0, 0));
        java.util.List<com.directozfy.core.online.ArtistImages.Image> shown =
                com.directozfy.core.online.ArtistImages.shown();
        StringBuilder sb = new StringBuilder(getString(R.string.about_photos_body));
        if (shown.isEmpty()) {
            sb.append("\n\n").append(getString(R.string.about_photos_none));
        } else {
            sb.append("\n");
            for (com.directozfy.core.online.ArtistImages.Image img : shown) {
                sb.append("\n• ").append(img.author.isEmpty() ? "?" : img.author)
                        .append(" · ").append(img.license.isEmpty() ? "?" : img.license)
                        .append(" · ").append(img.file);
            }
        }
        TextView photos = text(R.string.about_photos_body, 14, R.color.text2, false);
        photos.setText(sb.toString());
        col.addView(photos, margin(0, 8, 0, 0));
        sv.addView(col);
        sv.setFillViewport(false);
        sv.setVerticalScrollBarEnabled(true);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        sv.setLayoutParams(lp);
        return sv;
    }

    /** La página ocupa el alto fijo del modal y su contenido queda centrado en vertical. */
    private View centered(View v) {
        v.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        return v;
    }

    /**
     * RESTABLECER TODO (como directo-tv): borra favoritos, playlists, historial, búsquedas,
     * cola guardada, cachés y configuración, y reinicia la app. La música descargada se queda.
     */
    private void resetEverything() {
        try {
            stopService(new android.content.Intent(this, com.directozfy.player.MusicService.class));
        } catch (Exception ignored) { }
        // Música y carátulas descargadas por la app: solo su carpeta (Music/directo-zfy) y covers/.
        // Nada fuera de ellas (la música propia del usuario no se toca).
        deleteAppDownloads();
        java.io.File prefsDir = new java.io.File(getApplicationInfo().dataDir, "shared_prefs");
        java.io.File[] files = prefsDir.listFiles();
        if (files != null) {
            for (java.io.File f : files) {
                String name = f.getName();
                if (!name.endsWith(".xml")) continue;
                getSharedPreferences(name.substring(0, name.length() - 4), MODE_PRIVATE).edit().clear().commit();
            }
        }
        try {
            MetadataRepository.clearPersistentCache(this);
            ThumbnailLoader.getInstance().clear();
            deleteTree(getCacheDir());
        } catch (Exception ignored) { }
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList());
        getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE).edit()
                .putBoolean(AppSettings.KEY_JUST_RESET, true).commit();
        android.content.Intent restart = android.content.Intent.makeRestartActivityTask(
                new android.content.ComponentName(this, com.directozfy.MainActivity.class));
        startActivity(restart);
        Runtime.getRuntime().exit(0);
    }

    private void deleteAppDownloads() {
        java.io.File dir = com.directozfy.data.DownloadHelper.getDownloadDir();
        java.io.File[] files = dir.listFiles();
        if (files != null) {
            for (java.io.File f : files) {
                if (!f.isFile()) continue;
                try {
                    // Quitar también su entrada de la biblioteca de Android.
                    getContentResolver().delete(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            android.provider.MediaStore.MediaColumns.DATA + "=?",
                            new String[]{f.getAbsolutePath()});
                } catch (Exception ignored) { }
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        java.io.File covers = com.directozfy.data.DownloadHelper.getCoverDir(this);
        if (covers != null) deleteTree(covers);
        java.io.File partial = getExternalFilesDir("partial");
        if (partial != null) deleteTree(partial);
    }

    private static void deleteTree(java.io.File f) {
        if (f == null || !f.exists()) return;
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) {
            if (k.isDirectory()) deleteTree(k);
            //noinspection ResultOfMethodCallIgnored
            k.delete();
        }
    }

    private View qrCell(String qrContent, @StringRes int captionRes, String url, int sizeDp) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(dp(6), 0, dp(6), 0);
        ImageView qr = new ImageView(this);
        qr.setImageBitmap(com.directozfy.ui.QrCodes.create(qrContent, dp(sizeDp)));
        qr.setContentDescription(url);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        cell.addView(qr, new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        TextView cap = text(captionRes, 12, R.color.text, false);
        cap.setGravity(Gravity.CENTER);
        cell.addView(cap, margin(0, 4, 0, 0));
        TextView u = new TextView(this);
        u.setText(url);
        u.setSingleLine(true);
        u.setTextSize(11);
        u.setGravity(Gravity.CENTER);
        u.setTextColor(getColor(R.color.text2));
        applyFont(u, false);
        cell.addView(u, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return cell;
    }

    // ---------------- Constructores de UI ----------------

    private interface Toggled { void onChange(boolean on); }

    private View toggle(@StringRes int titleRes, @StringRes int descRes, boolean checked, Toggled cb) {
        SwitchCompat sw = new SwitchCompat(this);
        sw.setChecked(checked);
        sw.setClickable(false);
        sw.setFocusable(false);
        LinearLayout row = rowShell();
        row.addView(titleOnly(getString(titleRes)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(sw);
        hinted(row, titleRes, descRes);
        row.setOnClickListener(v -> {
            sw.setChecked(!sw.isChecked());
            cb.onChange(sw.isChecked());
        });
        return row;
    }

    private View clickRow(@StringRes int titleRes, @StringRes int descRes, View.OnClickListener l) {
        LinearLayout row = rowShell();
        row.addView(titleOnly(getString(titleRes)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(l);
        hinted(row, titleRes, descRes);
        return row;
    }

    private View valueRow(@StringRes int titleRes, String value, View.OnClickListener l, TextView[] out) {
        LinearLayout row = rowShell();
        TextView t = text(titleRes, 18, R.color.text, false);
        t.setTextColor(getColorStateList(R.color.item_text));
        t.setDuplicateParentStateEnabled(true);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(16);
        v.setTextColor(getColorStateList(R.color.value_text));
        v.setDuplicateParentStateEnabled(true);
        applyFont(v, false);
        row.addView(v);
        out[0] = v;
        row.setOnClickListener(l);
        return row;
    }

    private LinearLayout rowShell() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.selector_card);
        row.setFocusable(true);
        row.setClickable(true);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setLayoutParams(margin(0, 0, 0, 8));
        return row;
    }

    private View titleOnly(String title) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(18);
        t.setTextColor(getColorStateList(R.color.item_text));
        t.setDuplicateParentStateEnabled(true);
        applyFont(t, false);
        return t;
    }

    private View titleDesc(String title, String desc) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setDuplicateParentStateEnabled(true);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(18);
        t.setTextColor(getColorStateList(R.color.item_text));
        t.setDuplicateParentStateEnabled(true);
        applyFont(t, false);
        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(14);
        d.setTextColor(getColorStateList(R.color.item_text2));
        d.setDuplicateParentStateEnabled(true);
        applyFont(d, false);
        col.addView(t);
        col.addView(d);
        return col;
    }

    private View section(@StringRes int res) {
        TextView t = text(res, 16, R.color.accent, true);
        t.setLayoutParams(margin(0, 12, 0, 8));
        return t;
    }

    private Button barButton(@StringRes int res) {
        Button b = button(res);
        b.setId(View.generateViewId());
        b.setGravity(Gravity.CENTER);
        b.setTextSize(15);
        b.setMinWidth(dp(110));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        return b;
    }

    private Button tab(@StringRes int res) {
        Button b = button(res);
        b.setGravity(Gravity.CENTER);
        return b;
    }

    private Button button(@StringRes int res) {
        Button b = new Button(new ContextThemeWrapper(this, R.style.Widget_Directo_Button), null, 0);
        b.setText(res);
        b.setFocusable(true);
        return b;
    }

    private TextView text(@StringRes int res, int sp, int colorRes, boolean bold) {
        TextView t = new TextView(this);
        t.setText(res);
        t.setTextSize(sp);
        t.setTextColor(getColor(colorRes));
        applyFont(t, bold);
        return t;
    }

    private void applyFont(TextView t, boolean bold) {
        Typeface f = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.open_sans_light);
        if (f != null) t.setTypeface(f, bold ? Typeface.BOLD : Typeface.NORMAL);
        else if (bold) t.setTypeface(null, Typeface.BOLD);
    }

    private LinearLayout.LayoutParams margin(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
