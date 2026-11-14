package com.absolute.browser.settings.fragment

import android.os.Bundle
import android.view.View
import androidx.preference.PreferenceFragmentCompat
import com.absolute.browser.R

class SettingsFragment : PreferenceFragmentCompat() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, s: String?) {
        addPreferencesFromResource(R.xml.preferences_headers)
    }

    override fun onResume() {
        super.onResume()
        (activity as? androidx.appcompat.app.AppCompatActivity)
            ?.supportActionBar?.title = getString(R.string.settings)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Room for the cards to breathe at the top and above the navigation bar.
        listView.clipToPadding = false
        listView.setPadding(0, dp(6), 0, dp(20))
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
