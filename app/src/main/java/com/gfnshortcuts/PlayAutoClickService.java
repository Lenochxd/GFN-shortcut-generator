package com.gfnshortcuts;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * When a shortcut is launched with auto-play enabled, this service waits for the
 * GeForce NOW "PLAY" button and clicks it, then disarms itself.
 */
public class PlayAutoClickService extends AccessibilityService {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean clicking = false;
    private int attempts = 0;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !"com.nvidia.geforcenow".equals(pkg.toString())) return;
        if (clicking) return;
        if (GameStore.armedUuid(this) == null) return;
        GameStore.log(this, "event pkg=" + pkg);

        handler.removeCallbacks(clickRunnable);
        handler.postDelayed(clickRunnable, 900);
    }

    private final Runnable clickRunnable = new Runnable() {
        @Override public void run() {
            tryClickPlay();
        }
    };

    private void tryClickPlay() {
        if (GameStore.armedUuid(this) == null) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        AccessibilityNodeInfo play = findPlay(root);
        if (play == null) {
            GameStore.log(this, "no PLAY node yet (attempt " + (++attempts) + ")");
            // retry while still armed
            handler.postDelayed(clickRunnable, 700);
            return;
        }

        GameStore.log(this, "PLAY node: clickable=" + play.isClickable()
                + " class=" + play.getClassName());

        // Walk up to a clickable ancestor if the text node itself isn't clickable.
        AccessibilityNodeInfo target = play;
        while (target != null && !target.isClickable() && target.getParent() != null) {
            target = target.getParent();
        }
        if (target == null) target = play;
        GameStore.log(this, "click target: clickable=" + target.isClickable()
                + " class=" + target.getClassName());

        Rect r = new Rect();
        target.getBoundsInScreen(r);
        GameStore.log(this, "click bounds=" + r.toShortString());

        clicking = true;
        GameStore.disarm(this);

        boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        GameStore.log(this, "performAction ACTION_CLICK -> " + ok);

        // If the click action returned false, try a physical gesture as a fallback.
        if (!ok) {
            GameStore.log(this, "falling back to gesture");
            android.accessibilityservice.GestureDescription gesture =
                    new android.accessibilityservice.GestureDescription.Builder()
                            .addStroke(new android.accessibilityservice.GestureDescription.StrokeDescription(
                                    pointPath(r.exactCenterX(), r.exactCenterY()), 0, 150))
                            .build();
            dispatchGesture(gesture, null, null);
        }
        clicking = false;
    }

    private android.graphics.Path pointPath(float x, float y) {
        android.graphics.Path p = new android.graphics.Path();
        p.moveTo(x, y);
        return p;
    }

    private AccessibilityNodeInfo findPlay(AccessibilityNodeInfo node) {
        if (node == null) return null;
        CharSequence text = node.getText();
        if (text != null && "play".equalsIgnoreCase(text.toString().trim())) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() > 0 && r.height() > 0) return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = findPlay(node.getChild(i));
            if (found != null) return found;
        }
        return null;
    }

    @Override
    public void onInterrupt() {
        clicking = false;
    }
}
