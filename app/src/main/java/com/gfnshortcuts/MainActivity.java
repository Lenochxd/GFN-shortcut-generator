package com.gfnshortcuts;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class MainActivity extends Activity {

    private ListView list;
    private EditText search;
    private Switch autoPlay;
    private Button signIn;
    private TextView status;

    private final List<Game> allGames = new ArrayList<>();
    private final List<Game> filtered = new ArrayList<>();
    private GameAdapter adapter;

    private final Map<String, String> bundledCms = new HashMap<>();
    private final Map<String, String> bundledTitle = new HashMap<>();
    private final Map<String, String> bundledStore = new HashMap<>();

    private final Handler handler = new Handler(Looper.getMainLooper());

    private GfnApi.DeviceCode pendingAuth;
    private AlertDialog authDialog;
    private boolean pollActive = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        list = findViewById(R.id.list);
        search = findViewById(R.id.search);
        autoPlay = findViewById(R.id.auto_play);
        signIn = findViewById(R.id.sign_in);
        status = findViewById(R.id.status);

        adapter = new GameAdapter();
        list.setAdapter(adapter);

        autoPlay.setChecked(GameStore.autoPlay(this));
        autoPlay.setOnCheckedChangeListener((buttonView, isChecked) -> {
            GameStore.setAutoPlay(this, isChecked);
            if (isChecked && !isAccessibilityEnabled()) {
                Toast.makeText(this, "Enable the accessibility service to auto-play", Toast.LENGTH_LONG).show();
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });

        signIn.setOnClickListener(v -> {
            if (GameStore.idToken(this) != null) {
                Toast.makeText(this, "Already signed in", Toast.LENGTH_SHORT).show();
            } else {
                beginSignIn();
            }
        });

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { applyFilter(s.toString()); }
            @Override public void afterTextChanged(Editable s) {}
        });

        refreshStatus();
        loadBundledUuidMap();
        loadGames();
    }

    private void refreshStatus() {
        if (GameStore.idToken(this) != null) {
            status.setText("Signed in — full library");
        } else {
            status.setText("Signed out — shortcuts work for listed games; sign in for your full library");
        }
    }

    /** Reads the bundled public-game UUID map so shortcuts work without an account. */
    private void loadBundledUuidMap() {
        try {
            InputStream is = getAssets().open("uuid_map.json");
            byte[] buf = new byte[is.available()];
            is.read(buf);
            is.close();
            JSONObject root = new JSONObject(new String(buf, StandardCharsets.UTF_8));
            JSONObject c = root.getJSONObject("c");
            JSONObject t = root.getJSONObject("t");
            for (Iterator<String> it = c.keys(); it.hasNext(); ) {
                String k = it.next();
                bundledCms.put(k, c.getString(k));
            }
            for (Iterator<String> it = t.keys(); it.hasNext(); ) {
                String k = it.next();
                bundledTitle.put(k, t.getString(k));
            }
            JSONObject s = root.optJSONObject("s");
            if (s != null) {
                for (Iterator<String> it = s.keys(); it.hasNext(); ) {
                    String k = it.next();
                    bundledStore.put(k, s.getString(k));
                }
            }
        } catch (Exception e) {
            Log.w("GFNShortcuts", "bundled uuid map load failed: " + e);
        }
    }

    private void loadGames() {
        status.setText("Loading games…");
        new Thread(() -> {
            try {
                List<Game> games = GfnApi.fetchPublicList();
                for (Game g : games) {
                    String key = Long.toString(g.cmsId);
                    String uuid = bundledCms.get(key);
                    if (uuid == null) uuid = bundledTitle.get(g.title.trim().toLowerCase());
                    if (uuid != null) g.uuid = uuid;
                    g.storeCode = bundledStore.get(key);
                }
                runOnUiThread(() -> {
                    allGames.clear();
                    allGames.addAll(games);
                    applyFilter(search.getText().toString());
                    refreshStatus();
                    if (GameStore.idToken(MainActivity.this) != null) {
                        loadFullCatalog();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    status.setText("Could not load games: " + e.getMessage());
                });
            }
        }).start();
    }

    private void applyFilter(String q) {
        filtered.clear();
        String query = q == null ? "" : q.trim().toLowerCase();
        for (Game g : allGames) {
            if (query.isEmpty() || g.title.toLowerCase().contains(query)) {
                filtered.add(g);
            }
        }
        adapter.notifyDataSetChanged();
    }

    // ----- Sign-in (device authorization flow) -----

    private void beginSignIn() {
        status.setText("Starting sign-in…");
        new Thread(() -> {
            try {
                String deviceId = UUID.randomUUID().toString();
                GfnApi.DeviceCode dc = GfnApi.startAuth(deviceId);
                runOnUiThread(() -> showAuthDialog(dc));
            } catch (Exception e) {
                runOnUiThread(() -> {
                    status.setText("Sign-in failed: " + e.getMessage());
                });
            }
        }).start();
    }

    private void showAuthDialog(GfnApi.DeviceCode dc) {
        pendingAuth = dc;
        String msg = "1. Open the link below\n2. Enter code " + dc.userCode
                + "\n3. Sign in and approve\n\nThe app will continue automatically.";
        authDialog = new AlertDialog.Builder(this)
                .setTitle("Sign in to GeForce NOW")
                .setMessage(msg)
                .setPositiveButton("Open browser", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(dc.verificationUriComplete));
                    startActivity(i);
                })
                .setNegativeButton("Cancel", (d, w) -> {
                    pollActive = false;
                    pendingAuth = null;
                })
                .setOnCancelListener(d -> {
                    pollActive = false;
                    pendingAuth = null;
                })
                .create();
        authDialog.show();
        startPolling();
    }

    private void startPolling() {
        if (pollActive) return;
        pollActive = true;
        handler.post(pollRunnable);
    }

    private final Runnable pollRunnable = new Runnable() {
        @Override public void run() {
            if (!pollActive || pendingAuth == null) return;
            GfnApi.DeviceCode dc = pendingAuth;
            new Thread(() -> {
                GfnApi.Tokens tokens;
                try {
                    tokens = GfnApi.pollToken(dc.deviceCode);
                } catch (Exception e) {
                    if (e instanceof java.io.IOException) {
                        // Transient network/DNS problem: keep polling, don't abort.
                        if (pollActive && pendingAuth != null) {
                            handler.postDelayed(pollRunnable, dc.interval * 1000L);
                        }
                        return;
                    }
                    runOnUiThread(() -> {
                        pollActive = false;
                        pendingAuth = null;
                        if (authDialog != null) authDialog.dismiss();
                        status.setText("Sign-in failed: " + e.getMessage());
                    });
                    return;
                }
                if (tokens == null) {
                    // still pending; poll again after the interval
                    handler.postDelayed(pollRunnable, dc.interval * 1000L);
                } else {
                    GameStore.setIdToken(MainActivity.this, tokens.idToken);
                    runOnUiThread(() -> {
                        pollActive = false;
                        pendingAuth = null;
                        if (authDialog != null) authDialog.dismiss();
                        refreshStatus();
                        loadFullCatalog();
                    });
                }
            }).start();
        }
    };

    private void loadFullCatalog() {
        status.setText("Loading library…");
        new Thread(() -> {
            try {
                String idToken = GameStore.idToken(this);
                String vpcId = GfnApi.getVpcId(idToken);
                List<Game> catalog = GfnApi.fetchCatalog(idToken, vpcId);
                runOnUiThread(() -> {
                    allGames.clear();
                    allGames.addAll(catalog);
                    applyFilter(search.getText().toString());
                    refreshStatus();
                    Toast.makeText(this, "Loaded " + catalog.size() + " games", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    status.setText("Library load failed: " + e.getMessage());
                });
            }
        }).start();
    }

    // ----- Shortcut creation -----

    private void onGameClick(Game game) {
        String uuid = game.uuid;
        if (uuid == null) {
            new AlertDialog.Builder(this)
                    .setTitle(game.title)
                    .setMessage("This game isn't in the offline list, so a shortcut needs your GeForce NOW account to find it.")
                    .setPositiveButton("Sign in", (d, w) -> beginSignIn())
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(game.title)
                .setMessage("Create a home-screen shortcut that opens this game?"
                        + (GameStore.autoPlay(this) ? "\n\nAuto-play is ON — it will press Play for you." : ""))
                .setPositiveButton("Create", (d, w) -> createShortcut(game))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void createShortcut(Game game) {
        Intent launch = new Intent(this, LaunchActivity.class);
        launch.setAction(Intent.ACTION_VIEW);
        launch.putExtra("uuid", game.uuid);
        launch.putExtra("title", game.title);
        if (game.storeCode != null && !game.storeCode.isEmpty()) {
            launch.putExtra("store", game.storeCode);
        }

        String shortcutId = "game-" + game.uuid.replace("-", "") + "-" + game.cmsId;

        // Modern pinned shortcut (Cocoon supports CONFIRM_PIN_SHORTCUT).
        ShortcutManager sm = getSystemService(ShortcutManager.class);
        boolean pinned = false;
        GameStore.log(this, "createShortcut isRequestPinShortcutSupported="
                + (sm != null && sm.isRequestPinShortcutSupported()));
        if (sm != null && sm.isRequestPinShortcutSupported()) {
            ShortcutInfo si = new ShortcutInfo.Builder(this, shortcutId)
                    .setShortLabel(game.title)
                    .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
                    .setIntent(launch)
                    .build();
            try {
                boolean req = sm.requestPinShortcut(si, null);
                pinned = req;
                GameStore.log(this, "requestPinShortcut returned=" + req);
            } catch (Exception e) {
                GameStore.log(this, "requestPinShortcut threw=" + e);
            }
        }

        // Legacy broadcast fallback (some launchers, incl. Cocoon's INSTALL_SHORTCUT receiver).
        if (!pinned) {
            Intent add = new Intent("com.android.launcher.action.INSTALL_SHORTCUT");
            add.putExtra(Intent.EXTRA_SHORTCUT_NAME, game.title);
            add.putExtra(Intent.EXTRA_SHORTCUT_INTENT, launch);
            add.putExtra(Intent.EXTRA_SHORTCUT_ICON_RESOURCE,
                    Intent.ShortcutIconResource.fromContext(this, R.mipmap.ic_launcher));
            add.putExtra("duplicate", false);
            sendBroadcast(add);
            GameStore.log(this, "sent INSTALL_SHORTCUT broadcast");
        }

        Toast.makeText(this, pinned ? "Shortcut created — confirm on screen" : "Shortcut added",
                Toast.LENGTH_SHORT).show();
    }

    // ----- Helpers -----

    private boolean isAccessibilityEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) return false;
        String comp = PlayAutoClickService.class.getName();
        for (String s : enabled.split(":")) {
            if (s != null && s.contains(comp)) return true;
        }
        return false;
    }

    private class GameAdapter extends BaseAdapter {
        @Override public int getCount() { return filtered.size(); }
        @Override public Object getItem(int position) { return filtered.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.item_game, parent, false);
            }
            Game g = filtered.get(position);
            TextView tv = v.findViewById(R.id.game_title);
            tv.setText(g.label());
            v.setOnClickListener(x -> onGameClick(g));
            return v;
        }
    }
}
