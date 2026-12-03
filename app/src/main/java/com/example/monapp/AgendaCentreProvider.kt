package com.example.monapp

import android.Manifest
import android.app.KeyguardManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.provider.CalendarContract.Instances
import java.security.MessageDigest
import java.util.Calendar

/**
 * Only the pinned Centre may request the current count. No row URI, titles, notes, account
 * metadata, network access, mutations or persistent snapshot are exposed by this endpoint.
 */
class AgendaCentreProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "summary_v1" || arg != null || extras?.isEmpty == false) return null
        val ctx = context ?: return null
        if (!trustedCaller(ctx)) throw SecurityException("Centre de contrôle non autorisé")

        val identity = Binder.clearCallingIdentity()
        try {
            val scope = scope(ctx) ?: return status("disabled")
            if (ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED ||
                ctx.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false
            ) return status("unavailable")
            val now = Calendar.getInstance()
            val count = eventCount(ctx, scope, now) ?: return status("unavailable")
            // Do not return a count obtained while the share setting or selected calendars changed.
            val updatedScope = scope(ctx) ?: return status("disabled")
            if (scope != updatedScope || ctx.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false ||
                Calendar.getInstance().get(Calendar.DAY_OF_YEAR) != now.get(Calendar.DAY_OF_YEAR)
            ) return status("unavailable")
            return status("ok").apply { putInt("today_events", count) }
        } catch (_: RuntimeException) {
            return status("unavailable")
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    @Suppress("DEPRECATION")
    private fun trustedCaller(ctx: Context): Boolean = runCatching {
        val pm = ctx.packageManager
        val uid = Binder.getCallingUid()
        if (callingPackage != CENTRE || pm.getPackagesForUid(uid)?.toList() != listOf(CENTRE)) return false
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(CENTRE, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        } else {
            pm.getPackageInfo(CENTRE, PackageManager.GET_SIGNATURES).signatures
        }
        val cert = sigs?.singleOrNull() ?: return false
        val actual = MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        actual == CERTIFICATE
    }.getOrDefault(false)

    private fun eventCount(ctx: Context, scope: Set<Long>, now: Calendar): Int? {
        if (scope.isEmpty()) return 0
        val summary = AgendaCentreCount(now)
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, summary.queryStart())
            ContentUris.appendId(it, summary.queryEnd())
        }.build()
        val columns = arrayOf(Instances.CALENDAR_ID, Instances.EVENT_ID, Instances.BEGIN, Instances.END, Instances.ALL_DAY)
        ctx.contentResolver.query(uri, columns, null, null, null)?.use { rows ->
            while (rows.moveToNext()) {
                if (rows.getLong(0) in scope && !rows.isNull(1) && !rows.isNull(2) && !rows.isNull(3)) {
                    summary.consider(rows.getLong(1), rows.getLong(2), rows.getLong(3), rows.getInt(4) == 1)
                }
            }
            return summary.count()
        }
        return null
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
        throw UnsupportedOperationException()
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        private const val CENTRE = "ca.leo.centre"
        private const val CERTIFICATE = "bbd79e9802c982e9df0b884c1bb36b3d3a0a969b54863655c0f5a4bfc3aa1cf5"
        private const val SHARE_SCOPE = "centre_authorized_calendars_v1"
        private const val DISPLAY_SCOPE = "selected_calendar_ids"
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("leo_agenda_prefs", Context.MODE_PRIVATE)
        private fun status(value: String) = Bundle().apply { putString("status", value) }

        fun scope(ctx: Context): Set<Long>? {
            val prefs = prefs(ctx)
            val allowed = prefs.getStringSet(SHARE_SCOPE, null)?.mapNotNull { it.toLongOrNull() }?.toSet() ?: return null
            val displayed = prefs.getStringSet(DISPLAY_SCOPE, null)?.mapNotNull { it.toLongOrNull() }?.toSet()
            return if (displayed == null) allowed else allowed.intersect(displayed)
        }

        fun authorize(ctx: Context, ids: Set<Long>) {
            require(ids.isNotEmpty())
            prefs(ctx).edit().putStringSet(SHARE_SCOPE, ids.map { it.toString() }.toSet()).apply()
        }

        fun revoke(ctx: Context) { prefs(ctx).edit().remove(SHARE_SCOPE).apply() }
    }
}
