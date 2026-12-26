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

import android.os.SystemClock;
import android.os.SystemProperties;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Has init write the nodes that belong to root. The I/O scheduler creates its files again on every
 * change, so handing them to system_server once at boot would not last. init only knows the few
 * places in init.axion.kernel_manager.rc, and only system_server may set these properties.
 */
final class AxKernelInitWriter {
    private static final String PROP_DEVICE = "sys.ax_km.device";
    private static final String PROP_VALUE = "sys.ax_km.value";
    private static final String PROP_APPLY = "sys.ax_km.apply";
    private static final String DONE = "done";

    private static final String TCP_CONGESTION = "/proc/sys/net/ipv4/tcp_congestion_control";
    private static final String SWAPPINESS = "/proc/sys/vm/swappiness";
    private static final Pattern IO_SCHEDULER =
            Pattern.compile("/sys/block/([a-z0-9]+)/queue/scheduler");
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9_-]+");

    private static final long TIMEOUT_MS = 1000;

    private AxKernelInitWriter() {
    }

    /** Returns once init is done. False for any other node, or when init does not answer. */
    static synchronized boolean write(String path, String value) {
        if (!VALUE.matcher(value).matches()) return false;
        Matcher m;
        if (TCP_CONGESTION.equals(path)) {
            return apply("tcp_congestion", "", value);
        } else if (SWAPPINESS.equals(path)) {
            return apply("swappiness", "", value);
        } else if ((m = IO_SCHEDULER.matcher(path)).matches()) {
            return apply("io_scheduler", m.group(1), value);
        }
        return false;
    }

    private static boolean apply(String action, String device, String value) {
        SystemProperties.set(PROP_DEVICE, device);
        SystemProperties.set(PROP_VALUE, value);
        SystemProperties.set(PROP_APPLY, action);
        long end = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < end) {
            if (DONE.equals(SystemProperties.get(PROP_APPLY))) return true;
            SystemClock.sleep(10);
        }
        return false;
    }
}
