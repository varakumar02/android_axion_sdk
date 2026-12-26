/*
 * Copyright (C) 2025-2026 AxionOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package com.android.server.kernel;

import android.app.ActivityTaskManager;
import android.app.TaskStackListener;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.RemoteException;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.ArrayMap;
import android.util.Slog;

import com.android.internal.kernel.AxKernelManager;

import java.util.Map;
import java.util.Objects;

/** Follows the app in front and tells which profile was chosen for it. */
final class AxKernelAppProfiles {
    private static final String TAG = "AxKernelManager";

    private final Context mContext;
    private final Handler mHandler;
    private final Runnable mOnChange;
    private final Runnable mCheck = this::check;
    private final TaskStackListener mListener = new TaskStackListener() {
        @Override
        public void onTaskStackChanged() {
            later();
        }

        @Override
        public void onTaskFocusChanged(int taskId, boolean focused) {
            later();
        }

        private void later() {
            mHandler.removeCallbacks(mCheck);
            mHandler.post(mCheck);
        }
    };

    private volatile Map<String, String> mProfiles = new ArrayMap<>();
    private volatile String mDeviceProfiles = "";
    private volatile String mCurrent;
    private boolean mListening;
    private volatile boolean mScreenOn = true;

    AxKernelAppProfiles(Context context, Handler handler, Runnable onChange) {
        mContext = context;
        mHandler = handler;
        mOnChange = onChange;
    }

    void start() {
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                mScreenOn = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
                mCurrent = profileInFront();
                mOnChange.run();
            }
        }, filter, null, mHandler);
        mHandler.post(this::reload);
    }

    /** What is used until the user changes the list. To be called before {@link #start}. */
    void setDeviceProfiles(String profiles) {
        mDeviceProfiles = profiles;
    }

    boolean isScreenOn() {
        return mScreenOn;
    }

    /** The profile of the app in front, or null. */
    String current() {
        return mCurrent;
    }

    /** Reads the list again. Listens to the tasks only while there is something in it. */
    void reload() {
        String saved = Settings.Secure.getStringForUser(mContext.getContentResolver(),
                AxKernelManager.SETTING_APP_PROFILES, UserHandle.USER_CURRENT);
        Map<String, String> profiles = new ArrayMap<>();
        for (String entry : (saved != null ? saved : mDeviceProfiles).split(";")) {
            int split = entry.indexOf('=');
            if (split > 0) profiles.put(entry.substring(0, split), entry.substring(split + 1));
        }
        mProfiles = profiles;
        if (profiles.isEmpty() == mListening) {
            try {
                if (mListening) {
                    ActivityTaskManager.getService().unregisterTaskStackListener(mListener);
                } else {
                    ActivityTaskManager.getService().registerTaskStackListener(mListener);
                }
                mListening = !mListening;
            } catch (RemoteException e) {
                Slog.w(TAG, "Cannot follow the app in front", e);
            }
        }
        check();
    }

    private void check() {
        String profile = profileInFront();
        if (!Objects.equals(profile, mCurrent)) {
            mCurrent = profile;
            mOnChange.run();
        }
    }

    private String profileInFront() {
        if (mScreenOn && !mProfiles.isEmpty()) {
            try {
                ActivityTaskManager.RootTaskInfo task =
                        ActivityTaskManager.getService().getFocusedRootTaskInfo();
                if (task != null && task.topActivity != null) {
                    return mProfiles.get(task.topActivity.getPackageName());
                }
            } catch (RemoteException e) {
                Slog.w(TAG, "Cannot read the app in front", e);
            }
        }
        return null;
    }
}
