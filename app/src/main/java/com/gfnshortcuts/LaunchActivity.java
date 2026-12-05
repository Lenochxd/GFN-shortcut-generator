package com.gfnshortcuts;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

/**
 * Entry point for home-screen shortcuts. Reads the game UUID, forwards the deep
 * link to GeForce NOW, and (optionally) arms the accessibility auto-click.
 */
public class LaunchActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String uuid = getIntent().getStringExtra("uuid");
        String store = getIntent().getStringExtra("store");
        boolean autoPlay = GameStore.autoPlay(this);
        Log.i("GFNShortcuts", "LaunchActivity uuid=" + uuid + " autoPlay=" + autoPlay);
        GameStore.log(this, "Launch uuid=" + uuid + " autoPlay=" + autoPlay + " store=" + store);

        if (autoPlay && uuid != null) {
            GameStore.arm(this, uuid);
            Log.i("GFNShortcuts", "armed uuid=" + uuid);
            GameStore.log(this, "armed uuid=" + uuid);
        }

        if (uuid != null) {
            String uri = "nvidia://deeplink?game-id=" + uuid + "&action=view-game";
            if (store != null && !store.isEmpty()) {
                uri += "&store=" + Uri.encode(store);
            }
            Intent gfn = new Intent(Intent.ACTION_VIEW);
            gfn.setData(Uri.parse(uri));
            gfn.setComponent(new ComponentName("com.nvidia.geforcenow",
                    "com.nvidia.geforcenow.MallActivity"));
            gfn.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(gfn);
            } catch (Exception ignored) {
            }
        }

        finish();
    }
}
