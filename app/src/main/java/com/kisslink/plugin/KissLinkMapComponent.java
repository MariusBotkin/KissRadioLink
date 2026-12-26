package com.kisslink.plugin;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import com.atakmap.android.dropdown.DropDownMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapView;
import com.kisslink.plugin.atak.Bridge;
import com.kisslink.plugin.atak.Panel;

/** Point d'entree : relie le pont radio, le panneau et l'envoi periodique de la position. */
public class KissLinkMapComponent extends DropDownMapComponent {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Bridge bridge;
    private long lastPosition;

    private final Runnable beacon = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            if (bridge.prefs.sendPosition()
                    && now - lastPosition >= bridge.prefs.intervalSeconds() * 1000L) {
                lastPosition = now;
                bridge.sendPosition(false);
            }
            bridge.tick();
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    public void onCreate(Context context, Intent intent, MapView view) {
        super.onCreate(context, intent, view);
        bridge = new Bridge(view);
        AtakBroadcast.DocumentedIntentFilter f = new AtakBroadcast.DocumentedIntentFilter();
        f.addAction(Panel.SHOW);
        registerDropDownReceiver(new Panel(view, context, bridge), f);
        handler.postDelayed(beacon, 5000);
    }

    @Override
    protected void onDestroyImpl(Context context, MapView view) {
        handler.removeCallbacks(beacon);
        if (bridge != null) {
            bridge.dispose();
        }
        super.onDestroyImpl(context, view);
    }
}
