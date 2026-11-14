package com.absolute.browser.utils;

import android.content.Context;
import androidx.annotation.NonNull;

import com.absolute.browser.database.history.HistoryRepository;
import com.absolute.browser.view.GeckoEngine;

import org.mozilla.geckoview.StorageController;

import java.io.File;

import io.reactivex.Scheduler;

/**
 * Copyright 8/4/2015 Anthony Restaino
 */
public final class WebUtils {

    private WebUtils() {}

    public static void clearCookies(@NonNull Context context) {
        GeckoEngine.INSTANCE.clearData(context, StorageController.ClearFlags.COOKIES);
    }

    public static void clearWebStorage(@NonNull Context context) {
        GeckoEngine.INSTANCE.clearData(context, StorageController.ClearFlags.DOM_STORAGES);
    }

    public static void eraseWebStorage(@NonNull Context context) {
        clearWebStorage(context);
        deleteData(context);
    }

    public static void deleteData(@NonNull Context context) {
        try {
            File dir = new File(context.getDataDir() + "/mozilla");
            deleteDir(dir);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static void clearHistory(@NonNull Context context,
                                    @NonNull HistoryRepository historyRepository,
                                    @NonNull Scheduler databaseScheduler) {
        historyRepository.deleteHistory()
            .subscribeOn(databaseScheduler)
            .subscribe();
        GeckoEngine.INSTANCE.clearData(context,
            StorageController.ClearFlags.AUTH_SESSIONS | StorageController.ClearFlags.SITE_DATA);
        Utils.trimCache(context);
    }

    public static void clearCache(@NonNull Context context) {
        GeckoEngine.INSTANCE.clearData(context,
            StorageController.ClearFlags.NETWORK_CACHE | StorageController.ClearFlags.IMAGE_CACHE);
        deleteCache(context);
    }

    public static void deleteCache(Context context) {
        try {
            File dir = context.getCacheDir();
            deleteDir(dir);
        } catch (Exception e) { e.printStackTrace();}
    }

    public static boolean deleteDir(File dir) {
        if (dir != null && dir.isDirectory()) {
            String[] children = dir.list();
            for (String child : children) {
                boolean success = deleteDir(new File(dir, child));
                if (!success) {
                    return false;
                }
            }
            return dir.delete();
        } else if(dir!= null && dir.isFile()) {
            return dir.delete();
        } else {
            return false;
        }
    }

}
