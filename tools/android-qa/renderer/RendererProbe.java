package cn.roadmeter.preview.renderer;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.webkit.WebViewRenderProcess;
import cn.roadmeter.Engine;
import cn.roadmeter.Live;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class RendererProbe extends Instrumentation {
    private static final String TARGET = "cn.roadmeter.preview";
    private static final String ACTIVITY = "cn.roadmeter.MainActivity";
    private static final String TAG = "TafengRendererQA";
    private int holdSec = 180;
    private Activity activity;
    private Live live;
    private Long ride;
    private long lastSec, lastLog, stableSince;
    private int emitted, detached;
    private WeakReference<WebView> retired = new WeakReference<>(null);
    private WebViewRenderProcess previous;
    private WebView candidate;
    private String failure;
    private boolean recovered;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        if (args != null) {
            try { holdSec = Math.min(900, Math.max(30, Integer.parseInt(args.getString("holdSec", "180")))); }
            catch (NumberFormatException ignored) {}
        }
        start();
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private String stats() {
        if (live == null) return "";
        return String.format(Locale.ROOT, " state=%s ride=%s elapsed=%d distanceM=%.1f",
            live.getState(), live.getRideId(), live.getElapsedSec(), live.getDistanceM());
    }

    private void event(String name) {
        String message = "ms=" + SystemClock.elapsedRealtime() + " pid=" + Process.myPid() + " " + name + stats();
        Log.i(TAG, message);
        Bundle b = new Bundle();
        b.putString("stream", "\n" + message + "\n");
        sendStatus(1, b);
    }

    private void collect(View v, List<WebView> found) {
        if (v instanceof WebView) found.add((WebView)v);
        else if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)v;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), found);
        }
    }

    // Runs strictly on the Activity's UI thread. No WebView outside this window is queried.
    private WebView visibleMap() {
        if (!activity.hasWindowFocus()) return null;
        View root = activity.getWindow().getDecorView();
        List<WebView> found = new ArrayList<>();
        collect(root, found);
        if (found.size() != 1) return null;
        WebView v = found.get(0);
        Rect visible = new Rect();
        if (!"cn.roadmeter.RideMapView".equals(v.getClass().getName())
            || !TARGET.equals(v.getContext().getPackageName())
            || !v.isAttachedToWindow() || v.getWindowToken() != root.getWindowToken()
            || !v.isShown() || !v.getGlobalVisibleRect(visible)
            || visible.width() < root.getWidth() * .7 || visible.height() < root.getHeight() * .5
            || v.getProgress() != 100 || v.getUrl() == null) return null;
        Uri url = Uri.parse(v.getUrl());
        return "https".equals(url.getScheme()) && "appassets.androidplatform.net".equals(url.getAuthority())
            && "/map/index.html".equals(url.getPath()) && "live".equals(url.getQueryParameter("mode"))
            && "native".equals(url.getQueryParameter("layerPicker")) ? v : null;
    }

    private void inspect() {
        check(!activity.isFinishing() && !activity.isDestroyed(), "Test Activity no longer active");
        live = Engine.Companion.get(activity).getLive();
        if (ride != null) {
            check(ride.equals(live.getRideId()), "Ride changed");
            check(live.getElapsedSec() >= lastSec, "Elapsed time regressed");
            check(live.getRecordingError() == null, "Recording failed");
            lastSec = live.getElapsedSec();
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastLog >= 10000) {
            lastLog = now;
            event(emitted == 0 ? "WAIT_MAP" : emitted == 1 ? "WAIT_REBUILD" : "WAIT_RETRY");
        }
        if (detached < emitted) {
            WebView old = retired.get();
            if (old != null && old.isAttachedToWindow()) return;
            detached = emitted;
            event("DETACHED_" + detached);
        }
        boolean active = "recording".equals(live.getState()) || "autoPaused".equals(live.getState());
        WebView current = active && live.getRideId() != null ? visibleMap() : null;
        if (current == null || current == retired.get()) {
            candidate = null;
            return;
        }
        WebViewRenderProcess process = current.getWebViewRenderProcess();
        if (process == null || process == previous) {
            candidate = null;
            return;
        }
        if (current != candidate) {
            candidate = current;
            stableSince = now;
            event((emitted == 0 ? "MAP_READY" : "FRESH_MAP_" + emitted)
                + " view=" + System.identityHashCode(current) + " renderer=" + System.identityHashCode(process));
            return;
        }
        if (now - stableSince < (emitted == 2 ? 2000 : 5000)) return;
        if (emitted == 2) {
            recovered = true;
            event("RELOADED");
            return;
        }
        check(emitted < 2 && detached == emitted && !recovered, "Termination budget exceeded");
        if (ride == null) {
            ride = live.getRideId();
            lastSec = live.getElapsedSec();
        }
        boolean ok = process.terminate();
        emitted++;
        event("TERMINATED_" + emitted + " accepted=" + ok + " view=" + System.identityHashCode(current)
            + " renderer=" + System.identityHashCode(process));
        check(ok, "WebView rejected termination");
        previous = process;
        retired = new WeakReference<>(current);
        candidate = null;
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        boolean pass = false;
        try {
            check(Build.VERSION.SDK_INT >= 29, "Requires API 29+");
            check((TARGET + ".renderer").equals(getContext().getPackageName()), "Unexpected test package");
            check(TARGET.equals(getTargetContext().getPackageName()) && TARGET.equals(Application.getProcessName())
                && (getTargetContext().getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0,
                "Requires debuggable preview in default process");
            Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(TARGET, ACTIVITY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = startActivitySync(intent);
            check(activity != null && TARGET.equals(activity.getPackageName())
                && ACTIVITY.equals(activity.getClass().getName()), "Unexpected launch Activity");
            event("ACTIVITY_READY");
            long deadline = SystemClock.elapsedRealtime() + 180000;
            int phase = 0;
            while (!recovered && failure == null && SystemClock.elapsedRealtime() < deadline) {
                runOnMainSync(() -> {
                    try { inspect(); }
                    catch (Throwable err) { failure = err.toString(); }
                });
                if (emitted != phase) {
                    phase = emitted;
                    deadline = SystemClock.elapsedRealtime() + 120000;
                }
                SystemClock.sleep(250);
            }
            check(failure == null, failure);
            check(recovered && emitted == 2 && detached == 2, "Timed out waiting for live map");
            pass = true;
        } catch (Throwable err) {
            event("FAIL " + err);
            result.putString("failure", err.toString());
        }
        if (activity != null) {
            event("SAVE_WINDOW seconds=" + holdSec);
            long end = SystemClock.elapsedRealtime() + holdSec * 1000L;
            while (SystemClock.elapsedRealtime() < end) {
                SystemClock.sleep(1000);
                runOnMainSync(() -> live = Engine.Companion.get(activity).getLive());
                if (ride != null && "idle".equals(live.getState())) {
                    event("RIDE_IDLE");
                    SystemClock.sleep(10000);
                    break;
                }
            }
        }
        result.putString("stream", "\n" + (pass ? "PASS" : "FAIL") + " emitted=" + emitted
            + " detached=" + detached + " reloaded=" + recovered + stats() + "\n");
        finish(pass ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
}
