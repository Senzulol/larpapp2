package com.larp.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "Overlay")
public class OverlayPlugin extends Plugin {

    private boolean notifOk() {
        return Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(getContext(),
                "android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
    }

    private void open(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(i);
    }

    @PluginMethod
    public void status(PluginCall call) {
        Context c = getContext();
        JSObject o = new JSObject();
        o.put("overlay", Settings.canDrawOverlays(c));
        o.put("notif", notifOk());
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        o.put("battery", pm.isIgnoringBatteryOptimizations(c.getPackageName()));
        JSObject on = new JSObject();
        for (String f : OverlayService.ALL) on.put(f, OverlayService.on.contains(f));
        o.put("on", on);
        call.resolve(o);
    }

    @PluginMethod
    public void requestOverlay(PluginCall call) {
        open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getContext().getPackageName())));
        call.resolve();
    }

    @PluginMethod
    public void requestNotif(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && !notifOk()) {
            getActivity().requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 77);
        }
        call.resolve();
    }

    @PluginMethod
    public void requestBattery(PluginCall call) {
        open(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getContext().getPackageName())));
        call.resolve();
    }

    @PluginMethod
    public void set(PluginCall call) {
        String f = call.getString("feat");
        boolean en = call.getBoolean("on", true);
        Context c = getContext();
        if (f == null) { call.reject("no feat"); return; }
        if (en && !Settings.canDrawOverlays(c)) { call.reject("no permission"); return; }
        if (en) OverlayService.on.add(f); else OverlayService.on.remove(f);
        ContextCompat.startForegroundService(c,
                new Intent(c, OverlayService.class).putExtra("feat", f).putExtra("on", en));
        call.resolve();
    }

    @PluginMethod
    public void scene(PluginCall call) {
        String list = call.getString("feats", "");
        Context c = getContext();
        if (!list.isEmpty() && !Settings.canDrawOverlays(c)) { call.reject("no permission"); return; }
        OverlayService.on.clear();
        for (String f : list.split(",")) if (!f.trim().isEmpty()) OverlayService.on.add(f.trim());
        ContextCompat.startForegroundService(c, new Intent(c, OverlayService.class).putExtra("feat", "all"));
        call.resolve();
    }

    @PluginMethod
    public void configure(PluginCall call) {
        JSObject d = call.getData();
        OverlayService.statCfg = d.optString("stats", OverlayService.statCfg);
        OverlayService.crossStyle = d.optInt("cross", OverlayService.crossStyle);
        OverlayService.edgeColor = d.optInt("edge", OverlayService.edgeColor);
        OverlayService.dimLevel = d.optInt("dim", OverlayService.dimLevel);
        OverlayService.dimTint = d.optInt("tint", OverlayService.dimTint);
        OverlayService.ambient = d.optInt("ambient", OverlayService.ambient);
        OverlayService.corners = d.optInt("corners", OverlayService.corners);
        OverlayService.timerMin = d.optInt("timer", OverlayService.timerMin);
        OverlayService.clock24 = d.optInt("clock24", OverlayService.clock24 ? 1 : 0) != 0;
        OverlayService.hudPos = d.optInt("hudPos", OverlayService.hudPos);
        OverlayService.hudSize = d.optInt("hudSize", OverlayService.hudSize);
        OverlayService.hudOp = d.optInt("hudOp", OverlayService.hudOp);
        OverlayService.bubble = d.optInt("bubble", OverlayService.bubble);
        OverlayService.glowLvl = d.optInt("glow", OverlayService.glowLvl);
        String a = d.optString("accent", "");
        if (a.startsWith("#")) {
            try { OverlayService.accent = Color.parseColor(a); } catch (Exception e) { }
        }
        Context c = getContext();
        if (!OverlayService.on.isEmpty()) {
            c.startService(new Intent(c, OverlayService.class).putExtra("feat", "cfg"));
        }
        call.resolve();
    }
}
