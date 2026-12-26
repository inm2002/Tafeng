package cn.roadmeter.preview.gpswatch;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Test AVD only. Both listeners are passive and never turn GPS on themselves. */
public final class Passive extends Instrumentation {
    private static final String PACKAGE = "cn.roadmeter.preview.gpswatch";
    private String seconds;

    @Override public void onCreate(Bundle args) {
        seconds = args == null ? "180" : args.getString("seconds", "180");
        start();
    }

    @Override public void onStart() {
        Bundle status = new Bundle();
        int result = Activity.RESULT_CANCELED;
        try {
            Context context = getTargetContext();
            if (!PACKAGE.equals(context.getPackageName()) || !PACKAGE.equals(getContext().getPackageName())
                    || !Build.HARDWARE.startsWith("ranchu")) {
                throw new IllegalStateException("Dedicated Android Studio AVD only");
            }
            int duration = Integer.parseInt(seconds);
            if (duration < 10 || duration > 8100) throw new IllegalArgumentException("seconds");
            observe(context, duration);
            result = Activity.RESULT_OK;
        } catch (Exception error) {
            // Do not put trace data, paths, or package-specific error details in instrument output.
            status.putString("error", error.getClass().getSimpleName());
        }
        finish(result, status);
    }

    private void observe(Context context, int duration) throws Exception {
        LocationManager gps = context.getSystemService(LocationManager.class);
        File stop = new File(context.getFilesDir(), "stop");
        if (stop.exists() && !stop.delete()) throw new IOException("stop");
        try (PrintWriter out = new PrintWriter(new File(context.getFilesDir(), "trace.csv"), "UTF-8")) {
            out.println("kind,elapsed_ns,arrival_ns,wall_ms,lat,lon,mps,hacc,sacc");
            ExecutorService worker = Executors.newSingleThreadExecutor();
            LocationListener all = p -> write(out, "passive", p);
            LocationListener limited = p -> write(out, "500ms", p);
            try {
                gps.requestLocationUpdates(LocationManager.GPS_PROVIDER, request(0), worker, all);
                gps.requestLocationUpdates(LocationManager.GPS_PROVIDER, request(500), worker, limited);
                Bundle started = new Bundle();
                started.putString("start", "true");
                sendStatus(1, started);
                long end = SystemClock.elapsedRealtime() + duration * 1000L;
                while (SystemClock.elapsedRealtime() < end && !stop.exists()) Thread.sleep(200);
                if (stop.exists() && !stop.delete()) throw new IOException("stop");
            } finally {
                try {
                    try { gps.removeUpdates(all); } finally { gps.removeUpdates(limited); }
                } finally {
                    worker.shutdown();
                    if (!worker.awaitTermination(4, TimeUnit.SECONDS)) {
                        worker.shutdownNow();
                        throw new IOException("callback timeout");
                    }
                }
            }
            if (out.checkError()) throw new IOException("trace");
        }
    }

    private static LocationRequest request(long minimumMs) {
        return new LocationRequest.Builder(LocationRequest.PASSIVE_INTERVAL)
                .setMinUpdateIntervalMillis(minimumMs).build();
    }

    private static void write(PrintWriter out, String kind, Location fix) {
        long arrival = SystemClock.elapsedRealtimeNanos();
        out.printf(Locale.US, "%s,%d,%d,%d,%.9f,%.9f,%.4f,%.2f,%.2f%n", kind,
                fix.getElapsedRealtimeNanos(), arrival, fix.getTime(), fix.getLatitude(),
                fix.getLongitude(), fix.getSpeed(), fix.getAccuracy(), fix.getSpeedAccuracyMetersPerSecond());
        out.flush();
    }
}
