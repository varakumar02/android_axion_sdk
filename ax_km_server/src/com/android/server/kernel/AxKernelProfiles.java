/*
 * Copyright (C) 2026 AxionOS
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

import com.android.internal.kernel.AxKernelManager;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the profiles do: limits in percent of the highest speed, on the governor the device starts
 * with. So they work the same whichever governors a kernel has.
 */
final class AxKernelProfiles {
    // ponytail: starting values, not measured yet; a device sets its own in the config
    int saverCpuMax = 70;
    int saverGpuMax = 60;
    int performanceCpuMin = 50;
    int performanceGpuMin = 50;
    /** What runs until the user picks a profile. */
    String start = AxKernelManager.PROFILE_DEFAULT;
    /** What Battery Saver turns the profile into, or null when it changes nothing. */
    String batterySaver = AxKernelManager.PROFILE_DEFAULT;

    /** A config may use the name the user sees. */
    private static String toId(String profile) {
        return "balanced".equals(profile) ? AxKernelManager.PROFILE_DEFAULT : profile;
    }

    /** Anything but the names known here leaves what is there. */
    void configureStart(String name) {
        String profile = toId(name);
        if (isKnown(profile) && !AxKernelManager.PROFILE_CUSTOM.equals(profile)) start = profile;
    }

    /** Anything but the names known here leaves what is there. */
    void configureBatterySaver(String name) {
        String profile = toId(name);
        if ("none".equals(profile)) {
            batterySaver = null;
        } else if (AxKernelManager.PROFILE_DEFAULT.equals(profile)
                || AxKernelManager.PROFILE_POWER_SAVER.equals(profile)) {
            batterySaver = profile;
        }
    }

    /**
     * The profile to run while Battery Saver is on. The default one only replaces performance: the
     * limits of the others may be lower, and Battery Saver must not make a device faster.
     */
    static String withBatterySaver(String profile, String saver) {
        if (AxKernelManager.PROFILE_POWER_SAVER.equals(saver)) return saver;
        return saver != null && AxKernelManager.PROFILE_PERFORMANCE.equals(profile)
                ? AxKernelManager.PROFILE_DEFAULT : profile;
    }

    /** Values of the config; anything that is not 1 to 100 leaves what is there. */
    void configure(String profile, String cpuMax, String gpuMax, String cpuMin, String gpuMin) {
        if (AxKernelManager.PROFILE_POWER_SAVER.equals(profile)) {
            saverCpuMax = percent(cpuMax, saverCpuMax);
            saverGpuMax = percent(gpuMax, saverGpuMax);
        } else if (AxKernelManager.PROFILE_PERFORMANCE.equals(profile)) {
            performanceCpuMin = percent(cpuMin, performanceCpuMin);
            performanceGpuMin = percent(gpuMin, performanceGpuMin);
        }
    }

    private static int percent(String text, int other) {
        int value = AxKernelUtils.extractNumber(text);
        return value >= 1 && value <= 100 ? value : other;
    }

    /** Profile per package, from the config of the device. */
    final Map<String, String> apps = new LinkedHashMap<>();

    /** {@code packages} is separated by commas. The first config that names an app decides. */
    void addApps(String name, String packages) {
        String profile = toId(name);
        if (packages == null || !isKnown(profile)) return;
        for (String app : packages.split(",")) {
            if (!app.isBlank()) apps.putIfAbsent(app.trim(), profile);
        }
    }

    /** The {@link #apps} in the format of the setting. */
    String appsToString() {
        StringBuilder out = new StringBuilder();
        apps.forEach((name, profile) -> out.append(out.length() > 0 ? ";" : "")
                .append(name).append('=').append(profile));
        return out.toString();
    }

    /**
     * What an app of ax_perf_thermal.xml gets. That file limits the CPU step by step while the
     * device warms up: no limit at the first step means the app needs speed, and a limit at one of
     * the first steps, while it is still cool, means it should save power. Null for the others.
     */
    static String fromThermalConfig(String scene, int firstLevel, int cpuLimit) {
        if ("game".equals(scene) || cpuLimit == 0) return AxKernelManager.PROFILE_PERFORMANCE;
        return cpuLimit > 0 && firstLevel <= 4 ? AxKernelManager.PROFILE_POWER_SAVER : null;
    }

    /**
     * The profile to run: the one of the app in front, then the chosen one, then {@link #start}.
     * Names this version does not know, like the governors of earlier ones, are skipped.
     */
    String resolve(String app, String chosen, boolean hasCustom) {
        if (isKnown(app)) return app;
        // Governors and limits saved before there were profiles stay in use
        if (chosen == null && hasCustom) return AxKernelManager.PROFILE_CUSTOM;
        return isKnown(chosen) ? chosen : start;
    }

    private static boolean isKnown(String profile) {
        return AxKernelManager.PROFILE_DEFAULT.equals(profile)
                || AxKernelManager.PROFILE_POWER_SAVER.equals(profile)
                || AxKernelManager.PROFILE_PERFORMANCE.equals(profile)
                || AxKernelManager.PROFILE_CUSTOM.equals(profile);
    }

    /**
     * Whether the custom profile may use a governor. powersave stays at the lowest speed whatever
     * the load is, which makes a device unusable; performance stays at the highest one.
     */
    static boolean isGovernorAllowed(String governor, boolean raise) {
        return !"powersave".equals(governor) && (raise || !"performance".equals(governor));
    }

    /** The highest speed that is no more than this share of the top one. {@code speeds} go up. */
    static int atMost(int[] speeds, int percent) {
        int out = speeds[0];
        for (int speed : speeds) {
            if (speed * 100L <= (long) speeds[speeds.length - 1] * percent) out = speed;
        }
        return out;
    }

    /** The lowest speed that is at least this share of the top one. */
    static int atLeast(int[] speeds, int percent) {
        for (int speed : speeds) {
            if (speed * 100L >= (long) speeds[speeds.length - 1] * percent) return speed;
        }
        return speeds[speeds.length - 1];
    }
}
