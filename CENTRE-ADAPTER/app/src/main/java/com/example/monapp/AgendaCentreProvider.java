package com.example.monapp;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.provider.CalendarContract.Instances;
import java.security.MessageDigest;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

public final class AgendaCentreProvider extends ContentProvider {
    private static final String CENTRE = "ca.leo.centre";
    private static final String CERTIFICATE = "bbd79e9802c982e9df0b884c1bb36b3d3a0a969b54863655c0f5a4bfc3aa1cf5";
    static final String SCOPED_IDS = "selected_calendar_ids";
    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("centre_agenda_opt_in_v1", Context.MODE_PRIVATE);
    }

    static Set<String> scope(Context context) {
        Set<String> ids = prefs(context).getStringSet(SCOPED_IDS, null);
        return ids == null ? null : AgendaScope.sanitize(ids);
    }

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (!"summary_v1".equals(method) || arg != null || (extras != null && !extras.isEmpty())) return null;
        Context context = getContext();
        if (context == null || !trustedCaller(context)) throw new SecurityException("Centre non autorisé");
        long identity = Binder.clearCallingIdentity();
        try {
            Set<String> scope = scope(context);
            if (scope == null) return status("disabled");
            if (scope.isEmpty() || !isAvailable(context)) return status("unavailable");
            ZoneId zone = ZoneId.systemDefault();
            long requestAt = System.currentTimeMillis();
            Calendar now = Calendar.getInstance(TimeZone.getTimeZone(zone.getId()));
            now.setTimeInMillis(requestAt);
            Integer count = readCount(context, scope, now);

            Set<String> latestScope = scope(context);
            if (latestScope == null) return status("disabled");
            long resultAt = System.currentTimeMillis();
            if (count == null || !scope.equals(latestScope) || !isAvailable(context) ||
                !zone.equals(ZoneId.systemDefault()) || resultAt < requestAt || resultAt - requestAt > 30_000L ||
                !AgendaScope.day(requestAt, zone).equals(AgendaScope.day(resultAt, zone))) return status("unavailable");

            Bundle result = status("ok");
            result.putInt("today_events", count);
            result.putString("day", AgendaScope.day(resultAt, zone));
            result.putLong("captured_at_ms", resultAt);
            return result;
        } catch (RuntimeException ignored) {
            return status("unavailable");
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private static boolean isAvailable(Context context) {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
                && keyguard != null && !keyguard.isDeviceLocked();
    }

    private static Bundle status(String status) {
        Bundle bundle = new Bundle();
        bundle.putString("status", status);
        return bundle;
    }

    @SuppressWarnings("deprecation")
    private boolean trustedCaller(Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            if (!CENTRE.equals(getCallingPackage()) ||
                !Arrays.equals(new String[]{CENTRE}, pm.getPackagesForUid(Binder.getCallingUid()))) return false;
            Signature[] signers;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo found = pm.getPackageInfo(CENTRE, PackageManager.GET_SIGNING_CERTIFICATES);
                signers = found.signingInfo == null ? null : found.signingInfo.getApkContentsSigners();
            } else {
                signers = pm.getPackageInfo(CENTRE, PackageManager.GET_SIGNATURES).signatures;
            }
            if (signers == null || signers.length != 1) return false;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray());
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return CERTIFICATE.contentEquals(hex);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static Integer readCount(Context context, Set<String> scope, Calendar now) {
        AgendaCentreCount counter = new AgendaCentreCount(now);
        Uri.Builder bounded = Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(bounded, counter.queryStart());
        ContentUris.appendId(bounded, counter.queryEnd());
        String[] projection = {Instances.CALENDAR_ID, Instances.EVENT_ID, Instances.BEGIN, Instances.END, Instances.ALL_DAY};
        try (Cursor cursor = context.getContentResolver().query(bounded.build(), projection,
                AgendaScope.filterForCalendars(scope.size()), scope.toArray(new String[0]), null)) {
            if (cursor == null) return null;
            while (cursor.moveToNext()) {
                if (scope.contains(cursor.getString(0)) && !cursor.isNull(1) && !cursor.isNull(2) && !cursor.isNull(3)) {
                    counter.consider(cursor.getLong(1), cursor.getLong(2), cursor.getLong(3), cursor.getInt(4) == 1);
                }
            }
        }
        return counter.count();
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        throw new UnsupportedOperationException();
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
        throw new UnsupportedOperationException();
    }
}
