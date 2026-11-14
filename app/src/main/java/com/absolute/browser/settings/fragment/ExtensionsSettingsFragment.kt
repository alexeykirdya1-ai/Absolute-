package com.absolute.browser.settings.fragment

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.content.res.AppCompatResources
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.absolute.browser.MainActivity
import com.absolute.browser.R
import com.absolute.browser.view.GeckoEngine
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import java.io.IOException

/**
 * Settings screen for Firefox extensions (add-ons).
 *
 * Extensions can be installed from addons.mozilla.org or from a local `.xpi` file. Both paths end
 * up in GeckoView's [WebExtensionController]. The list is rebuilt from the controller on every
 * resume so the state always matches what Gecko actually has loaded.
 */
class ExtensionsSettingsFragment : PreferenceFragmentCompat() {

    private val controller by lazy { GeckoEngine.extensionController(requireContext()) }

    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) installFromUri(uri)
    }

    private val recommendations = listOf(
        RecommendedExtension("uBlock Origin", R.string.recommended_ublock_desc, "ublock-origin"),
        RecommendedExtension("Dark Reader", R.string.recommended_darkreader_desc, "darkreader"),
        RecommendedExtension("Bitwarden", R.string.recommended_bitwarden_desc, "bitwarden-password-manager"),
        RecommendedExtension("Privacy Badger", R.string.recommended_privacy_badger_desc, "privacy-badger17"),
        RecommendedExtension("ClearURLs", R.string.recommended_clearurls_desc, "clearurls")
    )

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        refresh()
    }

    override fun onResume() {
        super.onResume()
        (activity as? androidx.appcompat.app.AppCompatActivity)
            ?.supportActionBar?.title = getString(R.string.extensions)
        refresh()
    }

    private fun refresh() {
        controller.list().accept({ extensions ->
            view?.post { if (isAdded) render(extensions.orEmpty()) }
        }, { error ->
            view?.post {
                if (isAdded) {
                    render(emptyList())
                    toast(error?.message ?: getString(R.string.extension_load_failed))
                }
            }
        })
    }

    private fun render(extensions: List<WebExtension>) {
        val screen = preferenceScreen ?: return
        screen.removeAll()

        screen.addPreference(buildMozillaInstallPreference())
        screen.addPreference(buildFileInstallPreference())

        screen.addPreference(sectionHeader(getString(R.string.installed_extensions)))
        if (extensions.isEmpty()) {
            screen.addPreference(Preference(requireContext()).apply {
                isEnabled = false
                isSelectable = false
                title = getString(R.string.extensions_empty_title)
                summary = getString(R.string.extensions_empty)
                icon = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_settings_extensions)
                layoutResource = R.layout.settings_header_item
            })
        } else {
            extensions.forEach { screen.addPreference(buildExtensionPreference(it)) }
        }

        screen.addPreference(sectionHeader(getString(R.string.recommended_extensions)))
        val installedNames = extensions.mapNotNull {
            it.metaData.name?.takeIf { name -> name.isNotBlank() }?.lowercase()
        }.toSet()
        recommendations.forEach { screen.addPreference(buildRecommendationPreference(it, installedNames)) }
    }

    private fun buildMozillaInstallPreference(): Preference = Preference(requireContext()).apply {
        key = "install_from_mozilla"
        title = getString(R.string.install_from_mozilla)
        summary = getString(R.string.install_from_mozilla_hint)
        icon = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_round_open_in_new)
        setLayoutResource(R.layout.settings_header_item)
        setOnPreferenceClickListener {
            openUrl(ADDONS_HOME)
            true
        }
    }

    private fun buildFileInstallPreference(): Preference = Preference(requireContext()).apply {
        key = "install_from_file"
        title = getString(R.string.install_from_file)
        summary = getString(R.string.install_from_file_hint)
        icon = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_settings_extensions)
        setLayoutResource(R.layout.settings_header_item)
        setOnPreferenceClickListener {
            picker.launch("*/*")
            true
        }
    }

    private fun buildExtensionPreference(extension: WebExtension): Preference {
        val meta = extension.metaData
        val name = meta.name?.takeIf { it.isNotBlank() } ?: extension.id
        val author = meta.creatorName?.takeIf { it.isNotBlank() }
        val status = if (meta.enabled) {
            getString(R.string.extension_enabled)
        } else {
            getString(R.string.extension_disabled)
        }
        val details = buildList {
            if (meta.version?.isNotBlank() == true) add(getString(R.string.extension_version, meta.version))
            if (author != null) add(author)
            add(status)
        }.joinToString(" • ")

        return Preference(requireContext()).apply {
            title = name
            summary = details
            icon = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_settings_extensions)
            setLayoutResource(R.layout.settings_header_item)
            setOnPreferenceClickListener {
                showExtensionActions(extension)
                true
            }
        }
    }

    private fun buildRecommendationPreference(
        recommendation: RecommendedExtension,
        installedNames: Set<String>
    ): Preference = Preference(requireContext()).apply {
        title = recommendation.name
        summary = buildString {
            append(getString(recommendation.description))
            if (installedNames.contains(recommendation.name.lowercase())) {
                append(" • ")
                append(getString(R.string.recommended_installed))
            }
        }
        icon = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_settings_extensions)
        setLayoutResource(R.layout.settings_header_item)
        setOnPreferenceClickListener {
            openUrl("$ADDONS_HOME/addon/${recommendation.slug}/")
            true
        }
    }

    private fun sectionHeader(title: String): Preference = Preference(requireContext()).apply {
        this.title = title
        isSelectable = false
        layoutResource = R.layout.settings_section_header
    }

    private fun openUrl(url: String) {
        val intent = Intent(requireContext(), MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
        }
        startActivity(intent)
    }

    private fun showExtensionActions(extension: WebExtension) {
        val meta = extension.metaData
        val name = meta.name?.takeIf { it.isNotBlank() } ?: extension.id
        val toggleLabel = if (meta.enabled) {
            getString(R.string.disable_extension)
        } else {
            getString(R.string.enable_extension)
        }
        val actions = arrayOf(toggleLabel, getString(R.string.uninstall_extension))

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> setExtensionEnabled(extension, !meta.enabled)
                    1 -> confirmUninstall(extension, name)
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun setExtensionEnabled(extension: WebExtension, enabled: Boolean) {
        val result = if (enabled) {
            controller.enable(extension, WebExtensionController.EnableSource.USER)
        } else {
            controller.disable(extension, WebExtensionController.EnableSource.USER)
        }
        result.accept({
            view?.post {
                if (isAdded) {
                    toast(getString(if (enabled) R.string.extension_enabled else R.string.extension_disabled))
                    refresh()
                }
            }
        }, { error ->
            view?.post { if (isAdded) toast(error?.message ?: getString(R.string.extension_action_failed)) }
        })
    }

    private fun confirmUninstall(extension: WebExtension, name: String) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.uninstall_extension)
            .setMessage(getString(R.string.extension_uninstall_message, name))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_ok) { _, _ ->
                controller.uninstall(extension).accept({
                    view?.post {
                        if (isAdded) {
                            toast(getString(R.string.extension_uninstalled))
                            refresh()
                        }
                    }
                }, { error ->
                    view?.post {
                        if (isAdded) toast(error?.message ?: getString(R.string.extension_action_failed))
                    }
                })
            }
            .show()
    }

    /**
     * Copies the picked document into app storage first. GeckoView needs a real file path, and the
     * content URI may only be readable for the lifetime of the picker result.
     */
    private fun installFromUri(uri: Uri) {
        val context = requireContext()
        val directory = File(context.cacheDir, "extensions").apply { mkdirs() }
        val file = File(directory, "extension_${System.currentTimeMillis()}.xpi")

        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IOException("Cannot open the selected file")

            toast(getString(R.string.extension_installing))
            controller.install(
                Uri.fromFile(file).toString(),
                WebExtensionController.INSTALLATION_METHOD_FROM_FILE
            ).accept({
                file.delete()
                view?.post {
                    if (isAdded) {
                        toast(getString(R.string.extension_installed))
                        refresh()
                    }
                }
            }, { error ->
                file.delete()
                view?.post {
                    if (isAdded) {
                        toast(error?.message ?: getString(R.string.extension_install_failed))
                    }
                }
            })
        } catch (e: Exception) {
            file.delete()
            toast(e.message ?: getString(R.string.extension_install_failed))
        }
    }

    private fun toast(message: String) {
        if (isAdded) {
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
        }
    }

    private data class RecommendedExtension(
        val name: String,
        val description: Int,
        val slug: String
    )

    private companion object {
        private const val ADDONS_HOME = "https://addons.mozilla.org/android"
    }
}
