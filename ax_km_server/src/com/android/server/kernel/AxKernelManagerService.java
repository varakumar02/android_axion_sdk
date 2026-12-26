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

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.PowerManagerInternal;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Slog;

import com.android.internal.kernel.AxKernelControl;
import com.android.internal.kernel.AxKernelManager;
import com.android.internal.kernel.AxKernelMetrics;
import com.android.server.LocalServices;
import com.android.server.kernel.AxKernelConfigLoader;
import com.android.server.kernel.AxKernelMetricsReader;
import com.android.server.kernel.KernelControlNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class AxKernelManagerService {
    private static final String TAG = "AxKernelManager";
    private static final String THREAD_NAME = "AxKernelManagerService";
    private static final String SETTING_CPU_CLUSTER_COUNT = "ax_cpu_cluster_count";
    private static final String SETTING_CPU_CLUSTER_PREFIX = "ax_cpu_cluster_";
    private static final String SETTING_CPU_CLUSTER_SUFFIX = "_freqs";
    private static final String SETTING_CPU_CLUSTER_CORES_SUFFIX = "_cores";
    private static final String SETTING_CPU_SMALL_FREQS = "ax_cpu_small_freqs";
    private static final String SETTING_CPU_BIG_FREQS = "ax_cpu_big_freqs";
    private static final String SETTING_CPU_PRIME_FREQS = "ax_cpu_prime_freqs";
    private static final String SETTING_GPU_FREQS = "ax_gpu_freqs";
    private static final char DELIMITER_SPACE = ' ';
    private static final int INDEX_SMALL_CLUSTER = 0;
    private static final int INDEX_BIG_CLUSTER = 1;
    private static final String EMPTY_STRING = "";
    private static final String SETTING_PREFIX = "ax_km_";
    private static final String PROP_BOOT_DEFAULT = "sys.ax_km.";
    private static final String PROP_NEXT_BOOT = "persist.sys.ax_km.";
    // Both are gone after a reboot, but not when only the framework restarts
    private static final String PROP_FIRST_VALUE = "sys.ax_km.first.";
    private static final String PROP_BOOT_DONE = "sys.ax_km.boot_done";
    private static final long BOOT_SCRIPTS_MS = 10_000;
    // Stay cool for this long first, so the speeds do not go up and down all the time
    private static final long COOLED_MS = 60_000;
    private static final String PARTS_PACKAGE = "com.android.axion.axionparts";

    private static volatile AxKernelManagerService sInstance;

    private final Object mLock = new Object();
    private final ContentResolver mResolver;
    // In the order of the config, so the clusters go from little to prime
    private final LinkedHashMap<String, KernelControlNode> mControls = new LinkedHashMap<>();
    private AxKernelProfiles mProfiles = new AxKernelProfiles();
    private final AxKernelMetricsReader mMetricsReader = new AxKernelMetricsReader();
    private final HandlerThread mHandlerThread;
    private final Handler mHandler;
    private final Context mContext;
    private final AxKernelAppProfiles mAppProfiles;
    private final Runnable mCooled = () -> setHot(false);
    private volatile boolean mHot;
    // The profile that is held back by the heat, or null
    private String mHeldProfile;
    private volatile boolean mBatterySaver;
    // Broadcasts to an app are not possible before that
    private boolean mBootCompleted;
    private boolean mTellTurnedOff;
    // PAUSED_*, or null
    private String mPaused;

    public static synchronized AxKernelManagerService getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new AxKernelManagerService(context);
        }
        return sInstance;
    }

    public static AxKernelManagerService getInstance() {
        return sInstance;
    }

    public AxKernelManagerService(Context context) {
        mContext = context;
        mResolver = context.getContentResolver();
        mHandlerThread = new HandlerThread(THREAD_NAME);
        mHandlerThread.start();
        mHandler = new Handler(mHandlerThread.getLooper());
        mAppProfiles = new AxKernelAppProfiles(context, mHandler, this::applyAll);
    }

    public void systemReady() {
        refreshControls();
        if (AxKernelBootGuard.onBoot()) turnOff();
        mHandler.postDelayed(AxKernelBootGuard::onGood, AxKernelBootGuard.GOOD_MS);
        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                AxKernelBootGuard.onGood();
            }
        }, new IntentFilter(Intent.ACTION_SHUTDOWN), null, mHandler);
        mResolver.registerContentObserver(Settings.Secure.CONTENT_URI, true,
                new SettingsObserver(mHandler), UserHandle.USER_ALL);
        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                mHandler.postDelayed(AxKernelManagerService.this::onBootScriptsDone,
                        BOOT_SCRIPTS_MS);
            }
        }, new IntentFilter(Intent.ACTION_BOOT_COMPLETED), null, mHandler);
        mHandler.post(() -> publishPaused(null));
        mHandler.post(this::applyAll);
        Settings.Secure.putStringForUser(mResolver, AxKernelManager.SETTING_DEVICE_PROFILE,
                mProfiles.start, UserHandle.USER_CURRENT);
        String deviceApps = mProfiles.appsToString();
        Settings.Secure.putStringForUser(mResolver, AxKernelManager.SETTING_DEVICE_APP_PROFILES,
                deviceApps.isEmpty() ? null : deviceApps, UserHandle.USER_CURRENT);
        mAppProfiles.setDeviceProfiles(deviceApps);
        mAppProfiles.start();
        PowerManager power = mContext.getSystemService(PowerManager.class);
        if (power != null) {
            power.addThermalStatusListener(command -> mHandler.post(command), this::onThermalStatus);
            mContext.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    updateBatterySaver(power);
                }
            }, new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), null, mHandler);
            mHandler.post(() -> updateBatterySaver(power));
        }
    }

    /** Keeps what is saved, but stops using it. Without anything saved it cannot be our fault. */
    private void turnOff() {
        synchronized (mLock) {
            if (isOff() || !hasSavedLocked()) return;
            Slog.w(TAG, "The device failed to start twice, the saved settings are not used");
            Settings.Secure.putIntForUser(mResolver, AxKernelManager.SETTING_OFF, 1,
                    UserHandle.USER_CURRENT);
            mTellTurnedOff = true;
        }
    }

    private boolean isOff() {
        return Settings.Secure.getIntForUser(mResolver, AxKernelManager.SETTING_OFF, 0,
                UserHandle.USER_CURRENT) == 1;
    }

    private boolean hasSavedLocked() {
        String profile = getSaved(AxKernelManager.SETTING_PROFILE);
        if (profile != null && !AxKernelManager.PROFILE_DEFAULT.equals(profile)) return true;
        if (!TextUtils.isEmpty(getSaved(AxKernelManager.SETTING_APP_PROFILES))) return true;
        for (String id : mControls.keySet()) {
            if (getSaved(id) != null) return true;
        }
        // zram controls may not be there yet
        return getSaved(AxKernelConfigLoader.ID_ZRAM_ALGORITHM) != null
                || getSaved(AxKernelConfigLoader.ID_ZRAM_SIZE) != null
                || getSaved(AxKernelConfigLoader.ID_SWAPPINESS) != null;
    }

    private String getSaved(String key) {
        return Settings.Secure.getStringForUser(mResolver, key, UserHandle.USER_CURRENT);
    }

    private void updateBatterySaver(PowerManager power) {
        boolean on = power.isPowerSaveMode();
        if (mBatterySaver == on) return;
        mBatterySaver = on;
        applyAll();
    }

    private void onThermalStatus(int status) {
        mHandler.removeCallbacks(mCooled);
        if (status >= PowerManager.THERMAL_STATUS_MODERATE) {
            setHot(true);
        } else if (mHot) {
            mHandler.postDelayed(mCooled, COOLED_MS);
        }
    }

    private void setHot(boolean hot) {
        if (mHot == hot) return;
        mHot = hot;
        applyAll();
    }

    /** Tells the settings page why the profile is not fully used, null when it is. */
    private void publishPaused(String reason) {
        Settings.Secure.putStringForUser(mResolver, AxKernelManager.SETTING_PAUSED, reason,
                UserHandle.USER_CURRENT);
    }

    /** Tells the user which profile is held back by the heat, null for none. */
    private void publishHeat(String profile) {
        tellParts(new Intent(AxKernelManager.ACTION_HEAT)
                .putExtra(AxKernelManager.EXTRA_HOT, profile != null)
                .putExtra(AxKernelManager.EXTRA_PROFILE, profile));
    }

    private void tellParts(Intent intent) {
        if (!mBootCompleted) return;
        mContext.sendBroadcastAsUser(intent.setPackage(PARTS_PACKAGE)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND), UserHandle.CURRENT);
    }

    /**
     * The scripts that run at the end of the boot set governors and schedulers after us: what they
     * chose is the real default, and what the user chose has to go in again.
     */
    private void onBootScriptsDone() {
        synchronized (mLock) {
            // zram is often set up by those scripts, so it was not there yet at systemReady
            ArrayList<KernelControlNode> found = new ArrayList<>();
            AxKernelConfigLoader.load(found, new AxKernelMetricsReader.Config(),
                    new AxKernelProfiles());
            for (KernelControlNode control : found) {
                if (mControls.putIfAbsent(control.id, control) == null) useFirstValue(control);
            }
            boolean firstTime = !SystemProperties.getBoolean(PROP_BOOT_DONE, false);
            for (KernelControlNode control : mControls.values()) {
                if (!control.isNamed() || control.configDefault) continue;
                if (control.isBootOnly()) {
                    // ax_zram_setup tells what was there before it changed anything
                    int before = control.valueOf(SystemProperties.get(PROP_BOOT_DEFAULT
                            + control.id.substring(SETTING_PREFIX.length())));
                    if (before >= 0) control.defaultValue = before;
                    continue;
                }
                // After a restart of the framework the nodes have what the user chose
                if (!firstTime) continue;
                int current = control.readValue();
                if (control.writtenValue == null || current != control.writtenValue) {
                    control.defaultValue = current;
                    SystemProperties.set(PROP_FIRST_VALUE + control.id,
                            control.toFileValue(current));
                }
            }
            SystemProperties.set(PROP_BOOT_DONE, "1");
        }
        mBootCompleted = true;
        if (mTellTurnedOff) tellParts(new Intent(AxKernelManager.ACTION_TURNED_OFF));
        String held;
        synchronized (mLock) {
            held = mHeldProfile;
        }
        // It may have been hot before the user could be told
        if (held != null) publishHeat(held);
        applyAll();
    }

    /** The default is what a node had the first time we saw it since the device booted. */
    private static void useFirstValue(KernelControlNode control) {
        if (!control.isNamed() || control.isBootOnly() || control.configDefault) return;
        String property = PROP_FIRST_VALUE + control.id;
        int first = control.valueOf(SystemProperties.get(property));
        if (first >= 0) {
            control.defaultValue = first;
        } else {
            SystemProperties.set(property, control.toFileValue(control.defaultValue));
        }
    }

    public List<AxKernelControl> getControls() {
        ArrayList<KernelControlNode> controls = getControlsList();
        ArrayList<AxKernelControl> snapshots = new ArrayList<>(controls.size());
        for (KernelControlNode control : controls) {
            AxKernelControl snapshot = control.snapshot(mResolver);
            if (snapshot != null) snapshots.add(snapshot);
        }
        return snapshots;
    }

    public boolean setControlValue(String id, int value) {
        if (TextUtils.isEmpty(id)) return false;
        long token = Binder.clearCallingIdentity();
        try {
            synchronized (mLock) {
                KernelControlNode control = mControls.get(id);
                if (control == null) return false;
                saveLocked(control, control.coerce(value));
                applyAllLocked();
                return true;
            }
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    public AxKernelMetrics getMetrics(long previousCpuActiveTimeTicks, long previousCpuTimeTicks) {
        long token = Binder.clearCallingIdentity();
        try {
            return mMetricsReader.query(previousCpuActiveTimeTicks, previousCpuTimeTicks);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void saveLocked(KernelControlNode control, int value) {
        if (control.isNamed()) {
            Settings.Secure.putStringForUser(mResolver, control.id, control.toFileValue(value),
                    UserHandle.USER_CURRENT);
            return;
        }
        Settings.Secure.putIntForUser(mResolver, control.id, value, UserHandle.USER_CURRENT);
        // The other limit follows when they would cross
        KernelControlNode companion = findCompanionNodeLocked(control, companionType(control.type));
        if (companion == null) return;
        int other = companion.getSavedValue(mResolver);
        if (isMaxFreq(control.type) ? value < other : value > other) {
            Settings.Secure.putIntForUser(mResolver, companion.id, companion.coerce(value),
                    UserHandle.USER_CURRENT);
        }
    }

    private static int companionType(int type) {
        switch (type) {
            case AxKernelControl.TYPE_CPU_MAX_FREQ: return AxKernelControl.TYPE_CPU_MIN_FREQ;
            case AxKernelControl.TYPE_CPU_MIN_FREQ: return AxKernelControl.TYPE_CPU_MAX_FREQ;
            case AxKernelControl.TYPE_GPU_MAX_FREQ: return AxKernelControl.TYPE_GPU_MIN_FREQ;
            default: return AxKernelControl.TYPE_GPU_MAX_FREQ;
        }
    }

    private void applyAll() {
        synchronized (mLock) {
            applyAllLocked();
        }
    }

    /** Brings every node to what the settings say. */
    /** Whether a governor or limits are saved, with or without a profile. */
    private boolean hasCustomLocked() {
        for (String limits : new String[] {AxKernelManager.SETTING_CPU_LIMITS,
                AxKernelManager.SETTING_GPU_LIMITS}) {
            if ("1".equals(getSaved(limits))) return true;
        }
        for (KernelControlNode control : mControls.values()) {
            if (control.type != AxKernelControl.TYPE_CPU_GOVERNOR) continue;
            int value = control.getSavedValue(mResolver);
            if (value != control.defaultValue && AxKernelProfiles.isGovernorAllowed(
                    control.toFileValue(value), true)) {
                return true;
            }
        }
        return false;
    }

    private void applyAllLocked() {
        boolean off = isOff();
        String chosen = off ? AxKernelManager.PROFILE_DEFAULT : mProfiles.resolve(
                mAppProfiles.current(), getSaved(AxKernelManager.SETTING_PROFILE),
                hasCustomLocked());
        String saver = mBatterySaver ? mProfiles.batterySaver : null;
        String profile = AxKernelProfiles.withBatterySaver(chosen, saver);
        boolean paused = !profile.equals(chosen);
        String held = null;
        boolean custom = AxKernelManager.PROFILE_CUSTOM.equals(profile);
        // Only what raises the speed is dropped: the limits of a custom profile keep it cooler
        boolean cool = !mHot || Settings.Secure.getIntForUser(mResolver,
                AxKernelManager.SETTING_HEAT_PROTECTION, 1, UserHandle.USER_CURRENT) == 0;
        if (!cool && AxKernelManager.PROFILE_PERFORMANCE.equals(profile)) {
            held = profile;
            profile = AxKernelManager.PROFILE_DEFAULT;
        }
        boolean raise = cool && saver == null;
        for (KernelControlNode control : mControls.values()) {
            if (isMinFreq(control.type)) {
                if (applyLimitsLocked(control, findCompanionNodeLocked(control,
                        companionType(control.type)), profile, raise)) {
                    held = profile;
                }
            } else if (control.isBootOnly()) {
                keepForBoot(control, off);
            } else if (control.isNamed()) {
                int value = off ? control.defaultValue : control.getSavedValue(mResolver);
                if (control.type == AxKernelControl.TYPE_CPU_GOVERNOR
                        && value != control.defaultValue) {
                    String governor = control.toFileValue(value);
                    if (!custom || !AxKernelProfiles.isGovernorAllowed(governor, raise)) {
                        if (custom && AxKernelProfiles.isGovernorAllowed(governor, true)) {
                            held = profile;
                        }
                        value = control.defaultValue;
                    }
                }
                // Leave a node alone that nobody changed: boot scripts may still set it
                boolean touched = control.writtenValue != null || control.configDefault
                        || value != control.defaultValue;
                if (touched && control.readValue() != value) tryWrite(control, value);
            }
        }
        paused |= held != null;
        String reason = !paused ? null : saver != null
                ? AxKernelManager.PAUSED_BATTERY_SAVER : AxKernelManager.PAUSED_HEAT;
        if (!Objects.equals(reason, mPaused)) {
            mPaused = reason;
            mHandler.post(() -> publishPaused(reason));
        }
        // No heat notification for what Battery Saver does anyway
        if (saver != null) held = null;
        if (!Objects.equals(held, mHeldProfile)) {
            mHeldProfile = held;
            String profileHeld = held;
            mHandler.post(() -> publishHeat(profileHeld));
        }
    }

    /** ax_zram_setup cannot read the settings, so what is saved is passed on in properties. */
    private void keepForBoot(KernelControlNode control, boolean off) {
        String saved = off ? null : getSaved(control.id);
        String value = saved != null && control.valueOf(saved) >= 0 ? saved
                : control.configDefault ? control.toFileValue(control.defaultValue) : EMPTY_STRING;
        String property = PROP_NEXT_BOOT + control.id.substring(SETTING_PREFIX.length());
        if (!value.equals(SystemProperties.get(property))) SystemProperties.set(property, value);
    }

    /** Returns whether a raised minimum was left out because it may not {@code raise} speeds. */
    private boolean applyLimitsLocked(KernelControlNode min, KernelControlNode max, String profile,
            boolean raise) {
        if (max == null) return false;
        boolean held = false;
        boolean cpu = min.type == AxKernelControl.TYPE_CPU_MIN_FREQ;
        int maxValue = max.defaultValue;
        int minValue = min.defaultValue;
        switch (profile) {
            case AxKernelManager.PROFILE_CUSTOM:
                if (Settings.Secure.getIntForUser(mResolver, cpu
                        ? AxKernelManager.SETTING_CPU_LIMITS : AxKernelManager.SETTING_GPU_LIMITS,
                        0, UserHandle.USER_CURRENT) != 0) {
                    maxValue = max.getSavedValue(mResolver);
                    minValue = min.getSavedValue(mResolver);
                    if (!raise && minValue > min.defaultValue) {
                        minValue = min.defaultValue;
                        held = true;
                    }
                }
                break;
            case AxKernelManager.PROFILE_POWER_SAVER:
                if (!cpu || isFastClusterLocked(max)) {
                    maxValue = AxKernelProfiles.atMost(max.availableValues,
                            cpu ? mProfiles.saverCpuMax : mProfiles.saverGpuMax);
                }
                break;
            case AxKernelManager.PROFILE_PERFORMANCE:
                if (mAppProfiles.isScreenOn()) {
                    minValue = AxKernelProfiles.atLeast(min.availableValues,
                            cpu ? mProfiles.performanceCpuMin : mProfiles.performanceGpuMin);
                }
                break;
            default:
                break;
        }
        minValue = Math.min(minValue, maxValue);
        // The kernel refuses a maximum below the minimum
        if (maxValue < min.readValue()) {
            applyLimit(min, minValue);
            applyLimit(max, maxValue);
        } else {
            applyLimit(max, maxValue);
            applyLimit(min, minValue);
        }
        return held;
    }

    private void applyLimit(KernelControlNode control, int value) {
        if (control.writtenValue == null && value == control.defaultValue) return;
        tryWrite(control, value);
        notifyPowerManager(control, value, value != control.defaultValue);
    }

    /** Not the slowest cluster, unless all are the same. */
    private boolean isFastClusterLocked(KernelControlNode max) {
        int lowest = max.defaultValue;
        int highest = max.defaultValue;
        for (KernelControlNode other : mControls.values()) {
            if (other.type != AxKernelControl.TYPE_CPU_MAX_FREQ) continue;
            lowest = Math.min(lowest, other.defaultValue);
            highest = Math.max(highest, other.defaultValue);
        }
        return max.defaultValue > lowest || lowest == highest;
    }

    private KernelControlNode findCompanionNodeLocked(KernelControlNode control, int targetType) {
        for (KernelControlNode other : mControls.values()) {
            if (other != control && other.type == targetType
                    && TextUtils.equals(other.group, control.group)) {
                return other;
            }
        }
        return null;
    }

    private void refreshControls() {
        long token = Binder.clearCallingIdentity();
        try {
            synchronized (mLock) {
                refreshControlsLocked();
            }
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void refreshControlsLocked() {
        ArrayList<KernelControlNode> controls = new ArrayList<>();
        AxKernelMetricsReader.Config metricsConfig = new AxKernelMetricsReader.Config();
        mProfiles = new AxKernelProfiles();
        AxKernelConfigLoader.load(controls, metricsConfig, mProfiles);
        mControls.clear();
        for (KernelControlNode control : controls) {
            if (control == null || TextUtils.isEmpty(control.id)) continue;
            mControls.put(control.id, control);
            useFirstValue(control);
        }
        mMetricsReader.setConfig(metricsConfig);
        publishMetadata(controls);
    }

    private void notifyPowerManager(KernelControlNode control, int value, boolean isOverride) {
        if (control == null || TextUtils.isEmpty(control.path)) return;
        PowerManagerInternal pmi = LocalServices.getService(PowerManagerInternal.class);
        if (pmi == null) return;
        if (!isOverride) {
            pmi.clearNodeCeiling(control.path);
            return;
        }
        long rawValue = parseRawValue(control, value);
        long maxCeiling = isMaxFreq(control.type) ? rawValue : 0L;
        long minFloor = isMinFreq(control.type) ? rawValue : 0L;
        pmi.setNodeCeiling(control.path, maxCeiling, minFloor);
    }

    private static long parseRawValue(KernelControlNode control, int value) {
        String fileVal = control.toFileValue(value);
        try {
            return Long.parseLong(fileVal);
        } catch (NumberFormatException e) {
            return value;
        }
    }

    private static boolean isMaxFreq(int type) {
        return type == AxKernelControl.TYPE_CPU_MAX_FREQ || type == AxKernelControl.TYPE_GPU_MAX_FREQ;
    }

    private static boolean isMinFreq(int type) {
        return type == AxKernelControl.TYPE_CPU_MIN_FREQ || type == AxKernelControl.TYPE_GPU_MIN_FREQ;
    }

    private static void tryWrite(KernelControlNode control, int value) {
        try {
            control.writeValue(value);
        } catch (IOException | IllegalArgumentException e) {
            Slog.w(TAG, "Failed to write " + control.id, e);
        }
    }

    private ArrayList<KernelControlNode> getControlsList() {
        long token = Binder.clearCallingIdentity();
        try {
            return fetchControlsList();
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private ArrayList<KernelControlNode> fetchControlsList() {
        synchronized (mLock) {
            return new ArrayList<>(mControls.values());
        }
    }

    private void publishMetadata(ArrayList<KernelControlNode> controls) {
        LinkedHashMap<String, int[]> cpuFreqs = new LinkedHashMap<>();
        int[] gpuFreqs = null;
        for (KernelControlNode control : controls) {
            if (control.type == AxKernelControl.TYPE_CPU_MIN_FREQ) {
                cpuFreqs.put(control.group, control.availableValues);
            } else if (control.type == AxKernelControl.TYPE_GPU_MIN_FREQ) {
                gpuFreqs = control.availableValues;
            }
        }
        int totalClusters = cpuFreqs.size();
        Settings.Secure.putIntForUser(mResolver, SETTING_CPU_CLUSTER_COUNT, totalClusters, UserHandle.USER_CURRENT);
        int i = 0;
        for (Map.Entry<String, int[]> entry : cpuFreqs.entrySet()) {
            String joined = join(entry.getValue());
            Settings.Secure.putStringForUser(mResolver, SETTING_CPU_CLUSTER_PREFIX + i + SETTING_CPU_CLUSTER_SUFFIX, joined, UserHandle.USER_CURRENT);
            int[] groupCores = AxKernelUtils.parseCpuIds(entry.getKey());
            if (groupCores.length > 0) {
                Settings.Secure.putStringForUser(
                        mResolver,
                        SETTING_CPU_CLUSTER_PREFIX + i + SETTING_CPU_CLUSTER_CORES_SUFFIX,
                        joinCsv(groupCores),
                        UserHandle.USER_CURRENT);
            }
            saveClusterFreqs(i, totalClusters, joined);
            i++;
        }
        if (gpuFreqs != null) {
            Settings.Secure.putStringForUser(mResolver, SETTING_GPU_FREQS, join(gpuFreqs), UserHandle.USER_CURRENT);
        }
    }

    private static String joinCsv(int[] values) {
        if (values == null || values.length == 0) return EMPTY_STRING;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(values[i]);
        }
        return sb.toString();
    }

    private void saveClusterFreqs(int index, int totalClusters, String joined) {
        if (index == INDEX_SMALL_CLUSTER) {
            Settings.Secure.putStringForUser(mResolver, SETTING_CPU_SMALL_FREQS, joined, UserHandle.USER_CURRENT);
        }
        if (index == INDEX_BIG_CLUSTER) {
            Settings.Secure.putStringForUser(mResolver, SETTING_CPU_BIG_FREQS, joined, UserHandle.USER_CURRENT);
        }
        if (index == totalClusters - 1) {
            Settings.Secure.putStringForUser(mResolver, SETTING_CPU_PRIME_FREQS, joined, UserHandle.USER_CURRENT);
        }
    }

    private static String join(int[] values) {
        if (values == null || values.length == 0) return EMPTY_STRING;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(DELIMITER_SPACE);
            sb.append(values[i]);
        }
        return sb.toString();
    }

    private final class SettingsObserver extends ContentObserver {
        SettingsObserver(Handler handler) {
            super(handler);
        }

        @Override
        public void onChange(boolean selfChange, Uri uri) {
            String key = uri == null ? null : uri.getLastPathSegment();
            if (key == null) return;
            if (AxKernelManager.SETTING_APP_PROFILES.equals(key)) mAppProfiles.reload();
            synchronized (mLock) {
                if (key.startsWith(SETTING_PREFIX) || mControls.containsKey(key)) applyAllLocked();
            }
        }
    }
}
