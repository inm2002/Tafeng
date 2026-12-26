package cn.roadmeter.preview.soak;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.SystemClock;
import android.util.Log;

import cn.roadmeter.Checkpoint;
import cn.roadmeter.Fit;
import cn.roadmeter.Lap;
import cn.roadmeter.Ride;
import cn.roadmeter.RideEvent;
import cn.roadmeter.Sample;
import cn.roadmeter.Store;
import cn.roadmeter.TrainingAnalysisKt;
import cn.roadmeter.TrainingReview;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;

/** Uses the target APK's code and Android SQLite. No production classes are copied into this APK. */
public final class LongRideProbe extends Instrumentation {
    private static final String TARGET = "cn.roadmeter.preview";
    private static final long START = 1_700_000_000_000L;
    private static final int SAMPLES = 9 * 3600;
    private final long[] sampleUs = new long[SAMPLES];
    private final Bundle summary = new Bundle();
    private Store db;
    private IsolatedContext sandbox;
    private long id, active, elapsed, lapElapsed, lapActive, expectedWatts;
    private int segment = 1, lap = 1;
    private long peakPss;
    private double distance, lapDistance;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    /** SQLiteOpenHelper uses getDatabasePath on newer SDKs and openOrCreateDatabase on older ones. */
    private static final class IsolatedContext extends ContextWrapper {
        final File dir, file;
        IsolatedContext(Context base) throws IOException {
            super(base);
            File parent = base.getNoBackupFilesDir().getCanonicalFile();
            dir = new File(parent, "long-ride-" + UUID.randomUUID());
            check(dir.mkdir() && dir.getCanonicalFile().getParentFile().equals(parent), "No private scratch directory");
            file = new File(dir, "isolated.sqlite");
            check(!file.exists() && !file.equals(base.getDatabasePath("rides.sqlite").getCanonicalFile()), "Unsafe DB path");
        }
        @Override public Context getApplicationContext() { return this; }
        @Override public File getFilesDir() { return dir; }
        @Override public File getDatabasePath(String name) {
            check("rides.sqlite".equals(name), "Unexpected database request");
            return file;
        }
        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode, SQLiteDatabase.CursorFactory f) {
            return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), f);
        }
        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode, SQLiteDatabase.CursorFactory f, DatabaseErrorHandler h) {
            return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).getAbsolutePath(), f, h);
        }
        @Override public boolean deleteDatabase(String name) { throw new UnsupportedOperationException(); }
        void release() throws IOException {
            // Nothing recursive. Remove only this run's newly-created private scratch files.
            if (file.getCanonicalFile().equals(file) && file.getParentFile().equals(dir)) {
                if (file.exists()) SQLiteDatabase.deleteDatabase(file);
                dir.delete();
            }
        }
    }

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        int result = Activity.RESULT_CANCELED;
        try {
            Context target = getTargetContext();
            check(TARGET.equals(target.getPackageName()), "Preview package required");
            check((target.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0, "Debug signing required");
            check("cn.roadmeter.preview.soak".equals(getContext().getPackageName()), "Unexpected probe");
            summary.putInt("api", Build.VERSION.SDK_INT);
            summary.putString("target", TARGET);
            summary.putString("target_version", target.getPackageManager().getPackageInfo(TARGET, 0).versionName);
            long before = now();
            sandbox = new IsolatedContext(target);
            open();
            check(db.history().isEmpty() && db.interrupted$app_preview() == null, "Nonempty test db");
            id = db.create$app_preview(START, 220, null, null, 1.0, null);
            record();
            long checkpointStart = now();
            check(db.checkpointFinishedRide$app_preview(), "WAL checkpoint incomplete after save");
            summary.putLong("checkpoint_ms", now() - checkpointStart);
            verify();
            summary.putLong("wall_ms", now() - before);
            summary.putLong("sampled_peak_pss_kib", peakPss);
            summary.putString("verdict", "PASS");
            result = Activity.RESULT_OK;
        } catch (Throwable error) {
            summary.putString("verdict", "FAIL");
            summary.putString("failure", Log.getStackTraceString(error));
        } finally {
            try {
                if (db != null) db.close();
                if (sandbox != null) {
                    sandbox.release();
                    summary.putBoolean("scratch_db_removed", !sandbox.file.exists());
                }
            } catch (Throwable cleanup) {
                summary.putString("cleanup", cleanup.toString());
            }
            finish(result, summary);
        }
    }

    private static long now() { return SystemClock.elapsedRealtime(); }
    private void memory() { peakPss = Math.max(peakPss, Debug.getPss()); }
    private void open() throws IOException {
        if (db != null) db.close();
        db = new Store(sandbox);
        File path = new File(db.getWritableDatabase().getPath()).getCanonicalFile();
        check(path.equals(sandbox.file), "Database isolation failure");
    }
    private Checkpoint checkpoint(String state) {
        return new Checkpoint(id, START, START + elapsed, elapsed, active, distance, 0.0, segment,
                lap, START + lapElapsed, lapElapsed, lapActive, lapDistance, state, false);
    }
    private void progress(int hour, long began) {
        Bundle update = new Bundle();
        update.putInt("completed_hours", hour);
        update.putLong("wall_ms", now() - began);
        update.putLong("samples", active / 1000);
        update.putDouble("km", distance / 1000);
        sendStatus(1, update);
    }
    private void record() throws Exception {
        long began = now();
        for (int hour = 1; hour <= 9; hour++) {
            for (int sec = 1; sec <= 3600; sec++) {
                elapsed += 1000;
                active += 1000;
                long time = START + elapsed;
                boolean tunnel = sec > 855 && sec <= 945;
                if (sec == 946) segment++;
                double mps = sec <= 300 ? 4 : sec <= 600 ? 8 : 6;
                if (!tunnel) distance += mps;
                Integer power = sec > 600 && sec <= 630 ? null : Integer.valueOf(hour == 9 && sec > 2400 ? 280 : 140 + sec % 75);
                if (power != null) expectedWatts += power;
                Sample sample = new Sample(time, elapsed / 1000, distance, tunnel ? null : 3.6 * mps,
                        null, null, power, power == null ? null : 80, 120 + sec % 40,
                        tunnel ? null : 30.0 + (distance + (segment / 2) * 540.0) / 111200.0,
                        tunnel ? null : 120.0, segment,
                        null, 18.0, 1013.0, 2.0, 90.0, 1, START + (elapsed / 3600000) * 3600000,
                        tunnel ? null : 0.0, null, null, "qa", null, null, null, tunnel ? null : time,
                        power == null ? null : time, power == null ? null : time, tunnel ? null : 3.0);
                Checkpoint cp = checkpoint("recording");
                long beginNs = SystemClock.elapsedRealtimeNanos();
                db.save$app_preview(cp, sample, null, null);
                sampleUs[(int)(active / 1000) - 1] = (SystemClock.elapsedRealtimeNanos() - beginNs) / 1000;
            }
            check(distance == hour * 21060.0, "Odometer mismatch");
            if (hour == 7) {
                // Reconstruct from a still-running checkpoint. This is a close/reopen, not a process kill.
                long before = now();
                open();
                Checkpoint recovered = db.interrupted$app_preview();
                check(checkpoint("recording").equals(recovered), "Incorrect restored checkpoint");
                check(db.lapSums$app_preview(recovered)[1] == 3570, "Restored lap mixed with previous lap");
                check(db.restoreTrends$app_preview(recovered).getPowerSeries().size() == 60, "Missing live trend");
                check(Math.abs(db.rideTotals$app_preview(id).getAvgPower() - expectedWatts / (hour * 3570.0)) < 1e-6, "Restored power mismatch");
                summary.putLong("recovery_ms", now() - before);
            }
            Lap row = new Lap(lap, START + lapElapsed, START + elapsed, distance - lapDistance,
                    (elapsed - lapElapsed) / 1000, (active - lapActive) / 1000);
            if (hour == 9) {
                db.save$app_preview(checkpoint("saved"), null, new RideEvent(START + elapsed, false, "finish"), row);
            } else {
                boolean interrupted = hour == 7;
                String state = interrupted ? "recovery" : hour == 4 ? "paused" : "autoPaused";
                String reason = interrupted ? "interrupted" : hour == 4 ? "manual" : "auto";
                lap++;
                lapElapsed = elapsed;
                lapActive = active;
                lapDistance = distance;
                db.save$app_preview(checkpoint(state), null, new RideEvent(START + elapsed, false, reason), row);
                if (interrupted) {
                    elapsed += 120000;
                } else {
                    for (int i = 0; i < (hour == 4 ? 3600 : 30); i++) {
                        elapsed += 1000;
                        db.save$app_preview(checkpoint(state), null, null, null);
                    }
                }
                segment++;
                db.save$app_preview(checkpoint("recording"), null, new RideEvent(START + elapsed, true, null), null);
            }
            memory();
            progress(hour, began);
        }
        summary.putLong("capture_wall_ms", now() - began);
        Arrays.sort(sampleUs);
        summary.putLong("write_p50_us", sampleUs[SAMPLES / 2]);
        summary.putLong("write_p95_us", sampleUs[SAMPLES * 95 / 100]);
        summary.putLong("write_p99_us", sampleUs[SAMPLES * 99 / 100]);
        summary.putLong("write_max_us", sampleUs[SAMPLES - 1]);
        int slow = 0;
        for (long us : sampleUs) if (us >= 1_000_000) slow++;
        summary.putInt("writes_over_1s", slow);
    }
    private void verify() throws Exception {
        long before = now();
        open();
        check(db.interrupted$app_preview() == null, "Saved activity still pending");
        List<Ride> history = db.history();
        check(history.size() == 1, "Expected a single saved activity");
        Ride ride = history.get(0);
        check(ride.getDistanceM() == 189540 && ride.getElapsedSec() == 36300 && ride.getTimerMs() == 32400000, "Saved totals mismatch");
        check(Math.abs(ride.getAvgSpeedKmh() - 21.06) < 1e-6, "Pause counted in speed");
        check(Math.abs(ride.getAvgPower() - expectedWatts / 32130.0) < 1e-6, "Bad power sum");
        List<Lap> parts = db.laps(id);
        List<RideEvent> events = db.events(id);
        check(parts.size() == 9 && events.size() == 18, "Missing laps or timer events");
        long millis = 0, seconds = 0;
        for (int i = 0; i < parts.size(); i++) {
            Lap part = parts.get(i);
            check(part.getDistanceM() == 21060 && part.getMovingSec() == 3600, "Lap mismatch");
            seconds += part.getElapsedSec();
            RideEvent from = events.get(i * 2), to = events.get(i * 2 + 1);
            check(from.getRunning() && !to.getRunning(), "Unpaired events");
            millis += to.getTimeMs() - from.getTimeMs();
        }
        check(millis == ride.getTimerMs() && seconds == ride.getElapsedSec(), "Event total mismatch");
        summary.putLong("history_ms", now() - before);
        before = now();
        List<Sample> rows = db.samples(id, false);
        check(rows.size() == SAMPLES, "Wrong number of samples");
        for (int i = 0; i < rows.size(); i++) {
            Sample s = rows.get(i);
            check(s.getTimeMs() == events.get(2 * (i / 3600)).getTimeMs() + (i % 3600 + 1) * 1000L, "Sample gap or pause leak");
        }
        summary.putLong("read_samples_ms", now() - before);
        memory();
        before = now();
        TrainingReview report = TrainingAnalysisKt.trainingReview(ride, rows, parts, 220, null);
        int measured = 0;
        for (int count : report.getZoneCounts()) measured += count;
        check(measured == 32130 && report.getRoute().size() == 18 && report.getLaps().size() == 9, "Training analysis mismatch");
        summary.putLong("analysis_ms", now() - before);
        memory();
        before = now();
        byte[] fit = Fit.INSTANCE.encode(ride, rows, parts, events);
        ByteBuffer data = ByteBuffer.wrap(fit).order(ByteOrder.LITTLE_ENDIAN);
        check(fit.length == data.getInt(4) + 16 && data.getInt(fit.length - 15) == 32400000, "FIT duration or size");
        summary.putLong("fit_ms", now() - before);
        summary.putInt("fit_bytes", fit.length);
        memory();
        before = now();
        int pages = 0, count = 0, positions = 0, joins = 0;
        long time = 0, row = 0;
        for (;;) {
            JSONArray batch = new JSONArray(db.routeUpdates$app_preview(id, time, row));
            if (batch.length() == 0) break;
            check(++pages <= 27 && batch.length() == 1200, "Unexpected map page size");
            for (int i = 0; i < batch.length(); i++) {
                JSONArray item = batch.getJSONArray(i);
                check(item.getLong(0) > time && item.getLong(1) > row, "Duplicate map point");
                Sample sample = rows.get(count);
                check(item.getLong(0) == sample.getTimeMs() && item.getInt(2) == sample.getSegment(),
                        "Map time or segment mismatch at " + count);
                int second = count % 3600 + 1;
                boolean tunnel = second > 855 && second <= 945;
                // Only the manual stop after hour four has a valid nearby restart.
                // Its first fix starts a new page and must link to the preceding page's last row.
                boolean joined = count == 4 * 3600;
                check(item.length() == (tunnel ? 3 : joined ? 6 : 5), "Unexpected map row shape at " + count);
                if (!tunnel) {
                    check(item.getDouble(3) == sample.getLat() && item.getDouble(4) == sample.getLon(),
                            "Map coordinates mismatch at " + count);
                    positions++;
                }
                if (joined) {
                    check(i == 0 && item.getLong(5) == row, "Wrong cross-page pause link");
                    joins++;
                }
                time = item.getLong(0);
                row = item.getLong(1);
                count++;
            }
        }
        check(pages == 27 && count == SAMPLES && positions == 31590 && joins == 1, "Map pagination mismatch");
        summary.putInt("map_pause_links", joins);
        summary.putLong("map_ms", now() - before);
        memory();
        try (Cursor c = db.getReadableDatabase().rawQuery("PRAGMA quick_check", null)) {
            check(c.moveToFirst() && "ok".equals(c.getString(0)), "SQLite quick_check failed");
        }
        try (Cursor c = db.getReadableDatabase().rawQuery("PRAGMA foreign_key_check", null)) {
            check(!c.moveToFirst(), "SQLite foreign_key_check failed");
        }
        summary.putInt("map_pages", pages);
        summary.putInt("gps_rows", positions);
        summary.putInt("samples", rows.size());
        summary.putInt("events", events.size());
        summary.putInt("laps", parts.size());
        summary.putDouble("distance_m", ride.getDistanceM());
        summary.putLong("moving_s", ride.getMovingSec());
        summary.putLong("elapsed_s", ride.getElapsedSec());
        summary.putLong("db_bytes", sandbox.file.length());
    }
}
