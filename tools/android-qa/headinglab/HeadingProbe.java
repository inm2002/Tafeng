package cn.roadmeter.preview.headinglab;

import android.app.Activity;
import android.app.AppOpsManager;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.location.Location;
import android.location.LocationManager;
import android.location.provider.ProviderProperties;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Self-instrumentation only. The app under observation is a separate process and receives normal GPS callbacks. */
public final class HeadingProbe extends Instrumentation {
    private static final String PACKAGE = "cn.roadmeter.preview.headinglab";
    private static final String TAG = "TafengHeading";
    private static final String GPS = LocationManager.GPS_PROVIDER;
    private static final String HEADER = "sec,lat,lon,kph,bearing,alt,hacc,vacc,sacc,bacc,sent";
    private static final long SLOT_NS = 500_000_000L;
    private Bundle arguments;
    private final Bundle result = new Bundle();
    private LocationManager manager;
    private File marker, stop;
    private boolean installed, removed, cancelled;
    private int planned, sent, held, withheld, lateDrops, errors, slow;
    private long maxLateNs, maxCallNs;

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private static final class Row {
        final double lat, lon, alt;
        final float mps, bearing, hacc, vacc, sacc, bacc;
        final boolean send;
        Row(String line, int i) {
            String[] p = line.split(",", -1);
            require(p.length == 11, "Expected 11 fields at CSV line " + (i+2));
            require(Double.parseDouble(p[0]) == i * 0.5, "Expected sec=" + i * 0.5 + " at line " + (i+2));
            lat = Double.parseDouble(p[1]);
            lon = Double.parseDouble(p[2]);
            mps = (float) (Double.parseDouble(p[3])/3.6);
            bearing = Float.parseFloat(p[4]);
            alt = Double.parseDouble(p[5]);
            hacc = Float.parseFloat(p[6]);
            vacc = Float.parseFloat(p[7]);
            sacc = Float.parseFloat(p[8]);
            bacc = Float.parseFloat(p[9]);
            require(lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180 &&
                    mps >= 0 && mps <= 40 && bearing >= 0 && bearing < 360 && Double.isFinite(alt) &&
                    hacc > 0 && hacc <= 1000 && vacc > 0 && vacc <= 1000 &&
                    sacc >= 0 && sacc <= 100 && bacc >= 0 && bacc <= 180 &&
                    ("0".equals(p[10]) || "1".equals(p[10])), "Invalid values at line " + (i+2));
            send = "1".equals(p[10]);
        }
        Location location(boolean hold) {
            Location fix = new Location(GPS);
            fix.setLatitude(lat);
            fix.setLongitude(lon);
            fix.setAltitude(alt);
            fix.setSpeed(hold ? 0f : mps);
            fix.setBearing(bearing);
            fix.setAccuracy(hacc);
            fix.setVerticalAccuracyMeters(vacc);
            fix.setSpeedAccuracyMetersPerSecond(sacc);
            fix.setBearingAccuracyDegrees(bacc);
            return fix;
        }
    }

