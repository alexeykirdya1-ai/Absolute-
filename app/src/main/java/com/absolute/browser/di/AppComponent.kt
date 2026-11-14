package com.absolute.browser.di

import com.absolute.browser.BrowserApp
import com.absolute.browser.adblock.BloomFilterAdBlocker
import com.absolute.browser.adblock.NoOpAdBlocker
import com.absolute.browser.browser.SearchBoxModel
import com.absolute.browser.browser.activity.BrowserActivity
import com.absolute.browser.browser.activity.ThemableBrowserActivity
import com.absolute.browser.browser.bookmarks.BookmarksDrawerView
import com.absolute.browser.browser.tabs.TabsDrawerView
import com.absolute.browser.device.BuildInfo
import com.absolute.browser.dialog.LightningDialogBuilder
import com.absolute.browser.download.LightningDownloadListener
import com.absolute.browser.reading.activity.ReadingActivity
import com.absolute.browser.search.SuggestionsAdapter
import com.absolute.browser.settings.activity.SettingsActivity
import com.absolute.browser.settings.activity.ThemableSettingsActivity
import com.absolute.browser.settings.fragment.*
import com.absolute.browser.view.AbsoluteChromeClient
import com.absolute.browser.view.AbsoluteView
import com.absolute.browser.view.AbsoluteWebClient
import android.app.Application
import com.absolute.browser.download.DownloadActivity
import com.absolute.browser.history.HistoryActivity
import com.absolute.browser.popup.PopUpClass
import dagger.BindsInstance
import dagger.Component
import javax.inject.Singleton

@Singleton
@Component(modules = [(AppModule::class), (AppBindsModule::class)])
interface AppComponent {

    @Component.Builder
    interface Builder {

        @BindsInstance
        fun application(application: Application): Builder

        @BindsInstance
        fun buildInfo(buildInfo: BuildInfo): Builder

        fun build(): AppComponent
    }

    fun inject(activity: BrowserActivity)

    fun inject(activity: DownloadActivity)

    fun inject(activity: HistoryActivity)

    fun inject(fragment: ExportSettingsFragment)

    fun inject(builder: LightningDialogBuilder)

    fun inject(AbsoluteView: AbsoluteView)

    fun inject(activity: ThemableBrowserActivity)

    fun inject(advancedSettingsFragment: AdvancedSettingsFragment)

    fun inject(app: BrowserApp)

    fun inject(activity: ReadingActivity)

    fun inject(webClient: AbsoluteWebClient)

    fun inject(activity: SettingsActivity)

    fun inject(activity: ThemableSettingsActivity)

    fun inject(listener: LightningDownloadListener)

    fun inject(fragment: PrivacySettingsFragment)

    fun inject(suggestionsAdapter: SuggestionsAdapter)

    fun inject(chromeClient: AbsoluteChromeClient)

    fun inject(searchBoxModel: SearchBoxModel)

    fun inject(generalSettingsFragment: GeneralSettingsFragment)

    fun inject(displaySettingsFragment: DisplaySettingsFragment)

    fun inject(adBlockSettingsFragment: AdBlockSettingsFragment)

    fun inject(drawerSettingsFragment: DrawerSettingsFragment)

    fun inject(homepageSettingsFragment: HomepageSettingsFragment)

    fun inject(themeSettingsFragment: ThemeSettingsFragment)

    fun inject(drawerOffsetFragment: DrawerOffsetFragment)

    fun inject(parentalSettingsFragment: ParentalControlSettingsFragment)

    fun inject(bookmarksView: BookmarksDrawerView)

    fun inject(tabsDrawerView: TabsDrawerView)

    fun provideBloomFilterAdBlocker(): BloomFilterAdBlocker

    fun provideNoOpAdBlocker(): NoOpAdBlocker

    fun inject(popUpClass: PopUpClass)
}
