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

import android.content.ContentResolver;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Slog;

import com.android.internal.kernel.AxKernelControl;

import java.io.File;
import java.io.IOException;
import java.util.Objects;

final class KernelControlNode {
    final String id;
    final String group;
    final int type;
    final String path;
    final String[] morePaths;
    int defaultValue;
    /** The default comes from the config, not from what the device booted with. */
    boolean configDefault;
    /** The last value written here, or null. */
    Integer writtenValue;
    final int[] availableValues;
    final String[] valueLabels;
    final String[] writeValues;

    KernelControlNode(String id, String group, int type, String path, int defaultValue, int[] availableValues) {
        this(id, group, type, path, defaultValue, availableValues, new String[0], new String[0]);
    }

    KernelControlNode(String id, String group, int type, String path, int defaultValue,
            int[] availableValues, String[] valueLabels, String[] writeValues) {
        this(id, group, type, path, defaultValue, availableValues, valueLabels, writeValues,
                new String[0]);
    }

    /** {@code morePaths} get the same value as {@code path}. */
    KernelControlNode(String id, String group, int type, String path, int defaultValue,
            int[] availableValues, String[] valueLabels, String[] writeValues, String[] morePaths) {
        this.id = Objects.requireNonNull(id, "Control id must not be null");
        this.group = TextUtils.isEmpty(group) ? "Default" : group;
        this.type = type;
        this.path = Objects.requireNonNull(path, "Path must not be null");
        this.defaultValue = defaultValue;
        this.availableValues = availableValues != null ? availableValues : new int[0];
        this.valueLabels = valueLabels != null ? valueLabels : new String[0];
        this.writeValues = writeValues != null ? writeValues : new String[0];
        this.morePaths = morePaths;
    }

    boolean canUse() {
        return !TextUtils.isEmpty(path) && new File(path).exists();
    }

    int coerce(int value) {
        if (availableValues.length == 0) return value;
        for (int val : availableValues) {
            if (val == value) return value;
        }
        if (value >= 10_000_000) {
            int khz = value / 1000;
            for (int val : availableValues) {
                if (val == khz) return khz;
            }
        }
        return defaultValue;
    }

    String toFileValue(int value) {
        for (int i = 0; i < availableValues.length && i < writeValues.length; i++) {
            if (availableValues[i] == value) return writeValues[i];
        }
        return Integer.toString(value);
    }

    void writeValue(int value) throws IOException {
        String text = toFileValue(value);
        AxKernelUtils.write(path, text);
        for (String more : morePaths) {
            AxKernelUtils.write(more, text);
        }
        writtenValue = value;
    }

    /** Whether the value is one of a list of names, like a governor. */
    boolean isNamed() {
        return type == AxKernelControl.TYPE_CPU_GOVERNOR
                || type == AxKernelControl.TYPE_IO_SCHEDULER
                || type == AxKernelControl.TYPE_TCP_CONGESTION
                || type == AxKernelControl.TYPE_SWAPPINESS
                || isBootOnly();
    }

    /** zram can only change while it is empty: ax_zram_setup does it at boot. */
    boolean isBootOnly() {
        return type == AxKernelControl.TYPE_ZRAM_ALGORITHM
                || type == AxKernelControl.TYPE_ZRAM_SIZE;
    }

    /** Takes a name from the config as the default, when the kernel has it. */
    void setConfigDefault(String name) {
        if (!isNamed() || TextUtils.isEmpty(name)) return;
        int value = valueOf(name);
        if (value < 0) {
            Slog.w("AxKernelManager", id + ": this kernel has no " + name);
            return;
        }
        defaultValue = value;
        configDefault = true;
    }

    /** The value of a name, or -1. */
    int valueOf(String name) {
        for (int i = 0; i < writeValues.length && i < availableValues.length; i++) {
            if (writeValues[i].equals(name)) return availableValues[i];
        }
        return -1;
    }

    AxKernelControl snapshot(ContentResolver resolver) {
        if (!canUse() || TextUtils.isEmpty(id)) return null;
        // Names come from the kernel, boot scripts may have changed them. Limits come from the
        // settings: the power HAL moves the minimum in the kernel all the time while it boosts.
        int current = isNamed() ? readValue() : getSavedValue(resolver);
        return new AxKernelControl(id, group, type, current, defaultValue, availableValues, valueLabels);
    }

    int getSavedValue(ContentResolver resolver) {
        if (TextUtils.isEmpty(id)) {
            return defaultValue;
        }
        if (isNamed()) {
            String name = Settings.Secure.getStringForUser(resolver, id, UserHandle.USER_CURRENT);
            int named = valueOf(name);
            // Earlier versions saved the position in the list
            if (named < 0 && name != null) named = AxKernelUtils.extractNumber(name);
            return named >= 0 ? coerce(named) : defaultValue;
        }
        int saved = Settings.Secure.getIntForUser(resolver, id, Integer.MIN_VALUE, UserHandle.USER_CURRENT);
        if (saved != Integer.MIN_VALUE) return coerce(saved);
        if (id.startsWith("axion_")) {
            String alias = id.replace("axion_", "little_");
            saved = Settings.Secure.getIntForUser(resolver, alias, Integer.MIN_VALUE, UserHandle.USER_CURRENT);
            if (saved != Integer.MIN_VALUE) return coerce(saved);
        } else if (id.startsWith("little_")) {
            String alias = id.replace("little_", "axion_");
            saved = Settings.Secure.getIntForUser(resolver, alias, Integer.MIN_VALUE, UserHandle.USER_CURRENT);
            if (saved != Integer.MIN_VALUE) return coerce(saved);
        }
        return defaultValue;
    }

    int readValue() {
        String val = type == AxKernelControl.TYPE_ZRAM_SIZE
                ? Long.toString(AxKernelUtils.readSysfsLong(path, 0) >> 20)
                : AxKernelUtils.selected(AxKernelUtils.readSysfsString(path));
        for (int i = 0; i < writeValues.length && i < availableValues.length; i++) {
            if (writeValues[i].equals(val)) return availableValues[i];
        }
        return AxKernelUtils.readSysfsInt(path, defaultValue);
    }
}
