package com.directozfy.spotify;

import com.directozfy.core.spotify.OAuthRelayServer;

import android.graphics.Bitmap;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.directozfy.R;
import com.directozfy.ui.Hud;


/**
 * Pantalla de arranque para TV: reconecta credenciales cifradas o inicia sesión
 * vía Spotify Connect (Zeroconf) / OAuth PKCE con código QR.
 */
public class LoginActivity extends AppCompatActivity {


    private SpotifySessionManager sessionManager;
    private TextView statusView;
    private ProgressBar progressBar;
    private LinearLayout loginOptionsContainer;
    private LinearLayout qrContainer;
    private ImageView qrImageView;
    private ImageView relayQrImageView;
    private TextView relayUrlView;
    private EditText oauthCodeInput;
    private Button retryStoredButton;
    private Button qrButton;
    private Button submitButton;
    private OAuthRelayServer relayServer;
    /** Hay un canje de código en curso: ignora envíos repetidos. */
    private boolean oauthInFlight;
    /** Mensaje previo (p. ej. fallo al reconectar) que se antepone al estado de Spotify Connect. */
    @Nullable
    private String connectPrefix;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        Hud.apply(this);
        super.onCreate(savedInstanceState);

        sessionManager = SpotifySessionManager.getInstance(this);
        if (sessionManager.isConnected()) {
            finish();
            return;
        }

        setContentView(buildContentView());

        if (sessionManager.hasStoredCredentials()) {
            attemptStoredLogin();
        } else {
            startZeroconfMode(null);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (sessionManager != null) sessionManager.removeStateListener(playbackListener);
        if (statusView != null) statusView.removeCallbacks(finishRunnable);
        if (relayServer != null) {
            relayServer.stop();
            relayServer = null;
        }
        if (sessionManager != null && !sessionManager.isConnected()) {
            sessionManager.stopZeroconf();
            sessionManager.cancelOAuth();
        }
    }

    /** {@code true} si la pantalla ya no está para recibir resultados (cerrada o cerrándose). */
    private boolean gone() {
        return isFinishing() || isDestroyed();
    }

    private void attemptStoredLogin() {
        String user = sessionManager.getSavedUsername();
        setLoading(true, !TextUtils.isEmpty(user)
                ? getString(R.string.login_connecting_saved_user, user)
                : getString(R.string.login_connecting_saved));
        loginOptionsContainer.setVisibility(View.VISIBLE);
        retryStoredButton.setVisibility(View.GONE);
        qrButton.setVisibility(View.GONE);

        sessionManager.connectWithStoredCredentials(new SpotifySessionManager.AuthCallback() {
            @Override
            public void onSuccess(@NonNull String username) {
                if (gone()) return;
                onConnected();
            }

            @Override
            public void onError(@NonNull String message) {
                if (gone()) return;
                retryStoredButton.setVisibility(View.VISIBLE);
                qrButton.setVisibility(View.VISIBLE);
                startZeroconfMode(getString(R.string.login_reconnect_failed, message));
            }
        });
    }

    private void startZeroconfMode(@Nullable String prefixMessage) {
        loginOptionsContainer.setVisibility(View.VISIBLE);
        qrButton.setVisibility(View.VISIBLE);
        connectPrefix = prefixMessage;
        setLoading(false, withPrefix(getString(R.string.login_connect_starting)));
        sessionManager.startZeroconfLogin(new SpotifySessionManager.ConnectCallback() {
            @Override
            public void onAdvertised() {
                if (gone() || oauthInFlight) return;
                setLoading(false, withPrefix(getString(R.string.login_connect_ready,
                        SpotifySessionManager.DEVICE_NAME)));
            }

            @Override
            public void onSuccess(@NonNull String username) {
                if (gone()) return;
                onConnected();
            }

            @Override
            public void onError(@NonNull String message) {
                if (gone() || oauthInFlight) return;
                setLoading(false, withPrefix(getString(R.string.login_connect_unavailable, message)));
            }
        });
    }

