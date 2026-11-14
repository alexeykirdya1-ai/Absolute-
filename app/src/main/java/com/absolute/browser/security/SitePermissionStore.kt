/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.absolute.browser.security

import android.content.Context

/**
 * Permissions that can be granted or denied for an individual site from the security panel.
 */
enum class SitePermission(val key: String) {
    CAMERA("camera"),
    MICROPHONE("microphone"),
    LOCATION("location"),
    NOTIFICATIONS("notifications")
}

/**
 * Stores per-site permission decisions and the hosts the user has already been warned about.
 *
 * A `null` permission means "ask as usual", `true` means "always allow", `false` means
 * "always block".
 */
class SitePermissionStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun get(host: String, permission: SitePermission): Boolean? {
        if (host.isBlank()) return null
        val key = permissionKey(host, permission)
        return if (preferences.contains(key)) preferences.getBoolean(key, false) else null
    }

    fun set(host: String, permission: SitePermission, allowed: Boolean?) {
        if (host.isBlank()) return
        val editor = preferences.edit()
        val key = permissionKey(host, permission)
        if (allowed == null) {
            editor.remove(key)
        } else {
            editor.putBoolean(key, allowed)
        }
        editor.apply()
    }

    fun wasWarned(host: String): Boolean =
        host.isNotBlank() && preferences.getBoolean(warningKey(host), false)

    fun markWarned(host: String) {
        if (host.isNotBlank()) {
            preferences.edit().putBoolean(warningKey(host), true).apply()
        }
    }

    /**
     * True when the user allowed [host] to be loaded over plain HTTP although HTTPS-Only mode is
     * enabled.
     */
    fun isHttpsOnlyExempt(host: String): Boolean =
        host.isNotBlank() && preferences.getBoolean(httpsOnlyKey(host), false)

    fun exemptHttpsOnly(host: String) {
        if (host.isNotBlank()) {
            preferences.edit().putBoolean(httpsOnlyKey(host), true).apply()
        }
    }

    fun clearHttpsOnlyExemptions() {
        val editor = preferences.edit()
        preferences.all.keys
            .filter { it.startsWith(HTTPS_ONLY_PREFIX) }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    private fun permissionKey(host: String, permission: SitePermission): String =
        "perm_${permission.key}_${host.lowercase()}"

    private fun warningKey(host: String): String = "warned_${host.lowercase()}"

    private fun httpsOnlyKey(host: String): String = "$HTTPS_ONLY_PREFIX${host.lowercase()}"

    private companion object {
        const val PREFERENCES_NAME = "site_security"
        const val HTTPS_ONLY_PREFIX = "https_only_exempt_"
    }
}
