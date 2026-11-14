package com.absolute.browser.view

import android.Manifest
import android.app.Activity
import android.net.Uri
import android.view.LayoutInflater
import android.webkit.ValueCallback
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.absolute.browser.R
import com.absolute.browser.controller.UIController
import com.absolute.browser.di.injector
import com.absolute.browser.extensions.resizeAndShow
import com.absolute.browser.permissions.PermissionsManager
import com.absolute.browser.permissions.PermissionsResultAction
import com.absolute.browser.preference.UserPreferences
import com.absolute.browser.security.SitePermission
import com.absolute.browser.security.SitePermissionStore
import com.absolute.browser.security.SiteSecurity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import javax.inject.Inject

/**
 * Handles permissions, prompts and file chooser requests coming from the [GeckoSession].
 *
 * This replaces the old `WebChromeClient` based implementation.
 */
class AbsoluteChromeClient(
        private val activity: Activity,
        private val AbsoluteView: AbsoluteView
) {

    private val geoLocationPermissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    private val uiController: UIController
    private val sitePermissionStore = SitePermissionStore(activity)

    @Inject internal lateinit var userPreferences: UserPreferences

    init {
        activity.injector.inject(this)
        uiController = activity as UIController
    }

    fun attach(session: GeckoSession) {
        session.permissionDelegate = permissionDelegate
        session.promptDelegate = promptDelegate
    }

    private val permissionDelegate = object : GeckoSession.PermissionDelegate {

        override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission
        ): GeckoResult<Int> {
            return when (perm.permission) {
                GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> {
                    val host = SiteSecurity.hostOf(perm.uri)
                    if (sitePermissionStore.get(host, SitePermission.LOCATION) == false) {
                        GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                    } else {
                        requestGeolocation(perm.uri)
                    }
                }
                GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> {
                    val host = SiteSecurity.hostOf(perm.uri)
                    val value = if (sitePermissionStore.get(host, SitePermission.NOTIFICATIONS) == true) {
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                    } else {
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                    }
                    GeckoResult.fromValue(value)
                }
                else -> GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
            }
        }

        override fun onMediaPermissionRequest(
                session: GeckoSession,
                uri: String,
                video: Array<GeckoSession.PermissionDelegate.MediaSource>?,
                audio: Array<GeckoSession.PermissionDelegate.MediaSource>?,
                callback: GeckoSession.PermissionDelegate.MediaCallback
        ) {
            if (!userPreferences.webRtcEnabled) {
                callback.reject()
                return
            }
            val host = SiteSecurity.hostOf(uri)
            if (!video.isNullOrEmpty() && sitePermissionStore.get(host, SitePermission.CAMERA) == false) {
                callback.reject()
                return
            }
            if (!audio.isNullOrEmpty() && sitePermissionStore.get(host, SitePermission.MICROPHONE) == false) {
                callback.reject()
                return
            }
            val permissions = mutableListOf<String>()
            if (!video.isNullOrEmpty()) permissions.add(Manifest.permission.CAMERA)
            if (!audio.isNullOrEmpty()) permissions.add(Manifest.permission.RECORD_AUDIO)

            PermissionsManager.instance.requestPermissionsIfNecessaryForResult(
                    activity,
                    permissions.toTypedArray(),
                    object : PermissionsResultAction() {
                        override fun onGranted() {
                            val videoId = video?.firstOrNull()?.id ?: ""
                            val audioId = audio?.firstOrNull()?.id ?: ""
                            callback.grant(videoId, audioId)
                        }

                        override fun onDenied(permission: String) {
                            callback.reject()
                        }
                    }
            )
        }

        override fun onAndroidPermissionsRequest(
                session: GeckoSession,
                permissions: Array<String>?,
                callback: GeckoSession.PermissionDelegate.Callback
        ) {
            PermissionsManager.instance.requestPermissionsIfNecessaryForResult(
                    activity,
                    permissions ?: emptyArray(),
                    object : PermissionsResultAction() {
                        override fun onGranted() = callback.grant()

                        override fun onDenied(permission: String) = callback.reject()
                    }
            )
        }
    }

    private fun requestGeolocation(origin: String): GeckoResult<Int> {
        val result = GeckoResult<Int>()
        PermissionsManager.instance.requestPermissionsIfNecessaryForResult(
                activity,
                geoLocationPermissions,
                object : PermissionsResultAction() {
                    override fun onGranted() {
                        if (!userPreferences.locationEnabled) {
                            result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                            return
                        }
                        val shownOrigin = if (origin.length > 50) "${origin.subSequence(0, 50)}..." else origin
                        MaterialAlertDialogBuilder(activity).apply {
                            setTitle(activity.getString(R.string.location))
                            setMessage(shownOrigin + activity.getString(R.string.message_location))
                            setCancelable(true)
                            setPositiveButton(activity.getString(R.string.action_allow)) { _, _ ->
                                result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
                            }
                            setNegativeButton(activity.getString(R.string.action_dont_allow)) { _, _ ->
                                result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                            }
                            setOnCancelListener {
                                result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                            }
                        }.resizeAndShow()
                    }

                    override fun onDenied(permission: String) {
                        result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                    }
                }
        )
        return result
    }

    private val promptDelegate = object : GeckoSession.PromptDelegate {

        override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
            uiController.showFileChooser(object : ValueCallback<Array<Uri>> {
                override fun onReceiveValue(value: Array<Uri>?) {
                    val uris = value ?: emptyArray()
                    result.complete(prompt.confirm(activity, uris))
                }
            })
            return result
        }

        override fun onAuthPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AuthPrompt
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
            val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_auth_request, null)
            val realmLabel = dialogView.findViewById<TextView>(R.id.auth_request_realm_textview)
            val name = dialogView.findViewById<EditText>(R.id.auth_request_username_edittext)
            val password = dialogView.findViewById<EditText>(R.id.auth_request_password_edittext)

            realmLabel.text = activity.getString(R.string.label_realm, prompt.message)

            MaterialAlertDialogBuilder(activity).apply {
                setView(dialogView)
                setTitle(R.string.title_sign_in)
                setCancelable(false)
                setPositiveButton(R.string.title_sign_in) { _, _ ->
                    result.complete(prompt.confirm(name.text.toString().trim(), password.text.toString().trim()))
                }
                setNegativeButton(R.string.action_cancel) { _, _ ->
                    result.complete(prompt.dismiss())
                }
            }.resizeAndShow()
            return result
        }

        override fun onAlertPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
            MaterialAlertDialogBuilder(activity).apply {
                setTitle(prompt.title)
                setMessage(prompt.message)
                setCancelable(false)
                setPositiveButton(android.R.string.ok) { _, _ ->
                    result.complete(prompt.dismiss())
                }
            }.resizeAndShow()
            return result
        }
    }
}