    @NonNull
    private String withPrefix(@NonNull String message) {
        return connectPrefix != null ? connectPrefix + "\n" + message : message;
    }

    private void toggleQrOAuth() {
        if (qrContainer.getVisibility() == View.VISIBLE) {
            qrContainer.setVisibility(View.GONE);
            if (relayServer != null) {
                relayServer.stop();
            }
            sessionManager.cancelOAuth();
            return;
        }
        refreshQrCodes();
        qrContainer.setVisibility(View.VISIBLE);
    }

    /** Genera un flujo OAuth nuevo (QR izquierdo) y una ruta de relay nueva (QR derecho). */
    private void refreshQrCodes() {
        String url = sessionManager.prepareOAuthUrl();
        Bitmap qr = com.directozfy.ui.QrCodes.create(url, dp(190));
        if (qr != null) {
            qrImageView.setImageBitmap(qr);
        }
        oauthCodeInput.setText("");
        startRelayServer();
    }

    private void startRelayServer() {
        if (relayServer == null) {
            relayServer = new OAuthRelayServer(code -> runOnUiThread(() -> {
                if (gone()) return;
                oauthCodeInput.setText(code);
                submitOAuthCodeValue(code);
            }), relayTexts());
        }
        String relayUrl = relayServer.start();
        if (relayUrl != null) {
            Bitmap relayQr = com.directozfy.ui.QrCodes.create(relayUrl, dp(190));
            if (relayQr != null) {
                relayQrImageView.setImageBitmap(relayQr);
            }
            relayQrImageView.setVisibility(View.VISIBLE);
            relayUrlView.setText(getString(R.string.login_qr_step2_url, relayUrl));
        } else {
            relayQrImageView.setVisibility(View.GONE);
            relayUrlView.setText(R.string.login_qr_step2_no_ip);
        }
    }

    @NonNull
    private OAuthRelayServer.Texts relayTexts() {
        return new OAuthRelayServer.Texts(
                getString(R.string.relay_form_title),
                getString(R.string.relay_form_body),
                getString(R.string.relay_form_button),
                getString(R.string.relay_sent_title),
                getString(R.string.relay_sent_body),
                getString(R.string.relay_missing_title),
                getString(R.string.relay_missing_body),
                getString(R.string.relay_used_title),
                getString(R.string.relay_used_body),
                getResources().getConfiguration().getLocales().get(0).getLanguage());
    }

    private void submitOAuthCode() {
        String raw = oauthCodeInput.getText() != null ? oauthCodeInput.getText().toString().trim() : "";
        submitOAuthCodeValue(raw);
    }

    private void submitOAuthCodeValue(@NonNull String raw) {
        if (oauthInFlight) {
            return; // ya hay un canje en curso (p. ej. doble envío desde el móvil)
        }
        if (raw.isEmpty()) {
            statusView.setText(R.string.login_code_empty);
            return;
        }
        oauthInFlight = true;
        submitButton.setEnabled(false);
        setLoading(true, getString(R.string.login_validating));
        sessionManager.completeOAuthWithInput(raw, new SpotifySessionManager.OAuthCallback() {
            @Override
            public void onSuccess(@NonNull String username) {
                oauthInFlight = false;
                if (gone()) return;
                onConnected();
            }

            @Override
            public void onError(@NonNull String reason, @NonNull String detail, boolean needsNewQr) {
                oauthInFlight = false;
                if (gone()) return;
                submitButton.setEnabled(true);
                String message = describeOAuthError(reason, detail);
                if (needsNewQr) {
                    refreshQrCodes();
                    message = message + "\n" + getString(R.string.login_new_qr);
                }
                setLoading(false, message);
            }
        });
    }

