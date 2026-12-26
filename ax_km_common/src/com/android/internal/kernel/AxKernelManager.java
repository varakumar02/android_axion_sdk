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
package com.android.internal.kernel;

import android.annotation.NonNull;
import android.app.ActivityManager;
import android.os.RemoteException;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** @hide */
public final class AxKernelManager {

    /**
     * Secure settings read by the service, which applies every change. A control is saved under its
     * own id: a frequency as a number, the others by name. No saved value means the default.
     */
    public static final String SETTING_PROFILE = "ax_km_profile";
    /** 1: the saved CPU frequency limits are used. Otherwise, also when not set: the defaults. */
    public static final String SETTING_CPU_LIMITS = "ax_km_cpu_limits";
    /** 1: the saved GPU frequency limits are used. Otherwise, also when not set: the defaults. */
    public static final String SETTING_GPU_LIMITS = "ax_km_gpu_limits";
    /** "package=profile", separated by ';'. Not set: the ones of the device. Empty: none. */
    public static final String SETTING_APP_PROFILES = "ax_km_app_profiles";
    /** Written by the service: the profile until the user picks one. */
    public static final String SETTING_DEVICE_PROFILE = "ax_km_device_profile";
    /** Written by the service: the app profiles of the device config, in the same format. */
    public static final String SETTING_DEVICE_APP_PROFILES = "ax_km_device_app_profiles";

    /** 0: raised speeds stay while the device is hot. Otherwise, also when not set: they are paused. */
    public static final String SETTING_HEAT_PROTECTION = "ax_km_heat_protection";
    /** Written by the service: why the chosen profile is not fully used right now, or not set. */
    public static final String SETTING_PAUSED = "ax_km_paused";
    public static final String PAUSED_HEAT = "heat";
    public static final String PAUSED_BATTERY_SAVER = "battery_saver";

    /**
     * 1: nothing that is saved is applied, because the device failed to start with it. Written by
     * the service; the user sets it back.
     */
    public static final String SETTING_OFF = "ax_km_off";

    /** Sent to Axion Parts after a start for which the service set {@link #SETTING_OFF}. */
    public static final String ACTION_TURNED_OFF =
            "com.android.axion.axionparts.action.KERNEL_TURNED_OFF";
    /** Sent to Axion Parts when raised speeds are paused or allowed again. */
    public static final String ACTION_HEAT = "com.android.axion.axionparts.action.KERNEL_HEAT";
    public static final String EXTRA_HOT = "hot";
    /** The profile that is held back. */
    public static final String EXTRA_PROFILE = "profile";

    /** The device as it starts, nothing is changed. */
    public static final String PROFILE_DEFAULT = "default";
    /** Lower top speed for the fast clusters and the GPU. */
    public static final String PROFILE_POWER_SAVER = "power_saver";
    /** Higher minimum speed while the screen is on. */
    public static final String PROFILE_PERFORMANCE = "performance";
    /** The saved governors and limits. */
    public static final String PROFILE_CUSTOM = "custom";

    public AxKernelManager() {}

    @NonNull
    public static List<AxKernelControl> getControls() {
        try {
            List<AxKernelControl> controls = ActivityManager.getService().getAxKernelControls();
            return controls != null ? controls : Collections.emptyList();
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public static boolean setControlValue(@NonNull String id, int value) {
        try {
            return ActivityManager.getService().setAxKernelControlValue(Objects.requireNonNull(id), value);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @NonNull
    public static AxKernelMetrics getMetrics() {
        return getMetrics(AxKernelMetrics.CPU_TIME_UNAVAILABLE_TICKS, AxKernelMetrics.CPU_TIME_UNAVAILABLE_TICKS);
    }

    @NonNull
    public static AxKernelMetrics getMetrics(long previousCpuActiveTimeTicks, long previousCpuTimeTicks) {
        try {
            AxKernelMetrics metrics = ActivityManager.getService().getAxKernelMetrics(
                    previousCpuActiveTimeTicks, previousCpuTimeTicks);
            return Objects.requireNonNull(metrics);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }
}
