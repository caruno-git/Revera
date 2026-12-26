package app.myspoti.host.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** Cars that run Android themselves (Android Automotive OS), not a phone connected to Android Auto. */
object Car {
    fun isCar(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)

    /**
     * The app's own entrance: the launcher's, a TV's, or in a car (whose build has neither) the
     * settings screen the media app opens.
     */
    fun entrance(context: Context): Intent? {
        val pm = context.packageManager
        val id = context.packageName
        return pm.getLaunchIntentForPackage(id) ?: pm.getLeanbackLaunchIntentForPackage(id) ?: settings(context)
    }

    private fun settings(context: Context): Intent? {
        val ask = Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(context.packageName)
        return ask.resolveActivity(context.packageManager)?.let { Intent(ask).setComponent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    }
}
