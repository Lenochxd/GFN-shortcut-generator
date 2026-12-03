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

import java.util.ArrayList;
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
        loadGames();
    }

    private void refreshStatus() {
        if (GameStore.idToken(this) != null) {
            status.setText("Signed in");
        } else {
            status.setText("Not signed in — sign in to create shortcuts");
        }
    }

    private void loadGames() {
        status.setText("Loading games…");
        new Thread(() -> {
            try {
                List<Game> games = GfnApi.fetchPublicList();
                runOnUiThread(() -> {
                    allGames.clear();
                    allGames.addAll(games);
                    applyFilter(search.getText().toString());
                    refreshStatus();
                    if (GameStore.idToken(MainActivity.this) != null) {
                        resolveUuids();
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
                        resolveUuids();
                    });
                }
            }).start();
        }
    };

    private void resolveUuids() {
        status.setText("Resolving game IDs…");
        new Thread(() -> {
            try {
                List<Long> ids = new ArrayList<>();
                for (Game g : allGames) ids.add(g.cmsId);
                Map<Long, String> map = GfnApi.resolveUuids(GameStore.idToken(this), ids);
                for (Game g : allGames) {
                    String u = map.get(g.cmsId);
                    if (u != null) {
                        g.uuid = u;
                        GameStore.setUuid(this, g.cmsId, u);
                    }
                }
                runOnUiThread(() -> {
                    refreshStatus();
                    Toast.makeText(this, "Game IDs ready", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    status.setText("ID lookup failed: " + e.getMessage());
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
                    .setMessage("You need to sign in before creating shortcuts.")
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

        // Modern pinned shortcut (Cocoon supports CONFIRM_PIN_SHORTCUT).
        ShortcutManager sm = getSystemService(ShortcutManager.class);
        boolean pinned = false;
        GameStore.log(this, "createShortcut isRequestPinShortcutSupported="
                + (sm != null && sm.isRequestPinShortcutSupported()));
        if (sm != null && sm.isRequestPinShortcutSupported()) {
            ShortcutInfo si = new ShortcutInfo.Builder(this, "game-" + game.cmsId)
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
