package com.absolute.browser.di

import com.absolute.browser.adblock.allowlist.AllowListModel
import com.absolute.browser.adblock.allowlist.SessionAllowListModel
import com.absolute.browser.adblock.source.AssetsHostsDataSource
import com.absolute.browser.adblock.source.HostsDataSource
import com.absolute.browser.adblock.source.HostsDataSourceProvider
import com.absolute.browser.adblock.source.PreferencesHostsDataSourceProvider
import com.absolute.browser.database.adblock.HostsDatabase
import com.absolute.browser.database.adblock.HostsRepository
import com.absolute.browser.database.allowlist.AdBlockAllowListDatabase
import com.absolute.browser.database.allowlist.AdBlockAllowListRepository
import com.absolute.browser.database.bookmark.BookmarkDatabase
import com.absolute.browser.database.bookmark.BookmarkRepository
import com.absolute.browser.database.downloads.DownloadsDatabase
import com.absolute.browser.database.downloads.DownloadsRepository
import com.absolute.browser.database.history.HistoryDatabase
import com.absolute.browser.database.history.HistoryRepository
import com.absolute.browser.database.javascript.JavaScriptDatabase
import com.absolute.browser.database.javascript.JavaScriptRepository
import com.absolute.browser.ssl.SessionSslWarningPreferences
import com.absolute.browser.ssl.SslWarningPreferences
import dagger.Binds
import dagger.Module

/**
 * Dependency injection module used to bind implementations to interfaces.
 */
@Module
abstract class AppBindsModule {

    @Binds
    abstract fun provideBookmarkModel(bookmarkDatabase: BookmarkDatabase): BookmarkRepository

    @Binds
    abstract fun provideDownloadsModel(downloadsDatabase: DownloadsDatabase): DownloadsRepository

    @Binds
    abstract fun providesHistoryModel(historyDatabase: HistoryDatabase): HistoryRepository

    @Binds
    abstract fun providesJavaScriptModel(javaScriptDatabase: JavaScriptDatabase): JavaScriptRepository

    @Binds
    abstract fun providesAdBlockAllowListModel(adBlockAllowListDatabase: AdBlockAllowListDatabase): AdBlockAllowListRepository

    @Binds
    abstract fun providesAllowListModel(sessionAllowListModel: SessionAllowListModel): AllowListModel

    @Binds
    abstract fun providesSslWarningPreferences(sessionSslWarningPreferences: SessionSslWarningPreferences): SslWarningPreferences

    @Binds
    abstract fun providesHostsDataSource(assetsHostsDataSource: AssetsHostsDataSource): HostsDataSource

    @Binds
    abstract fun providesHostsRepository(hostsDatabase: HostsDatabase): HostsRepository

    @Binds
    abstract fun providesHostsDataSourceProvider(preferencesHostsDataSourceProvider: PreferencesHostsDataSourceProvider): HostsDataSourceProvider
}
