package com.example.proxyclient.service;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.view.MotionEvent;
import androidx.lifecycle.Observer;
import com.example.proxyclient.R;
import com.example.proxyclient.data.SettingsRepository;

/** Main-thread only. The overlay can outlive a tunnel while the app process stays alive. */
public final class OutsideStop {
    private static OutsideStop current;
    private static int visibleActivities;
    private static String pendingResumeToken;
    private static String pendingResumeProfile;
    private static long pendingResumeDeadline;

    /** UI thread only. Public launcher extras never supply a profile or port. */
    public static String consumeResumeToken(String token) {
        if (token == null || !token.equals(pendingResumeToken)) return null;
        String profile = android.os.SystemClock.elapsedRealtime() <= pendingResumeDeadline
                ? pendingResumeProfile : null;
        pendingResumeToken = null;
        pendingResumeProfile = null;
        return profile;
    }
    public static void activityVisibility(int delta) {
        visibleActivities = Math.max(0, visibleActivities + delta);
        if (current != null) current.refresh();
    }

    private final Context context;
    private final WindowManager windows;
    private final SharedPreferences prefs;
    private final ConnectionController controller = ConnectionController.get();
    private ImageButton button;
    private final Observer<ConnectionSnapshot> observer = ignored -> refresh();
    OutsideStop(Context service) {
        context = service.getApplicationContext();
        windows = context.getSystemService(WindowManager.class);
        prefs = context.getSharedPreferences(SettingsRepository.PREFS, Context.MODE_PRIVATE);
        if (current != null) current.close();
        current = this;
        controller.getSnapshot().observeForever(observer);
    }
    static OutsideStop obtain(Context context) {
        return current == null ? new OutsideStop(context) : current;
    }
    void remember(com.example.proxyclient.ui.ProfileDraft profile) {
        boolean eligible = profile.name != null && profile.name.trim().toLowerCase(java.util.Locale.ROOT).startsWith("dataimpulse");
        prefs.edit().putString("outside_last_profile", profile.id)
                .putBoolean("outside_can_rotate", eligible)
                .putInt("outside_last_port", profile.getPortOrDefault())
                .remove("outside_next_port").remove("outside_saved_rotation_id").remove("outside_saved_rotation_port").apply();
    }
    private int dp(int value) { return Math.round(context.getResources().getDisplayMetrics().density * value); }
    private void refresh() {
        if (current != this || visibleActivities > 0 || prefs.getString("outside_last_profile", "").isEmpty()
                || !prefs.getBoolean("outside_stop", false) || !Settings.canDrawOverlays(context)) {
            hide(); return;
        }
        if (windows == null) return;
        if (button != null) { style(button); return; }
        ImageButton b = new ImageButton(context);
        b.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        b.setFilterTouchesWhenObscured(true);
        style(b);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(dp(40),dp(40),
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.alpha = .70f;
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        android.graphics.Rect display = bounds();
        lp.x = clamp(prefs.getInt("outside_x", display.width() - dp(48)), display.width());
        lp.y = clamp(prefs.getInt("outside_y", display.height()/2), display.height());
        b.setOnClickListener(v -> {
            ConnectionState state = controller.getCurrentSnapshot().state;
            if (state.canDisconnect()) controller.requestDisconnect(context);
            else if (!state.isActive()) {
                openLast();
            }
        });
        b.setOnLongClickListener(v -> { dismiss(); return true; });
        Runnable idleTap = () -> { if (button == b && !controller.getCurrentSnapshot().state.isActive()) b.performClick(); };
        b.setOnTouchListener(new android.view.View.OnTouchListener() {
            float x,y; int startX,startY; long down, lastIdleUp; boolean drag, doubleTap;
            @Override public boolean onTouch(android.view.View v, MotionEvent e) {
                switch(e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        doubleTap = lastIdleUp != 0 && e.getEventTime()-lastIdleUp <= android.view.ViewConfiguration.getDoubleTapTimeout();
                        b.removeCallbacks(idleTap);lastIdleUp=0;
                        x=e.getRawX();y=e.getRawY();startX=lp.x;startY=lp.y;down=e.getEventTime();drag=false;return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx=e.getRawX()-x,dy=e.getRawY()-y;
                        if (!drag && Math.hypot(dx,dy)>android.view.ViewConfiguration.get(context).getScaledTouchSlop()) drag=true;
                        if (drag && button==b) {
                            android.graphics.Rect area=bounds();
                            lp.x=clamp(startX+Math.round(dx),area.width());
                            lp.y=clamp(startY+Math.round(dy),area.height());
                            windows.updateViewLayout(b,lp);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (drag) prefs.edit().putInt("outside_x",lp.x).putInt("outside_y",lp.y).apply();
                        else if(e.getEventTime()-down>=android.view.ViewConfiguration.getLongPressTimeout()) b.performLongClick();
                        else if(controller.getCurrentSnapshot().state.isActive()) b.performClick();
                        else if(doubleTap) stagePort(b);
                        else {
                            lastIdleUp=e.getEventTime();
                            b.postDelayed(idleTap,android.view.ViewConfiguration.getDoubleTapTimeout());
                        }
                        return true;
                    default: return true;
                }
            }
        });
        try { windows.addView(b, lp); button = b; }
        catch (SecurityException | WindowManager.BadTokenException | android.view.WindowManager.InvalidDisplayException ex) {
            android.util.Log.w("TorProxy", "Floating control unavailable");
        }
    }
    private boolean loadingLast;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    private void openLast() {
        if (savingPort || loadingLast || !controller.canStartConnect()) return;
        if (android.net.VpnService.prepare(context) != null) {
            openForPermission();
            return;
        }
        String id = prefs.getString("outside_last_profile", "");
        if (id.isEmpty() || button == null) return;
        ImageButton source = button;
        loadingLast = true;
        new com.example.proxyclient.data.ProfileRepository(
                com.example.proxyclient.data.AppDatabase.get(context).profileDao()).getById(id, entity -> {
            com.example.proxyclient.ui.ProfileDraft draft = null;
            try {
                if (entity != null) {
                    com.example.proxyclient.security.SecretStore secrets = new com.example.proxyclient.security.SecretStore(context);
                    draft = com.example.proxyclient.ui.ProfileDraft.fromEntity(entity, secrets.getUsername(id), secrets.getPassword(id));
                    draft.allowedApps = new com.example.proxyclient.util.SplitTunnelStore(context).getAllowedApps(id);

                }
            } catch (RuntimeException ignored) { draft = null; }
            com.example.proxyclient.ui.ProfileDraft ready = draft;
            main.post(() -> {
                loadingLast = false;
                if (button != source || !controller.canStartConnect()
                        || !id.equals(prefs.getString("outside_last_profile", ""))) return;
                if (ready == null) { tip(R.string.overlay_profile_unavailable); return; }
                if (android.net.VpnService.prepare(context) != null) { openForPermission(); return; }
                try {
                    controller.requestConnect(context, ready);
                } catch (RuntimeException denied) {
                    controller.updateState(ConnectionState.ERROR, ready.name, null, context.getString(R.string.overlay_start_unavailable));
                    tip(R.string.overlay_start_unavailable);
                }
            });
        });
    }

    private void tip(int message) {
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void openForPermission() {
        if (controller.getCurrentSnapshot().state.isActive()) return;
        pendingResumeToken = java.util.UUID.randomUUID().toString();
        pendingResumeProfile = prefs.getString("outside_last_profile", "");
        pendingResumeDeadline = android.os.SystemClock.elapsedRealtime() + 15_000L;
                android.content.Intent open = new android.content.Intent(context, com.example.proxyclient.ui.MainActivity.class)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        .putExtra("outside_resume_token", pendingResumeToken);
                context.startActivity(open);
    }

    private boolean savingPort;
    private void stagePort(ImageButton b) {
        if (savingPort || loadingLast || button != b || controller.getCurrentSnapshot().state.isActive()
                || !prefs.getBoolean("outside_can_rotate", false)) return;
        String id = prefs.getString("outside_last_profile", "");
        if (id.isEmpty()) return;
        savingPort = true;
        new com.example.proxyclient.data.ProfileRepository(
                com.example.proxyclient.data.AppDatabase.get(context).profileDao()).rotateSavedPort(id, port -> main.post(() -> {
            savingPort = false;
            if (port == 0) { tip(R.string.overlay_port_save_failed); return; }
            prefs.edit().remove("outside_next_port").putString("outside_saved_rotation_id", id)
                    .putInt("outside_saved_rotation_port", port).apply();
            if (button == b) {
                style(b);
                b.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            }
            android.widget.Toast.makeText(context, context.getString(R.string.overlay_port_number_ready, port),
                    android.widget.Toast.LENGTH_SHORT).show();
        }));
    }

    private android.graphics.Rect bounds() {
        if (Build.VERSION.SDK_INT >= 30) return windows.getCurrentWindowMetrics().getBounds();
        android.util.DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        return new android.graphics.Rect(0,0,metrics.widthPixels,metrics.heightPixels);
    }
    private int clamp(int value,int extent) { return Math.max(0,Math.min(value,extent-dp(48))); }
    private void style(ImageButton b) {
        ConnectionState state=controller.getCurrentSnapshot().state;
        boolean running=state.isActive();
        b.setImageResource(running?R.drawable.proxy_stop_square:R.drawable.ic_power_on);
        b.setColorFilter(0xffffffff);
        b.setEnabled(state!=ConnectionState.DISCONNECTING);
        boolean staged = !running && prefs.getInt("outside_saved_rotation_port", 0) != 0
                && prefs.getString("outside_last_profile", "").equals(prefs.getString("outside_saved_rotation_id", ""));
        b.setContentDescription(context.getString(running?R.string.overlay_stop:staged?R.string.overlay_port_ready:R.string.overlay_open_last));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24));bg.setColor(running?0xff96382f:staged?0xff9b5b08:0xff254c63);
        b.setBackground(bg);
    }
    private void dismiss() {
        prefs.edit().putBoolean("outside_stop",false).apply();
        hide();
    }
    private void hide() {
        if (button == null) return;
        try { windows.removeViewImmediate(button); } catch (IllegalArgumentException ignored) {}
        button = null;
    }
    void close() {
        controller.getSnapshot().removeObserver(observer);
        hide();
        if (current == this) current = null;
    }
}