    @NonNull
    private String describeOAuthError(@NonNull String reason, @NonNull String detail) {
        switch (reason) {
            case "BAD_INPUT":
                return getString(R.string.login_error_bad_input);
            case "AUTH_DENIED":
                return getString(R.string.login_error_denied, detail);
            case "STATE_MISMATCH":
                return getString(R.string.login_error_state);
            case "ALREADY_USED":
                return getString(R.string.login_error_used);
            case "TOKEN_REJECTED":
                return getString(R.string.login_error_token, detail);
            case "NETWORK":
                return getString(R.string.login_error_network, detail);
            case "PREMIUM_REQUIRED":
                return getString(R.string.login_error_premium);
            case "SESSION":
            default:
                return getString(R.string.login_error_session, detail);
        }
    }

    private void setLoading(boolean loading, @NonNull String message) {
        progressBar.setVisibility(loading ? View.VISIBLE : View.GONE);
        statusView.setText(message);
    }

    /** Tiempo que queda a la vista el resultado de la comprobación antes de volver a Configuración. */
    private static final long RESULT_VISIBLE_MS = 8_000L;

    private final Runnable finishRunnable = this::finish;

    private final SpotifySessionManager.StateListener playbackListener = (state, username) -> showPlaybackCheck();

    /**
     * Conectado: se queda en pantalla mientras se comprueba si la cuenta puede reproducir, muestra
     * el resultado y vuelve a Configuración › Avanzado (desde donde se abre).
     */
    private void onConnected() {
        if (relayServer != null) {
            relayServer.stop();
            relayServer = null;
        }
        loginOptionsContainer.setVisibility(View.GONE);
        sessionManager.addStateListener(playbackListener);
        showPlaybackCheck();
    }

    private void showPlaybackCheck() {
        if (gone()) return;
        String user = sessionManager.getCurrentUsername();
        String name = user != null && !user.isEmpty() ? user : "Spotify";
        com.directozfy.core.spotify.SessionKeeper.Playback playback = sessionManager.getPlayback();
        switch (playback) {
            case CHECKING:
                setLoading(true, getString(R.string.login_checking_playback, name));
                return;
            case ALLOWED:
                setLoading(false, getString(R.string.login_playback_allowed, name));
                break;
            case FREE:
                setLoading(false, getString(R.string.login_playback_free, name));
                break;
            case BLOCKED:
                setLoading(false, getString(R.string.login_playback_blocked, name));
                break;
            default:
                setLoading(false, getString(R.string.login_playback_unknown, name));
                break;
        }
        sessionManager.removeStateListener(playbackListener);
        statusView.postDelayed(finishRunnable, RESULT_VISIBLE_MS);
    }

    private View buildContentView() {
        int bg = ContextCompat.getColor(this, R.color.bg);
        int surface = ContextCompat.getColor(this, R.color.surface);
        int accent = ContextCompat.getColor(this, R.color.accent);
        int text = ContextCompat.getColor(this, R.color.text);
        int text2 = ContextCompat.getColor(this, R.color.text2);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(48), dp(32), dp(48), dp(32));

