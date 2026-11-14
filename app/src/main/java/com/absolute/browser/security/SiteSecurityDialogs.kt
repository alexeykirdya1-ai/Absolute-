/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.absolute.browser.security

import android.app.Activity
import android.app.Dialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.absolute.browser.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.security.cert.X509Certificate
import java.text.DateFormat

/**
 * Shows the "site security" card that opens when the user taps the lock in the search bar.
 *
 * It contains the connection state, an explanation, per-site permission switches and the global
 * HTTPS-only switch.
 */
internal fun Activity.showSiteSecurityDialog(
    url: String,
    host: String,
    certificate: X509Certificate?,
    isInsecure: Boolean,
    isSecure: Boolean,
    mixedContent: Boolean = false,
    certificateError: Boolean = false,
    dangerousSite: Boolean = false,
    httpsOnlyEnabled: Boolean,
    onHttpsOnlyChanged: (Boolean) -> Unit
) {
    val dialog = createSecurityDialog(R.layout.dialog_site_security)
    val store = SitePermissionStore(this)
    val displayHost = host.ifBlank { url }

    val lockIcon = dialog.findViewById<ImageView>(R.id.ivSecurityLockIcon)
    val domainView = dialog.findViewById<TextView>(R.id.tvSiteDomain)
    val statusView = dialog.findViewById<TextView>(R.id.tvSecurityStatusText)
    val explanationView = dialog.findViewById<TextView>(R.id.tvSecurityExplanation)
    val recommendationView = dialog.findViewById<TextView>(R.id.tvSecurityRecommendation)
    val closeButton = dialog.findViewById<ImageButton>(R.id.btnCloseSecurityDialog)
    val httpsOnlySwitch = dialog.findViewById<SwitchCompat>(R.id.switchHttpsOnly)
    val certificateButton = dialog.findViewById<Button>(R.id.btnViewCertificate)

    domainView.text = displayHost

    when {
        isInsecure -> {
            lockIcon.setImageResource(R.drawable.ic_lock_open_red)
            statusView.text = getString(R.string.security_insecure_status)
            statusView.setTextColor(Color.parseColor("#F44336"))

            val reason = when {
                dangerousSite -> getString(R.string.security_insecure_reason_dangerous)
                certificateError -> getString(R.string.security_insecure_reason_cert)
                mixedContent -> getString(R.string.security_insecure_reason_mixed)
                url.startsWith("http://", ignoreCase = true) ->
                    getString(R.string.security_insecure_reason_http)
                else -> getString(R.string.security_insecure_reason_cert)
            }
            explanationView.text = getString(
                R.string.security_insecure_explanation,
                displayHost,
                reason
            )

            recommendationView.visibility = View.VISIBLE
            recommendationView.setText(R.string.security_recommendation)
        }
        isSecure -> {
            lockIcon.setImageResource(R.drawable.ic_lock_closed)
            statusView.text = getString(R.string.security_secure_status)
            statusView.setTextColor(Color.parseColor("#4CAF50"))
            explanationView.text = getString(R.string.security_secure_explanation, displayHost)
            recommendationView.visibility = View.GONE
        }
        else -> {
            lockIcon.setImageResource(R.drawable.ic_secured)
            statusView.text = getString(R.string.security_unknown_status)
            statusView.setTextColor(Color.parseColor("#9AA0A6"))
            explanationView.text = getString(R.string.security_unknown_explanation, displayHost)
            recommendationView.visibility = View.GONE
        }
    }

    bindPermissionSwitch(
        this,
        dialog.findViewById<SwitchCompat>(R.id.switchCamera),
        store, host, SitePermission.CAMERA,
        R.string.security_permission_camera
    )
    bindPermissionSwitch(
        this,
        dialog.findViewById<SwitchCompat>(R.id.switchMic),
        store, host, SitePermission.MICROPHONE,
        R.string.security_permission_microphone
    )
    bindPermissionSwitch(
        this,
        dialog.findViewById<SwitchCompat>(R.id.switchLocation),
        store, host, SitePermission.LOCATION,
        R.string.security_permission_location
    )
    bindPermissionSwitch(
        this,
        dialog.findViewById<SwitchCompat>(R.id.switchNotifications),
        store, host, SitePermission.NOTIFICATIONS,
        R.string.security_permission_notifications
    )

    httpsOnlySwitch.isChecked = httpsOnlyEnabled
    httpsOnlySwitch.setOnCheckedChangeListener { _, checked -> onHttpsOnlyChanged(checked) }

    certificateButton.visibility = if (certificate != null) View.VISIBLE else View.GONE
    certificateButton.setOnClickListener {
        certificate?.let { showSiteCertificateDialog(it) }
    }

    closeButton.setOnClickListener { dialog.dismiss() }

    dialog.show()
}

