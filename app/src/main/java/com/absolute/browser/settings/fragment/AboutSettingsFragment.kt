/*
 * Copyright 2014 A.C.R. Development
 */
package com.absolute.browser.settings.fragment

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import com.absolute.browser.BuildConfig
import com.absolute.browser.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder


class AboutSettingsFragment : AbstractSettingsFragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        var webview = resources.getString(R.string.unknown)

        try {
            webview = "GeckoView " + org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION
        } catch (ignored: Throwable) {
            // The engine version is not available, keep the unknown placeholder.
        }


        clickablePreference(
                preference = SETTINGS_VERSION,
                summary = BuildConfig.VERSION_NAME,
                onClick = { }
        )

        clickablePreference(
                preference = WEBVIEW_VERSION,
                summary = webview,
                onClick = { }
        )

        val aboutPref: androidx.preference.Preference? = findPreference(SETTINGS_VERSION)
        aboutPref!!.setOnPreferenceClickListener {
            val builder = MaterialAlertDialogBuilder(requireContext())
            builder.setTitle("Absolute v" + BuildConfig.VERSION_NAME)
            builder.setMessage("Absolute 1.0")


            builder.setPositiveButton(resources.getString(R.string.action_ok)){ dialogInterface, which ->

            }
            val alertDialog: AlertDialog = builder.create()
            alertDialog.setCancelable(false)
            alertDialog.show()
            true
        }

    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.preference_about)
    }

    companion object {
        private const val SETTINGS_VERSION = "pref_version"
        private const val WEBVIEW_VERSION = "pref_webview"
    }
}
