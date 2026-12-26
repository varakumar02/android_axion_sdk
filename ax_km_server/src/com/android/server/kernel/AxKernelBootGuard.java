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

import android.os.SystemProperties;

/** Counts the boots that did not end well, to find out that a saved setting breaks the device. */
final class AxKernelBootGuard {
    /** How long a device has to run for its boot to count as a good one. */
    static final long GOOD_MS = 120_000;
    private static final int MAX_FAILED = 2;
    private static final String PROP_FAILED = "persist.sys.ax_km.failed_boots";
    // Gone after a reboot, but not when only the framework restarts
    private static final String PROP_COUNTED = "sys.ax_km.boot_counted";

    private AxKernelBootGuard() {
    }

    /**
     * To be called before anything is applied. This boot counts as failed until {@link #onGood}.
     * Returns whether the last ones failed, so nothing should be applied.
     */
    static boolean onBoot() {
        if (SystemProperties.getBoolean(PROP_COUNTED, false)) return false;
        SystemProperties.set(PROP_COUNTED, "1");
        int failed = SystemProperties.getInt(PROP_FAILED, 0);
        boolean tooMany = failed >= MAX_FAILED;
        SystemProperties.set(PROP_FAILED, Integer.toString(tooMany ? 1 : failed + 1));
        return tooMany;
    }

    /** The device ran long enough, or is shut down properly. */
    static void onGood() {
        SystemProperties.set(PROP_FAILED, "0");
    }
}