    private List<Row> read(File input) throws Exception {
        require(input.isFile() && input.length() <= 32L * 1024 * 1024, "Missing or oversized files/route.csv");
        ArrayList<Row> rows = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                new FileInputStream(input), StandardCharsets.UTF_8))) {
            String header = in.readLine();
            require(header != null && HEADER.equals(header.replace("\uFEFF", "")), "Expected " + HEADER);
            for (String line; (line = in.readLine()) != null;) {
                require(rows.size() < 172801, "Maximum 24 hours");
                rows.add(new Row(line, rows.size()));
            }
        }
        require(rows.size() >= 2, "Need at least two rows");
        return rows;
    }

    private int holdSlots(String key) {
        int seconds = Integer.parseInt(arguments.getString(key, "0"));
        require(seconds >= 0 && seconds <= 600, "Invalid " + key);
        return seconds*2;
    }

    private void log(String phase) {
        String line = phase + " wallMs=" + System.currentTimeMillis() + " elapsedMs=" + SystemClock.elapsedRealtime()
                + " sent=" + sent + " withheld=" + withheld + " holds=" + held + " drops=" + lateDrops;
        Log.i(TAG, line);
        Bundle b = new Bundle();
        b.putString("heading", line);
        sendStatus(1, b);
    }

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        arguments = args == null ? new Bundle() : args;
        start();
    }

    @Override public void onStart() {
        boolean cleanup = "cleanup".equals(arguments.getString("mode"));
        try {
            Context own = getTargetContext();
            require(PACKAGE.equals(own.getPackageName()) && PACKAGE.equals(getContext().getPackageName()) &&
                    (own.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0, "Self-test only");
            require(Build.VERSION.SDK_INT == 33 && ("ranchu".equals(Build.HARDWARE) ||
                    "goldfish".equals(Build.HARDWARE) || Build.MODEL.startsWith("Android SDK built for")),
                    "Only the dedicated API 33 emulator is supported");
            AppOpsManager ops = own.getSystemService(AppOpsManager.class);
            require(ops.checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION,
                    android.os.Process.myUid(), PACKAGE) == AppOpsManager.MODE_ALLOWED, "Mock app-op is not allowed");
            manager = own.getSystemService(LocationManager.class);
            File dir = own.getFilesDir();
            marker = new File(dir, "own-provider.pending");
            stop = new File(dir, "stop");
            if (cleanup) {
                installed = marker.isFile();
                result.putBoolean("marker_found", installed);
            } else {
                require("run".equals(arguments.getString("mode", "run")), "Unknown mode");
                require(manager.isLocationEnabled() && manager.isProviderEnabled(GPS), "Enable GPS on the QA emulator first");
                List<Row> rows = read(new File(dir, "route.csv"));
                int lead = holdSlots("leadSec"), tail = holdSlots("tailSec");
                require((lead == 0 || rows.get(0).send) && (tail == 0 || rows.get(rows.size()-1).send),
                        "A stationary hold needs a sent row at that end");
                planned = rows.size();
                require(!stop.exists() || stop.delete(), "Cannot clear old stop request");
                ProviderProperties p = new ProviderProperties.Builder()
                        .setHasSatelliteRequirement(true)
                        .setHasAltitudeSupport(true).setHasBearingSupport(true).setHasSpeedSupport(true)
                        .setAccuracy(ProviderProperties.ACCURACY_FINE)
                        .setPowerUsage(ProviderProperties.POWER_USAGE_HIGH).build();
                require(marker.createNewFile(), "Pending mock session; run cleanup first");
                manager.addTestProvider(GPS, p);
                installed = true;
                manager.setTestProviderEnabled(GPS, true);
                require(manager.isProviderEnabled(GPS), "Test provider unavailable");
                play(rows, lead, tail, new File(dir, "injected.csv"));
            }
        } catch (Throwable failure) {
            errors++;
            result.putString("error", failure.toString());
            Log.e(TAG, "Replay failed", failure);
        } finally {
            if (installed) {
                try {
                    manager.removeTestProvider(GPS);
                    removed = true;
                    require(marker.delete(), "Provider removed; failed to clear recovery marker");
                    result.putBoolean("gps_enabled_after", manager.isProviderEnabled(GPS));
                } catch (Throwable failure) {
                    errors++;
                    result.putString("cleanup_error", failure.toString());
                    Log.e(TAG, "Provider cleanup failed", failure);
                }
            }
            result.putBoolean("provider_removed", removed);
            result.putInt("planned", planned);
            result.putInt("sent", sent);
            result.putInt("withheld", withheld);
            result.putInt("hold_sent", held);
            result.putInt("dropped_late", lateDrops);
            result.putInt("over_50ms_late", slow);
            result.putLong("max_late_us", maxLateNs / 1000L);
            result.putLong("max_call_us", maxCallNs / 1000L);
            result.putInt("errors", errors);
            boolean ok = errors == 0 && (cleanup || (removed && !cancelled && lateDrops == 0 &&
                    sent > 0 && planned == sent + withheld));
            String status = ok ? (cleanup ? "CLEAN" : "PASS") : (cancelled && errors == 0 ? "STOPPED" : "FAIL");
            result.putString("verdict", status);
            Log.i(TAG, "Finished " + result);
            finish(ok ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
        }
    }

    private void play(List<Row> rows, int lead, int tail, File out) throws Exception {
        try (BufferedWriter csv = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out),
                StandardCharsets.US_ASCII))) {
            csv.write("phase,sec,wall_ms,elapsed_ns,lat,lon,kph,bearing,alt,hacc,vacc,sacc,bacc,requested,sent,late_us,call_us\n");
            csv.flush();
            log("READY");
            long base = SystemClock.elapsedRealtimeNanos() + 250_000_000L + lead * SLOT_NS;
            result.putLong("route_deadline_elapsed_ns", base);
            for (int i = -lead; i < rows.size()+tail; i++) {
                String phase = i < 0 ? "lead" : i < rows.size() ? "route" : "tail";
                Row r = rows.get(Math.max(0, Math.min(rows.size()-1, i)));
                boolean hold = i < 0 || i >= rows.size();
                Location fix = r.location(hold);
                long deadline = base + i*SLOT_NS;
                for (;;) {
                    if (stop.isFile()) {
                        cancelled = true;
                        return;
                    }
                    long wait = deadline-SystemClock.elapsedRealtimeNanos();
                    if (wait <= 0) break;
                    Thread.sleep(Math.min(100L, (wait+999_999L)/1_000_000L));
                }
                long wall = System.currentTimeMillis();
                long now = SystemClock.elapsedRealtimeNanos();
                long late = now-deadline;
                maxLateNs = Math.max(maxLateNs, late);
                if (late > 50_000_000L) slow++;
                boolean issued = false;
                long duration = 0;
                if (!r.send) {
                    withheld++;
                } else if (late >= SLOT_NS/2) {
                    // Never replay a backlog as a burst of artificial fast fixes.
                    lateDrops++;
                } else {
                    fix.setTime(wall);
                    fix.setElapsedRealtimeNanos(now);
                    manager.setTestProviderLocation(GPS, fix);
                    duration = SystemClock.elapsedRealtimeNanos()-now;
                    maxCallNs = Math.max(maxCallNs, duration);
                    issued = true;
                    if (hold) held++; else sent++;
                }
                csv.write(String.format(Locale.US, "%s,%.1f,%d,%d,%.9f,%.9f,%.5f,%.4f,%.3f,%.3f,%.3f,%.3f,%.3f,%d,%d,%d,%d\n",
                        phase, i*.5, wall, now, r.lat, r.lon, fix.getSpeed()*3.6, fix.getBearing(),
                        r.alt, r.hacc, r.vacc, r.sacc, r.bacc, r.send ? 1 : 0, issued ? 1 : 0,
                        late/1000L, duration/1000L));
                if (i % 10 == 0 || i == -lead || i == rows.size()) csv.flush();
                if (i % 120 == 0 || i == -lead || i == rows.size()) log(phase + " slot=" + i);
            }
        }
    }
}