        TextView title = new TextView(this);
        title.setText(R.string.login_title);
        title.setTextColor(accent);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(R.string.login_subtitle);
        subtitle.setTextColor(text);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, dp(6), 0, dp(20));
        root.addView(subtitle);

        progressBar = new ProgressBar(this);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar);

        statusView = new TextView(this);
        statusView.setTextColor(text2);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(0, dp(10), 0, dp(20));
        root.addView(statusView);

        loginOptionsContainer = new LinearLayout(this);
        loginOptionsContainer.setOrientation(LinearLayout.VERTICAL);
        loginOptionsContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        loginOptionsContainer.setVisibility(View.GONE);

        LinearLayout buttonRow = new LinearLayout(this);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);
        buttonRow.setGravity(Gravity.CENTER);

        retryStoredButton = makeButton(getString(R.string.login_retry));
        retryStoredButton.setVisibility(View.GONE);
        retryStoredButton.setOnClickListener(v -> attemptStoredLogin());
        buttonRow.addView(retryStoredButton, buttonParams());

        qrButton = makeButton(getString(R.string.login_use_qr));
        qrButton.setOnClickListener(v -> toggleQrOAuth());
        buttonRow.addView(qrButton, buttonParams());

        Button localOnlyBtn = makeButton(getString(R.string.login_local_only));
        localOnlyBtn.setOnClickListener(v -> finish());
        buttonRow.addView(localOnlyBtn, buttonParams());

        loginOptionsContainer.addView(buttonRow);

        qrContainer = new LinearLayout(this);
        qrContainer.setOrientation(LinearLayout.VERTICAL);
        qrContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        qrContainer.setBackgroundColor(surface);
        qrContainer.setPadding(dp(24), dp(20), dp(24), dp(20));
        qrContainer.setVisibility(View.GONE);

        LinearLayout.LayoutParams qrBoxParams = new LinearLayout.LayoutParams(
                dp(680), LinearLayout.LayoutParams.WRAP_CONTENT);
        qrBoxParams.topMargin = dp(20);

        TextView qrHint = new TextView(this);
        qrHint.setText(R.string.login_qr_hint);
        qrHint.setTextColor(text2);
        qrHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        qrHint.setGravity(Gravity.CENTER);
        qrContainer.addView(qrHint);

        LinearLayout qrColumns = new LinearLayout(this);
        qrColumns.setOrientation(LinearLayout.HORIZONTAL);
        qrColumns.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams colsParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        colsParams.topMargin = dp(12);
        colsParams.bottomMargin = dp(12);

        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setGravity(Gravity.CENTER_HORIZONTAL);
        leftCol.setPadding(dp(12), 0, dp(12), 0);
        TextView leftLabel = new TextView(this);
        leftLabel.setText(R.string.login_qr_step1);
        leftLabel.setTextColor(text);
        leftLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        leftLabel.setGravity(Gravity.CENTER);
        leftCol.addView(leftLabel);
        qrImageView = new ImageView(this);
        LinearLayout.LayoutParams imgParams = new LinearLayout.LayoutParams(dp(190), dp(190));
        imgParams.topMargin = dp(8);
        leftCol.addView(qrImageView, imgParams);
        qrColumns.addView(leftCol);

        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setGravity(Gravity.CENTER_HORIZONTAL);
        rightCol.setPadding(dp(12), 0, dp(12), 0);
        relayUrlView = new TextView(this);
        relayUrlView.setText(R.string.login_qr_step2);
        relayUrlView.setTextColor(text);
        relayUrlView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        relayUrlView.setGravity(Gravity.CENTER);
        rightCol.addView(relayUrlView);
        relayQrImageView = new ImageView(this);
        LinearLayout.LayoutParams relayImgParams = new LinearLayout.LayoutParams(dp(190), dp(190));
        relayImgParams.topMargin = dp(8);
        rightCol.addView(relayQrImageView, relayImgParams);
        qrColumns.addView(rightCol);

        qrContainer.addView(qrColumns, colsParams);

        oauthCodeInput = new EditText(this);
        oauthCodeInput.setHint(R.string.login_code_hint);
        oauthCodeInput.setTextColor(text);
        oauthCodeInput.setHintTextColor(text2);
        oauthCodeInput.setBackgroundResource(R.drawable.selector_field);
        oauthCodeInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        oauthCodeInput.setSingleLine(true);
        qrContainer.addView(oauthCodeInput, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        submitButton = makeButton(getString(R.string.login_code_submit));
        submitButton.setOnClickListener(v -> submitOAuthCode());
        LinearLayout.LayoutParams submitParams = buttonParams();
        submitParams.topMargin = dp(12);
        qrContainer.addView(submitButton, submitParams);

        loginOptionsContainer.addView(qrContainer, qrBoxParams);
        root.addView(loginOptionsContainer);

        scroll.addView(root);
        return scroll;
    }

    private Button makeButton(@NonNull String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(ContextCompat.getColorStateList(this, R.color.item_text));
        b.setBackgroundResource(R.drawable.selector_button_strong);
        b.setPadding(dp(18), dp(10), dp(18), dp(10));
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        return b;
    }

    private LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(8), dp(4), dp(8), dp(4));
        return p;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
