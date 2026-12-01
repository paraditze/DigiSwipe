package zone.yni.digiswipe

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat

object Perms {

    fun readPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasRead(ctx: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 33 ->
            granted(ctx, Manifest.permission.READ_MEDIA_IMAGES) ||
                granted(ctx, Manifest.permission.READ_MEDIA_VIDEO) ||
                (Build.VERSION.SDK_INT >= 34 &&
                    granted(ctx, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        else -> granted(ctx, Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** Darf die App Medien ohne Einzel-Bestätigung löschen? (Android 12+) */
    fun canManageMedia(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(ctx)

    fun supportsManageMedia(): Boolean = Build.VERSION.SDK_INT >= 31

    fun manageMediaIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${ctx.packageName}"))

    fun appSettingsIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
}