/**
 * Shows the blocking warning for a site that is about to be visited over an insecure connection.
 */
internal fun Activity.showInsecureSiteWarning(
    onLeave: () -> Unit,
    onProceed: () -> Unit
): Dialog {
    val dialog = createSecurityDialog(R.layout.dialog_insecure_warning)

    dialog.findViewById<TextView>(R.id.tvInsecureMessage).text =
        getString(R.string.security_warning_message)

    dialog.findViewById<Button>(R.id.btnLeaveInsecureSite).setOnClickListener {
        dialog.dismiss()
        onLeave()
    }

    dialog.findViewById<Button>(R.id.btnProceedInsecureSite).setOnClickListener {
        dialog.dismiss()
        onProceed()
    }

    dialog.show()
    return dialog
}

/**
 * Shows the details of the X.509 certificate of the current page.
 */
internal fun Activity.showSiteCertificateDialog(certificate: X509Certificate) {
    val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    val message = buildString {
        append(getString(R.string.ssl_info_issued_by))
        append(": ")
        appendLine(certificate.issuerDN)
        append(getString(R.string.ssl_info_issued_to))
        append(": ")
        appendLine(certificate.subjectDN)
        append(getString(R.string.ssl_info_issued_on))
        append(": ")
        appendLine(dateFormat.format(certificate.notBefore))
        append(getString(R.string.ssl_info_expires_on))
        append(": ")
        append(dateFormat.format(certificate.notAfter))
    }

    MaterialAlertDialogBuilder(this)
        .setTitle(R.string.security_certificate_title)
        .setMessage(message)
        .setPositiveButton(R.string.action_ok, null)
        .show()
}

private fun bindPermissionSwitch(
    activity: Activity,
    switch: SwitchCompat,
    store: SitePermissionStore,
    host: String,
    permission: SitePermission,
    labelRes: Int
) {
    switch.isChecked = store.get(host, permission) == true
    switch.setOnCheckedChangeListener { _, checked ->
        store.set(host, permission, checked)
        if (checked && permission == SitePermission.NOTIFICATIONS) {
            requestNotificationPermission(activity)
        }
        val label = switch.context.getString(labelRes)
        val messageRes = if (checked) {
            R.string.security_permission_enabled
        } else {
            R.string.security_permission_disabled
        }
        Toast.makeText(
            switch.context,
            switch.context.getString(messageRes, label, host),
            Toast.LENGTH_SHORT
        ).show()
    }
}

private fun requestNotificationPermission(activity: Activity) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(
            activity,
            android.Manifest.permission.POST_NOTIFICATIONS
        ) != PackageManager.PERMISSION_GRANTED
    ) {
        ActivityCompat.requestPermissions(
            activity,
            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
            NOTIFICATION_PERMISSION_REQUEST
        )
    }
}

private const val NOTIFICATION_PERMISSION_REQUEST = 4301

private fun Activity.createSecurityDialog(layoutRes: Int): Dialog {
    val dialog = Dialog(this)
    val content = LayoutInflater.from(this).inflate(layoutRes, null, false)
    dialog.setContentView(content)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setGravity(Gravity.TOP)
        attributes = attributes.apply {
            windowAnimations = android.R.style.Animation_InputMethod
        }
    }
    return dialog
}
