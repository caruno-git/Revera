/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.android

import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * Suppresses Android WebView's `X-Requested-With: <packageName>` header for every origin
 * so websites never receive the app package name.
 */
fun WebView.suppressRequestedWithHeader(): Boolean {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
        return false
    }
    WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
    return true
}
