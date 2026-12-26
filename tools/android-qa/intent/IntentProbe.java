package cn.roadmeter.preview.intent;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import cn.roadmeter.CourseDestination;
import cn.roadmeter.CourseFileActionsKt;
import cn.roadmeter.CourseNavigationKt;
import cn.roadmeter.RideBackgroundGuide;
import cn.roadmeter.RideBackgroundPolicyKt;
import cn.roadmeter.RoutePoint;

/** Synthetic arguments only. Never launch a handler, open a file, or issue a network request. */
public final class IntentProbe extends Instrumentation {
    private static final String TARGET = "cn.roadmeter.preview";
    private static final String BASE = "content://offline.invalid/Download/";
    private final Bundle summary = new Bundle();
    private int count;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        int result = Activity.RESULT_CANCELED;
        try {
            Context target = getTargetContext();
            if (!TARGET.equals(target.getPackageName())
                    || (target.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0
                    || !"cn.roadmeter.preview.intent".equals(getContext().getPackageName())) {
                throw new IllegalStateException("Expected debuggable preview and its test package");
            }
            PackageManager pm = target.getPackageManager();
            summary.putInt("api", Build.VERSION.SDK_INT);
            summary.putString("target_version", pm.getPackageInfo(TARGET, 0).versionName);
            checkFilters(pm);
            checkSharing();
            checkCycling();
            checkGuides();
            summary.putString("verdict", "PASS");
            result = Activity.RESULT_OK;
        } catch (Throwable failure) {
            summary.putString("verdict", "FAIL");
            summary.putString("failure", Log.getStackTraceString(failure));
        } finally {
            summary.putInt("checks_passed", count);
            finish(result, summary);
        }
    }

    private void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        count++;
    }

    private void match(PackageManager pm, String file, String type, boolean expected) {
        Intent view = new Intent(Intent.ACTION_VIEW).setPackage(TARGET)
                .setDataAndType(Uri.parse(BASE + file), type);
        ResolveInfo hit = pm.resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY);
        boolean found = hit != null && TARGET.equals(hit.activityInfo.packageName)
                && "cn.roadmeter.MainActivity".equals(hit.activityInfo.name);
        check(found == expected, "VIEW " + file + " " + type + " expected " + expected);
    }

    private void checkFilters(PackageManager pm) {
        for (String type : new String[]{"application/gpx", "application/gpx+xml",
                "application/x-gpx", "application/x-gpx+xml"}) {
            match(pm, "4729", type, true); // opaque document ID
        }
        for (String type : new String[]{null, "application/octet-stream", "text/xml", "application/xml"}) {
            match(pm, "route.gpx", type, true);
            match(pm, "trip.1.2.GPX", type, true);
            match(pm, "route.gpx.bak", type, false);
            match(pm, "route.pdf", type, false);
        }
        match(pm, "route.gpx", "image/png", false);
    }

    private static Intent send(Uri stream, Uri clip, Uri data) {
        Intent intent = new Intent(Intent.ACTION_SEND).setDataAndType(data, "application/gpx+xml");
        if (stream != null) intent.putExtra(Intent.EXTRA_STREAM, stream);
        if (clip != null) intent.setClipData(ClipData.newRawUri("test", clip));
        return intent;
    }

    private void checkSharing() {
        Uri a = Uri.parse(BASE + "a.gpx");
        Uri b = Uri.parse(BASE + "b.gpx");
        check(a.equals(CourseFileActionsKt.sharedCourseUri(new Intent(Intent.ACTION_VIEW, a))), "VIEW");
        check(a.equals(CourseFileActionsKt.sharedCourseUri(send(a, null, null))), "stream only");
        check(a.equals(CourseFileActionsKt.sharedCourseUri(send(null, a, null))), "clip only");
        check(a.equals(CourseFileActionsKt.sharedCourseUri(send(null, null, a))), "data only");
        check(a.equals(CourseFileActionsKt.sharedCourseUri(send(a, a, a))), "same URI");
        check(CourseFileActionsKt.sharedCourseUri(send(a, b, null)) == null, "stream vs clip");
        check(CourseFileActionsKt.sharedCourseUri(send(null, a, b)) == null, "clip vs data");
        check(CourseFileActionsKt.sharedCourseUri(send(a, null, b)) == null, "stream vs data");
        Intent multi = send(a, a, null);
        multi.getClipData().addItem(new ClipData.Item(b));
        check(CourseFileActionsKt.sharedCourseUri(multi) == null, "multiple items");
        Intent wrong = send(null, a, null).putExtra(Intent.EXTRA_STREAM, "bad");
        check(CourseFileActionsKt.sharedCourseUri(wrong) == null, "wrong extra type");
        for (String bad : new String[]{"file:///fake.gpx", "https://offline.invalid/fake.gpx", "content:///fake.gpx"}) {
            Uri uri = Uri.parse(bad);
            check(CourseFileActionsKt.sharedCourseUri(send(uri, null, null)) == null, "SEND " + bad);
            check(CourseFileActionsKt.sharedCourseUri(new Intent(Intent.ACTION_VIEW, uri)) == null, "VIEW " + bad);
        }
    }

    private void checkCycling() {
        RoutePoint p = new RoutePoint(30.25, 120.125);
        Intent nativeMap = CourseNavigationKt.amapCyclingIntent(p, "路书接回点");
        Uri dest = nativeMap.getData();
        check(Intent.ACTION_VIEW.equals(nativeMap.getAction()) && "com.autonavi.minimap".equals(nativeMap.getPackage())
                && "amapuri".equals(dest.getScheme()) && "route".equals(dest.getHost())
                && "/plan/".equals(dest.getPath()), "native handler");
        check("30.25".equals(dest.getQueryParameter("dlat")) && "120.125".equals(dest.getQueryParameter("dlon"))
                && "路书接回点".equals(dest.getQueryParameter("dname")) && "1".equals(dest.getQueryParameter("dev"))
                && "3".equals(dest.getQueryParameter("t")), "native GPS cycling");
        Uri web = Uri.parse(CourseNavigationKt.cyclingWebUrl(p, CourseDestination.Rejoin));
        check("https".equals(web.getScheme()) && "uri.amap.com".equals(web.getHost())
                && "/navigation".equals(web.getPath()) && "0".equals(web.getQueryParameter("callnative")), "web handler");
        check("120.125,30.25,路书接回点".equals(web.getQueryParameter("to")) && web.getQueryParameter("from") == null
                && "ride".equals(web.getQueryParameter("mode")) && "wgs84".equals(web.getQueryParameter("coordinate")),
                "web GPS cycling");
    }

    private void checkGuides() {
        check(RideBackgroundPolicyKt.rideBackgroundGuide("Redmi", null) == RideBackgroundGuide.Xiaomi, "Redmi");
        check(RideBackgroundPolicyKt.rideBackgroundGuide("Honor", null) == RideBackgroundGuide.HuaweiHonor, "Honor");
        check(RideBackgroundPolicyKt.rideBackgroundGuide(null, "Huawei") == RideBackgroundGuide.HuaweiHonor, "Huawei");
        check(RideBackgroundPolicyKt.rideBackgroundGuide("OnePlus", "OPPO") == RideBackgroundGuide.Oppo, "OnePlus");
        check(RideBackgroundPolicyKt.rideBackgroundGuide("iQOO", "vivo") == RideBackgroundGuide.Vivo, "iQOO");
        check(RideBackgroundPolicyKt.rideBackgroundGuide(null, null) == RideBackgroundGuide.General, "fallback");
    }
}
