package pl.kejlo.zutnik;

import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.widget.Toolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * WebView-based USOS OAuth authorization screen.
 *
 * Loads the USOS authorization URL inside the app's WebView.
 * Intercepts the zutnik://oauth/callback redirect, performs the
 * access-token exchange, fetches user info and proceeds to HomeActivity.
 *
 * Start with:
 *   Intent i = new Intent(ctx, UsosLoginWebActivity.class);
 *   i.putExtra(EXTRA_AUTH_URL, authorizationUrl);
 *   startActivity(i);
 */
public class UsosLoginWebActivity extends PhoneAwareActivity {

    public static final String EXTRA_AUTH_URL = "usos_auth_url";

    private static final String TAG       = "UsosLoginWeb";
    private static final String PREFS_NAME = "zutnik_prefs";
    private static final int MENU_OPEN_EXTERNAL = 1001;
    private static final long WEBVIEW_STALL_TIMEOUT_MS = 15000L;

    private WebView     webView;
    private ProgressBar progressBar;
    private View        loadingOverlay;
    private TextView    loadingText;
    private String      authUrl;
    private boolean     fallbackDialogShown = false;
    private boolean     openedExternalBrowser = false;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler         handler  = new Handler(Looper.getMainLooper());
    private final Runnable webViewStallFallbackRunnable = () -> {
        if (isFinishing() || openedExternalBrowser || webView == null) {
            return;
        }
        int progress = webView.getProgress();
        if (progress < 100) {
            showExternalBrowserFallback(getString(R.string.login_usos_webview_timeout));
        }
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleManager.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeManager.applyTheme(this);
        ThemeManager.applySystemBars(this);

        authUrl = getIntent().getStringExtra(EXTRA_AUTH_URL);
        if (authUrl == null || authUrl.isEmpty()) {
            Toast.makeText(this, R.string.login_usos_missing_auth_url, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        try {
            setContentView(R.layout.activity_usos_login_web);
        } catch (RuntimeException e) {
            Log.e(TAG, "WebView layout inflation failed", e);
            openExternalBrowser();
            return;
        }
        ThemeManager.applySystemBars(this);
        ThemeManager.applyRootWindowInsets(findViewById(R.id.contentRoot));

        Toolbar toolbar = findViewById(R.id.toolbar);
        progressBar    = findViewById(R.id.progressBar);
        webView        = findViewById(R.id.webView);
        loadingOverlay = findViewById(R.id.loadingOverlay);
        loadingText    = findViewById(R.id.loadingText);

        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(R.string.login_usos_web_title);
        }

        try {
            setupWebView();
            webView.loadUrl(authUrl);
            handler.postDelayed(webViewStallFallbackRunnable, WEBVIEW_STALL_TIMEOUT_MS);
        } catch (RuntimeException e) {
            Log.e(TAG, "WebView startup failed", e);
            openExternalBrowser();
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings ws = webView.getSettings();
        ws.setUserAgentString(ZutnikNetwork.getBrowserUserAgent());
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                handler.removeCallbacks(webViewStallFallbackRunnable);
                handler.postDelayed(webViewStallFallbackRunnable, WEBVIEW_STALL_TIMEOUT_MS);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                handler.removeCallbacks(webViewStallFallbackRunnable);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url == null) {
                    return false;
                }
                return handleWebUri(Uri.parse(url));
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) return false;
                return handleWebUri(request.getUrl());
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && !request.isForMainFrame()) {
                    return;
                }
                String reason = getString(R.string.login_usos_webview_load_error);
                if (error != null && error.getDescription() != null) {
                    reason = error.getDescription().toString();
                }
                showExternalBrowserFallback(reason);
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                showExternalBrowserFallback(getString(R.string.login_usos_webview_crash));
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progressBar == null) return;
                if (newProgress >= 100) {
                    progressBar.setVisibility(View.GONE);
                } else {
                    progressBar.setVisibility(View.VISIBLE);
                    progressBar.setProgress(newProgress);
                }
            }
        });
    }

    private boolean handleWebUri(Uri uri) {
        if (uri == null) {
            return false;
        }

        if ("zutnik".equals(uri.getScheme())) {
            handler.removeCallbacks(webViewStallFallbackRunnable);
            handleOAuthCallback(uri);
            return true;
        }

        String scheme = uri.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            return false;
        }

        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
            return true;
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "No handler for WebView URI: " + uri, e);
            return true;
        }
    }

    private void showExternalBrowserFallback(String reason) {
        if (fallbackDialogShown || openedExternalBrowser || isFinishing()) {
            return;
        }
        fallbackDialogShown = true;
        handler.removeCallbacks(webViewStallFallbackRunnable);

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.login_usos_external_fallback_title)
                .setMessage(getString(
                        R.string.login_usos_external_fallback_message,
                        safeReason(reason)))
                .setPositiveButton(R.string.login_usos_open_external, (dialog, which) -> openExternalBrowser())
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> fallbackDialogShown = false)
                .show();
    }

    private String safeReason(String reason) {
        String safe = reason != null ? reason.trim() : "";
        return safe.isEmpty() ? getString(R.string.login_usos_webview_load_error) : safe;
    }

    private void openExternalBrowser() {
        if (authUrl == null || authUrl.isEmpty()) {
            Toast.makeText(this, R.string.login_usos_missing_auth_url, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        try {
            openedExternalBrowser = true;
            handler.removeCallbacks(webViewStallFallbackRunnable);
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(authUrl));
            browserIntent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(browserIntent);
            Toast.makeText(this, R.string.login_usos_external_started, Toast.LENGTH_SHORT).show();
            finish();
        } catch (ActivityNotFoundException e) {
            openedExternalBrowser = false;
            Toast.makeText(this, R.string.web_link_open_external_error, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuItem external = menu.add(0, MENU_OPEN_EXTERNAL, 0, R.string.login_usos_open_external);
        external.setIcon(R.drawable.ic_open_in_new);
        external.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        return true;
    }

    private void handleOAuthCallback(Uri callbackUri) {
        String oauthToken    = callbackUri.getQueryParameter("oauth_token");
        String oauthVerifier = callbackUri.getQueryParameter("oauth_verifier");

        if (oauthToken == null || oauthVerifier == null) {
            Toast.makeText(this, getString(
                            R.string.login_usos_error_auth,
                            getString(R.string.login_usos_reason_incomplete_params)),
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String requestTokenSecret = SecureLocalData.readString(
                this,
                prefs,
                UsosOAuthCallbackActivity.KEY_TEMP_RT_SECRET,
                null);

        if (requestTokenSecret == null) {
            Toast.makeText(this, getString(
                            R.string.login_usos_error_auth,
                            getString(R.string.login_usos_reason_missing_request_secret)),
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        // Hide WebView, show loading overlay
        webView.setVisibility(View.GONE);
        if (loadingOverlay != null) loadingOverlay.setVisibility(View.VISIBLE);
        if (loadingText != null) loadingText.setText(R.string.login_usos_exchanging_token);

        executor.execute(() -> {
            try {
                // Exchange verifier for access token
                UsosOAuth.AccessToken at = UsosOAuth.fetchAccessToken(
                        BuildConfig.USOS_CONSUMER_KEY,
                        BuildConfig.USOS_CONSUMER_SECRET,
                        oauthToken, requestTokenSecret, oauthVerifier);

                prefs.edit().remove(UsosOAuthCallbackActivity.KEY_TEMP_RT_SECRET).apply();

                handler.post(() -> {
                    if (loadingText != null) loadingText.setText(R.string.login_usos_fetching_user);
                });

                // Fetch user info with all needed fields in one request
                java.util.Map<String, String> userParams = new java.util.TreeMap<>();
                userParams.put("fields", "id|first_name|last_name|student_number|photo_urls|has_photo");
                JSONObject user = UsosApi.get("services/users/user", at.token, at.tokenSecret, userParams);
                Log.d(TAG, "USOS user response: " + user.toString());

                String userId = user.optString("id", "");
                if (userId.isEmpty()) {
                    throw new Exception(getString(R.string.login_usos_error_missing_user_id));
                }

                JSONObject firstObj = user.optJSONObject("first_name");
                JSONObject lastObj  = user.optJSONObject("last_name");
                String first = firstObj != null
                        ? firstObj.optString("pl", firstObj.optString("en", ""))
                        : user.optString("first_name", "");
                String last  = lastObj  != null
                        ? lastObj.optString("pl",  lastObj.optString("en",  ""))
                        : user.optString("last_name", "");
                String username = (first + " " + last).trim();

                String studentNumber = user.optString("student_number", null);
                if (studentNumber != null && studentNumber.isEmpty()) studentNumber = null;

                // Extract profile photo URL (100x100 is a good size for avatar)
                String photoUrl = null;
                JSONObject photoUrls = user.optJSONObject("photo_urls");
                if (photoUrls != null) {
                    photoUrl = photoUrls.optString("100x100", photoUrls.optString("50x50", null));
                }

                // Save session
                ZutnikSession session = ZutnikSession.getInstance(UsosLoginWebActivity.this);
                session.updateUsosUser(userId, username, at.token, at.tokenSecret, photoUrl, studentNumber);
                session.saveToPreferences(UsosLoginWebActivity.this);
                androidx.core.app.NotificationManagerCompat.from(this)
                        .cancel(BackgroundSyncWorker.NOTIF_ID_SESSION_EXPIRED);

                Log.d(TAG, "USOS login OK: " + username + " (" + userId + ")");

                String displayName = username.isEmpty()
                        ? getString(R.string.nav_header_default_username) : username;

                handler.post(() -> {
                    Toast.makeText(UsosLoginWebActivity.this,
                            getString(R.string.login_success, displayName),
                            Toast.LENGTH_LONG).show();

                    Intent i = new Intent(UsosLoginWebActivity.this, MainShellActivity.class);
                    i.putExtra(MainShellActivity.EXTRA_REQUEST_NOTIF_PERMISSION, false);
                    i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    startActivity(i);
                    finish();
                });

            } catch (Exception e) {
                Log.e(TAG, "Token exchange error", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                handler.post(() -> {
                    Toast.makeText(UsosLoginWebActivity.this,
                            getString(R.string.login_usos_error_auth, msg),
                            Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        });
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        if (item.getItemId() == MENU_OPEN_EXTERNAL) {
            openExternalBrowser();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(webViewStallFallbackRunnable);
        executor.shutdownNow();
        if (webView != null) {
            webView.destroy();
        }
    }
}
