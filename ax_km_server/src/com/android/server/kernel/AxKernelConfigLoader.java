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

import android.os.Environment;
import android.os.Process;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.Slog;
import android.util.Xml;

import com.android.internal.kernel.AxKernelControl;
import com.android.modules.utils.TypedXmlPullParser;
import com.android.server.kernel.AxKernelMetricsReader;
import com.android.server.kernel.AxKernelUtils;
import com.android.server.kernel.KernelControlNode;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

final class AxKernelConfigLoader {
    private static final String TAG = "AxKernelConfigLoader";
    private static final String CONFIG_NAME = "ax_kernel_manager.xml";
    private static final String THERMAL_CONFIG_NAME = "ax_perf_thermal.xml";
    private static final String DIR_ODM_ETC = "/odm/etc";
    private static final String DIR_SYSTEM_ETC = "/system/etc";
    private static final String SUBDIR_ETC = "etc";

    private static final String DIR_SYS_CPU = "/sys/devices/system/cpu";
    private static final String DIR_CPUFREQ = "/sys/devices/system/cpu/cpufreq";
    private static final String DIR_KGSL = "/sys/class/kgsl/kgsl-3d0";
    private static final String DIR_DEVFREQ = "/sys/class/devfreq";
    private static final String DIR_BLOCK = "/sys/block";
    private static final String DIR_IPV4 = "/proc/sys/net/ipv4";
    private static final String DIR_ZRAM = "/sys/block/zram0";
    private static final String FILE_SWAPPINESS = "/proc/sys/vm/swappiness";
    private static final int[] ZRAM_SIZES_GB = { 1, 2, 3, 4, 6, 8, 12, 16 };
    private static final String REGEX_DISK = "sd[a-z]+|mmcblk0|nvme[0-9]+n[0-9]+";

    private static final String NODE_CPUFREQ = "cpufreq";
    private static final String NODE_POLICY_PREFIX = "policy";

    private static final String NODE_SCALING_MIN_FREQ = "scaling_min_freq";
    private static final String NODE_SCALING_MAX_FREQ = "scaling_max_freq";
    private static final String NODE_SCALING_CUR_FREQ = "scaling_cur_freq";
    private static final String NODE_CPUINFO_CUR_FREQ = "cpuinfo_cur_freq";
    private static final String NODE_CPUINFO_MIN_FREQ = "cpuinfo_min_freq";
    private static final String NODE_CPUINFO_MAX_FREQ = "cpuinfo_max_freq";
    private static final String NODE_SCALING_AVAIL_FREQS = "scaling_available_frequencies";
    private static final String NODE_SCALING_BOOST_FREQS = "scaling_boost_frequencies";
    private static final String NODE_SCALING_GOVERNOR = "scaling_governor";
    private static final String NODE_SCALING_AVAIL_GOVERNORS = "scaling_available_governors";
    private static final String NODE_AFFECTED_CPUS = "affected_cpus";
    private static final String NODE_RELATED_CPUS = "related_cpus";

    private static final String NODE_DEVFREQ_CUR_FREQ = "devfreq/cur_freq";
    private static final String NODE_DEVFREQ_MAX_FREQ = "devfreq/max_freq";
    private static final String NODE_DEVFREQ_MIN_FREQ = "devfreq/min_freq";
    private static final String NODE_DEVFREQ_AVAIL_FREQS = "devfreq/available_frequencies";
    private static final String NODE_KGSL_GPUCLK = "gpuclk";
    private static final String NODE_KGSL_MAX_GPUCLK = "max_gpuclk";
    private static final String NODE_KGSL_MIN_GPUCLK = "min_gpuclk";
    private static final String NODE_KGSL_AVAIL_FREQS = "gpu_available_frequencies";
    private static final String NODE_KGSL_BUSY = "gpubusy";
    private static final String NODE_LOAD = "load";
    private static final String NODE_CUR_FREQ = "cur_freq";
    private static final String NODE_MAX_FREQ = "max_freq";
    private static final String NODE_MIN_FREQ = "min_freq";
    private static final String NODE_AVAILABLE_FREQUENCIES = "available_frequencies";

    private static final String KEYWORD_GPU = "gpu";
    private static final String KEYWORD_MALI = "mali";
    private static final String KEYWORD_KGSL = "kgsl";

    private static final String TAG_CPU = "cpu";
    private static final String TAG_GPU = "gpu";
    private static final String TAG_IO_SCHEDULER = "io-scheduler";
    private static final String TAG_TCP_CONGESTION = "tcp-congestion";
    private static final String TAG_ZRAM = "zram";
    private static final String TAG_PROFILE = "profile";
    private static final String TAG_DEFAULT_PROFILE = "default-profile";
    private static final String TAG_BATTERY_SAVER = "battery-saver";
    private static final String TAG_APP = "app";
    private static final String ATTR_PACKAGES = "pkgs";

    private static final String ATTR_ID = "id";
    private static final String ATTR_DISKS = "disks";
    private static final String ATTR_ENABLED = "enabled";
    private static final String ATTR_DEFAULT = "default";
    private static final String ATTR_GROUP = "group";
    private static final String ATTR_MIN_NODE = "minNode";
    private static final String ATTR_MAX_NODE = "maxNode";
    private static final String ATTR_CUR_FREQ_PATH = "curFreqPath";
    private static final String ATTR_AVAILABLE_PATH = "availablePath";
    private static final String ATTR_GOVERNOR_NODE = "governorNode";
    private static final String ATTR_GOVERNOR_AVAIL_PATH = "governorAvailablePath";
    private static final String ATTR_BUSY_PATH = "busyPath";
    private static final String ATTR_CPU_IDS = "cpuIds";
    private static final String ATTR_NODE = "node";
    private static final String ATTR_CURRENT_NODE = "currentNode";
    private static final String ATTR_USAGE_NODE = "usageNode";
    private static final String ATTR_VALUES = "values";
    private static final String ATTR_FREQ_MULTIPLIER = "frequencyMultiplier";
    private static final String ATTR_NAME = "name";
    private static final String ATTR_PATH = "path";
    private static final String ATTR_CPU = "cpu";

    private static final String GROUP_GPU = "GPU";
    private static final String GROUP_STORAGE = "Storage";
    private static final String GROUP_NETWORK = "Network";
    private static final String GROUP_MEMORY = "Memory";
    private static final String GROUP_CPU_PREFIX = "CPU (";
    private static final String GROUP_CPU_SUFFIX = ")";

    private static final String SUFFIX_MIN_FREQ = "_min_freq";
    private static final String SUFFIX_MAX_FREQ = "_max_freq";
    private static final String SUFFIX_GOVERNOR = "_governor";
    private static final String ID_POLICY_PREFIX = "policy";
    static final String ID_IO_SCHEDULER = "ax_km_io_scheduler";
    static final String ID_TCP_CONGESTION = "ax_km_tcp_congestion";
    static final String ID_ZRAM_ALGORITHM = "ax_km_zram_algorithm";
    static final String ID_ZRAM_SIZE = "ax_km_zram_size_mb";
    static final String ID_SWAPPINESS = "ax_km_swappiness";
    private static final String ID_GPU_MIN_FREQ = "axion_gpu_min_freq";
    private static final String ID_GPU_MAX_FREQ = "axion_gpu_max_freq";

    private static final int DEFAULT_VALUE_ZERO = 0;
    private static final long MULTIPLIER_CPU_HZ = 1000L;
    private static final long MULTIPLIER_DIRECT = 1L;

    private static final File[] CONFIG_FILES = {
            new File(DIR_ODM_ETC, CONFIG_NAME),
            Environment.buildPath(Environment.getVendorDirectory(), SUBDIR_ETC, CONFIG_NAME),
            Environment.buildPath(Environment.getSystemExtDirectory(), SUBDIR_ETC, CONFIG_NAME),
            new File(DIR_SYSTEM_ETC, CONFIG_NAME),
    };

    private AxKernelConfigLoader() {
    }

    /** The optional tags for what is otherwise found without a config. */
    private static final class Options {
        /** Disks of the I/O scheduler, as a regular expression. */
        String disks = REGEX_DISK;
        /** Tags with {@code enabled="false"}. */
        final Set<String> hidden = new ArraySet<>();
        /** Defaults of the device by control id, in place of what it boots with. */
        final Map<String, String> defaults = new ArrayMap<>();
        /** The governor all clusters start with. */
        String governor;
        AxKernelProfiles profiles;
    }

    static void load(ArrayList<KernelControlNode> controls,
            AxKernelMetricsReader.Config metricsConfig, AxKernelProfiles profiles) {
        Options options = new Options();
        options.profiles = profiles;
        for (File file : CONFIG_FILES) {
            if (file.isFile()) {
                parseConfigFile(file, controls, metricsConfig, options);
                if (hasCpuControls(controls) || hasGpuControls(controls)) {
                    break;
                }
            }
        }
        addThermalApps(profiles);
        if (!hasCpuControls(controls)) {
            findCpuFallback(controls, metricsConfig);
        }
        if (!hasGpuControls(controls)) {
            findGpuFallback(controls, metricsConfig);
        }
        if (!options.hidden.contains(TAG_IO_SCHEDULER)) findIoScheduler(controls, options.disks);
        if (!options.hidden.contains(TAG_TCP_CONGESTION)) findTcpCongestion(controls);
        if (!options.hidden.contains(TAG_ZRAM)) findZram(controls, options.defaults);
        for (KernelControlNode control : controls) {
            control.setConfigDefault(control.type == AxKernelControl.TYPE_CPU_GOVERNOR
                    ? options.governor : options.defaults.get(control.id));
        }
        // Without a readable value there is no way back, so it is not offered
        controls.removeIf(control -> control.isNamed() && control.defaultValue < 0);
    }

    /** The apps of ax_perf_thermal.xml, which has lists of them but no profiles. */
    private static void addThermalApps(AxKernelProfiles profiles) {
        for (File config : CONFIG_FILES) {
            File file = new File(config.getParentFile(), THERMAL_CONFIG_NAME);
            if (!file.isFile()) continue;
            try (FileInputStream stream = new FileInputStream(file)) {
                readThermalApps(Xml.resolvePullParser(stream), profiles);
            } catch (IOException | XmlPullParserException e) {
                Slog.w(TAG, "Failed to read " + file, e);
            }
            return;
        }
    }

    private static void readThermalApps(XmlPullParser parser, AxKernelProfiles profiles)
            throws IOException, XmlPullParserException {
        String packages = null;
        String scene = null;
        int level = 0;
        int firstLevel = 0;
        int cpuLimit = -1;
        int event;
        while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
            String tag = parser.getName();
            if (event == XmlPullParser.END_TAG && TAG_APP.equals(tag)) {
                profiles.addApps(AxKernelProfiles.fromThermalConfig(scene, firstLevel, cpuLimit),
                        packages);
                packages = null;
            }
            if (event != XmlPullParser.START_TAG) continue;
            if (TAG_APP.equals(tag)) {
                packages = parser.getAttributeValue(null, ATTR_PACKAGES);
                scene = parser.getAttributeValue(null, "scene");
                cpuLimit = -1;
            } else if (packages != null && "level".equals(tag)) {
                level = AxKernelUtils.extractNumber(parser.getAttributeValue(null, ATTR_ID));
            } else if (packages != null && cpuLimit < 0 && "action".equals(tag)
                    && TAG_CPU.equals(parser.getAttributeValue(null, "unit"))) {
                firstLevel = level;
                cpuLimit = AxKernelUtils.extractNumber(parser.getAttributeValue(null, "status"));
            }
        }
    }

    /** Only when the device swaps to zram. */
    private static void findZram(ArrayList<KernelControlNode> controls,
            Map<String, String> defaults) {
        long bytes = AxKernelUtils.readSysfsLong(DIR_ZRAM + "/disksize", 0);
        if (bytes <= 0) return;
        String path = DIR_ZRAM + "/comp_algorithm";
        String text = AxKernelUtils.readSysfsString(path);
        addChoice(controls, ID_ZRAM_ALGORITHM, AxKernelControl.TYPE_ZRAM_ALGORITHM, path,
                text.replace("[", "").replace("]", "").split("\\s+"),
                AxKernelUtils.selected(text));

        // Up to the size of the memory, and what the device uses now
        TreeSet<Integer> sizes = new TreeSet<>();
        long memory = Process.getTotalMemory();
        for (int gb : ZRAM_SIZES_GB) {
            if ((long) gb << 30 <= memory * 5 / 4) sizes.add(gb * 1024);
        }
        int current = (int) (bytes >> 20);
        sizes.add(current);
        addNumber(sizes, defaults.get(ID_ZRAM_SIZE));
        addChoice(controls, ID_ZRAM_SIZE, AxKernelControl.TYPE_ZRAM_SIZE, DIR_ZRAM + "/disksize",
                names(sizes), Integer.toString(current));

        int swappiness = AxKernelUtils.readSysfsInt(FILE_SWAPPINESS, -1);
        if (swappiness < 0) return;
        TreeSet<Integer> steps = new TreeSet<>();
        for (int i = 0; i <= (swappiness > 100 || isAtLeast(5, 8) ? 200 : 100); i += 10) {
            steps.add(i);
        }
        steps.add(swappiness);
        addNumber(steps, defaults.get(ID_SWAPPINESS));
        addChoice(controls, ID_SWAPPINESS, AxKernelControl.TYPE_SWAPPINESS, FILE_SWAPPINESS,
                names(steps), Integer.toString(swappiness));
    }

    private static void addChoice(ArrayList<KernelControlNode> controls, String id, int type,
            String path, String[] names, String current) {
        if (names.length < 2) return;
        controls.add(new KernelControlNode(id, GROUP_MEMORY, type, path,
                stringIndex(names, current), indexedValues(names.length),
                names, names));
    }

    private static void addNumber(TreeSet<Integer> values, String number) {
        int value = AxKernelUtils.extractNumber(number);
        if (value >= 0) values.add(value);
    }

    private static String[] names(TreeSet<Integer> values) {
        return values.stream().map(String::valueOf).toArray(String[]::new);
    }

    /** Whether the kernel is this version or newer; 5.8 raised the swappiness range to 200. */
    private static boolean isAtLeast(int major, int minor) {
        String[] version = System.getProperty("os.version", "0.0").split("[^0-9]+");
        if (version.length < 2) return false;
        int first = AxKernelUtils.extractNumber(version[0]);
        return first > major
                || first == major && AxKernelUtils.extractNumber(version[1]) >= minor;
    }

    /** One control for all disks of the internal storage: UFS shows several, eMMC and NVMe one. */
    private static void findIoScheduler(ArrayList<KernelControlNode> controls, String wanted) {
        String[] disks = new File(DIR_BLOCK).list((dir, name) -> name.matches(wanted));
        if (disks == null) return;
        Arrays.sort(disks);
        List<String> paths = new ArrayList<>();
        String[] schedulers = new String[0];
        String current = null;
        for (String disk : disks) {
            String path = DIR_BLOCK + "/" + disk + "/queue/scheduler";
            String text = AxKernelUtils.readSysfsString(path);
            String[] names = text.replace("[", "").replace("]", "").split("\\s+");
            if (names.length < 2) continue;
            if (paths.isEmpty()) {
                schedulers = names;
                current = AxKernelUtils.selected(text);
            }
            paths.add(path);
        }
        if (paths.isEmpty()) return;
        controls.add(new KernelControlNode(ID_IO_SCHEDULER, GROUP_STORAGE,
                AxKernelControl.TYPE_IO_SCHEDULER, paths.get(0),
                stringIndex(schedulers, current),
                indexedValues(schedulers.length), schedulers, schedulers,
                paths.subList(1, paths.size()).toArray(new String[0])));
    }

    private static void findTcpCongestion(ArrayList<KernelControlNode> controls) {
        String[] names = AxKernelUtils.readSysfsTokens(DIR_IPV4 + "/tcp_available_congestion_control");
        if (names.length < 2) return;
        String path = DIR_IPV4 + "/tcp_congestion_control";
        controls.add(new KernelControlNode(ID_TCP_CONGESTION, GROUP_NETWORK,
                AxKernelControl.TYPE_TCP_CONGESTION, path,
                stringIndex(names, AxKernelUtils.readSysfsString(path)),
                indexedValues(names.length), names, names));
    }

    private static void parseConfigFile(File file, ArrayList<KernelControlNode> controls,
            AxKernelMetricsReader.Config metricsConfig, Options options) {
        try (FileInputStream stream = new FileInputStream(file)) {
            readConfig(Xml.resolvePullParser(stream), controls, metricsConfig, options);
        } catch (IOException | XmlPullParserException e) {
            Slog.w(TAG, "Failed to read " + file, e);
        }
    }

    private static boolean hasCpuControls(List<KernelControlNode> controls) {
        for (int i = 0; i < controls.size(); i++) {
            int t = controls.get(i).type;
            if (t == AxKernelControl.TYPE_CPU_MIN_FREQ || t == AxKernelControl.TYPE_CPU_MAX_FREQ || t == AxKernelControl.TYPE_CPU_GOVERNOR) return true;
        }
        return false;
    }

    private static boolean hasGpuControls(List<KernelControlNode> controls) {
        for (int i = 0; i < controls.size(); i++) {
            int t = controls.get(i).type;
            if (t == AxKernelControl.TYPE_GPU_MIN_FREQ || t == AxKernelControl.TYPE_GPU_MAX_FREQ) return true;
        }
        return false;
    }

    private static void readConfig(TypedXmlPullParser parser, ArrayList<KernelControlNode> controls,
            AxKernelMetricsReader.Config metricsConfig, Options options)
            throws IOException, XmlPullParserException {
        int event;
        while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
            if (event != XmlPullParser.START_TAG) continue;
            String tag = parser.getName();
            if (TAG_CPU.equals(tag)) parseCpu(parser, controls, metricsConfig);
            if (TAG_GPU.equals(tag)) parseGpu(parser, controls, metricsConfig);
            readOptions(tag, parser, options);
        }
    }

    /**
     * <pre>
     * &lt;profile default="schedutil" />
     * &lt;profile name="power_saver" cpuMax="70" gpuMax="60" />
     * &lt;profile name="performance" cpuMin="50" gpuMin="50" />
     * &lt;default-profile profile="balanced|power_saver|performance" />
     * &lt;battery-saver profile="balanced|power_saver|none" />
     * &lt;app profile="performance" pkgs="com.example.one,com.example.two" />
     * &lt;io-scheduler disks="sda,sdb" default="bfq" />
     * &lt;tcp-congestion default="cubic" />
     * &lt;zram algorithm="lz4" sizeMb="4096" swappiness="100" />
     * </pre>
     * All of it is optional. The default of the profile is the governor, the limits are percent of
     * the highest speed. enabled="false" hides the I/O scheduler, TCP or zram.
     */
    private static void readOptions(String tag, TypedXmlPullParser parser, Options options) {
        String value = parser.getAttributeValue(null, ATTR_DEFAULT);
        switch (tag) {
            case TAG_PROFILE:
                if (!TextUtils.isEmpty(value)) options.governor = value.trim();
                options.profiles.configure(parser.getAttributeValue(null, ATTR_NAME),
                        parser.getAttributeValue(null, "cpuMax"),
                        parser.getAttributeValue(null, "gpuMax"),
                        parser.getAttributeValue(null, "cpuMin"),
                        parser.getAttributeValue(null, "gpuMin"));
                break;
            case TAG_DEFAULT_PROFILE:
                options.profiles.configureStart(parser.getAttributeValue(null, TAG_PROFILE));
                break;
            case TAG_BATTERY_SAVER:
                options.profiles.configureBatterySaver(
                        parser.getAttributeValue(null, TAG_PROFILE));
                break;
            case TAG_APP:
                options.profiles.addApps(parser.getAttributeValue(null, TAG_PROFILE),
                        parser.getAttributeValue(null, ATTR_PACKAGES));
                break;
            case TAG_IO_SCHEDULER:
                String disks = parser.getAttributeValue(null, ATTR_DISKS);
                if (!TextUtils.isEmpty(disks)) {
                    options.disks = disks.trim().replaceAll("[\\s,]+", "|");
                }
                putDefault(options, ID_IO_SCHEDULER, value);
                break;
            case TAG_TCP_CONGESTION:
                putDefault(options, ID_TCP_CONGESTION, value);
                break;
            case TAG_ZRAM:
                putDefault(options, ID_ZRAM_ALGORITHM, parser.getAttributeValue(null, "algorithm"));
                putDefault(options, ID_ZRAM_SIZE, parser.getAttributeValue(null, "sizeMb"));
                putDefault(options, ID_SWAPPINESS, parser.getAttributeValue(null, "swappiness"));
                break;
            default:
                return;
        }
        if ("false".equals(parser.getAttributeValue(null, ATTR_ENABLED))) options.hidden.add(tag);
    }

    private static void putDefault(Options options, String id, String value) {
        if (!TextUtils.isEmpty(value)) options.defaults.put(id, value.trim());
    }

    private static String resolveCpuId(String id, String name, String node, int index) {
        if (!TextUtils.isEmpty(id)) {
            return id;
        }
        if (!TextUtils.isEmpty(name)) {
            return name.toLowerCase(Locale.ROOT);
        }
        if (!TextUtils.isEmpty(node) && node.contains(NODE_POLICY_PREFIX)) {
            return node.substring(node.lastIndexOf('/') + 1);
        }
        return "cpu" + index;
    }

    private static void parseCpu(TypedXmlPullParser parser, ArrayList<KernelControlNode> controls, AxKernelMetricsReader.Config metricsConfig) {
        String node = getAttr(parser, ATTR_NODE, ATTR_PATH);
        String name = parser.getAttributeValue(null, ATTR_NAME);
        String id = resolveCpuId(parser.getAttributeValue(null, ATTR_ID), name, node, controls.size());
        String group = attrOrDefault(parser, ATTR_GROUP, !TextUtils.isEmpty(name) ? name : id);
        String minId = attrOrDefault(parser, "minId", id + SUFFIX_MIN_FREQ);
        String maxId = attrOrDefault(parser, "maxId", id + SUFFIX_MAX_FREQ);
        String govId = attrOrDefault(parser, "governorId", id + SUFFIX_GOVERNOR);
        String minPath = getAttr(parser, ATTR_MIN_NODE, "minPath");
        String maxPath = getAttr(parser, ATTR_MAX_NODE, "maxPath");
        String curPath = getAttr(parser, ATTR_CUR_FREQ_PATH, "currentPath");
        String availPath = getAttr(parser, ATTR_AVAILABLE_PATH, "availableNode");
        String govPath = getAttr(parser, ATTR_GOVERNOR_NODE, "governorPath");
        String govAvail = getAttr(parser, ATTR_GOVERNOR_AVAIL_PATH, "governorAvailableNode");

        if (node != null) {
            if (minPath == null) minPath = node + "/" + NODE_SCALING_MIN_FREQ;
            if (maxPath == null) maxPath = node + "/" + NODE_SCALING_MAX_FREQ;
            if (curPath == null) curPath = node + "/" + NODE_SCALING_CUR_FREQ;
            if (availPath == null) availPath = node + "/" + NODE_SCALING_AVAIL_FREQS;
            if (govPath == null) govPath = node + "/" + NODE_SCALING_GOVERNOR;
            if (govAvail == null) govAvail = node + "/" + NODE_SCALING_AVAIL_GOVERNORS;
        }

        int[] freqs = AxKernelUtils.readSysfsIntList(availPath);
        if (freqs.length > 0 && canUse(minPath) && canUse(maxPath)) {
            // Not what the nodes say now: that can be a boost or a thermal limit
            int defMin = freqs[0];
            int defMax = freqs[freqs.length - 1];
            String[] labels = AxKernelUtils.formatFrequencyLabels(freqs);
            String[] writeValues = AxKernelUtils.toStringValues(freqs);
            controls.add(new KernelControlNode(minId, group, AxKernelControl.TYPE_CPU_MIN_FREQ, minPath, defMin, freqs, labels, writeValues));
            controls.add(new KernelControlNode(maxId, group, AxKernelControl.TYPE_CPU_MAX_FREQ, maxPath, defMax, freqs, labels, writeValues));
        }

        String[] govs = AxKernelUtils.readSysfsTokens(govAvail);
        if (govs.length > 0 && canUse(govPath)) {
            int defGov = stringIndex(govs, AxKernelUtils.readSysfsString(govPath));
            int[] indices = indexedValues(govs.length);
            controls.add(new KernelControlNode(govId, group, AxKernelControl.TYPE_CPU_GOVERNOR, govPath, defGov, indices, govs, govs));
        }

        int[] cpuIds = AxKernelUtils.parseCpuIds(getAttr(parser, ATTR_CPU_IDS, ATTR_CPU));
        metricsConfig.addCpu(new AxKernelMetricsReader.CpuConfig(id, group, cpuIds, curPath, minPath, maxPath, MULTIPLIER_CPU_HZ));
    }

    private static void parseGpu(TypedXmlPullParser parser, ArrayList<KernelControlNode> controls, AxKernelMetricsReader.Config metricsConfig) {
        String id = parser.getAttributeValue(null, ATTR_ID);
        if (TextUtils.isEmpty(id)) {
            id = "gpu";
        }
        String group = attrOrDefault(parser, ATTR_GROUP, GROUP_GPU);
        String minId = attrOrDefault(parser, "minId", ID_GPU_MIN_FREQ);
        String maxId = attrOrDefault(parser, "maxId", ID_GPU_MAX_FREQ);

        String baseNode = parser.getAttributeValue(null, ATTR_NODE);
        String minPath = resolveGpuPath(parser, ATTR_MIN_NODE, "minPath", baseNode, NODE_MIN_FREQ);
        String maxPath = resolveGpuPath(parser, ATTR_MAX_NODE, "maxPath", baseNode, NODE_MAX_FREQ);
        String curPath = resolveGpuPath(parser, ATTR_CURRENT_NODE, ATTR_CUR_FREQ_PATH, baseNode, NODE_CUR_FREQ);
        String busyPath = resolveGpuPath(parser, ATTR_USAGE_NODE, ATTR_BUSY_PATH, baseNode, NODE_LOAD);

        long multiplier = parseMultiplier(parser);
        int[] freqs = resolveGpuFrequencies(parser, baseNode);
        if (freqs.length > 0 && canUse(minPath) && canUse(maxPath)) {
            int rawDefMin = freqs[0];
            int rawDefMax = freqs[freqs.length - 1];
            int[] availableKhz = AxKernelUtils.toKhzList(freqs, multiplier);
            String[] writeValues = AxKernelUtils.toStringValues(freqs);
            String[] labels = AxKernelUtils.formatFrequencyLabels(availableKhz);
            int defMinKhz = AxKernelUtils.toKhz(rawDefMin, multiplier);
            int defMaxKhz = AxKernelUtils.toKhz(rawDefMax, multiplier);
            controls.add(new KernelControlNode(minId, group, AxKernelControl.TYPE_GPU_MIN_FREQ, minPath, defMinKhz, availableKhz, labels, writeValues));
            controls.add(new KernelControlNode(maxId, group, AxKernelControl.TYPE_GPU_MAX_FREQ, maxPath, defMaxKhz, availableKhz, labels, writeValues));
        }

        metricsConfig.addGpu(new AxKernelMetricsReader.GpuConfig(curPath, minPath, maxPath, busyPath, multiplier));
    }

    private static String attrOrDefault(TypedXmlPullParser parser, String attr, String defaultValue) {
        String val = parser.getAttributeValue(null, attr);
        return !TextUtils.isEmpty(val) ? val : defaultValue;
    }

    private static String resolveGpuPath(TypedXmlPullParser parser, String primary, String fallback, String baseNode, String subNode) {
        String path = getAttr(parser, primary, fallback);
        if (!TextUtils.isEmpty(path)) return path;
        return !TextUtils.isEmpty(baseNode) ? baseNode + "/" + subNode : null;
    }

    private static int[] resolveGpuFrequencies(TypedXmlPullParser parser, String baseNode) {
        String values = getAttr(parser, ATTR_VALUES, "availableValues");
        if (!TextUtils.isEmpty(values)) return AxKernelUtils.parseCpuIds(values);
        String availPath = getAttr(parser, ATTR_AVAILABLE_PATH, "availableNode");
        if (TextUtils.isEmpty(availPath) && !TextUtils.isEmpty(baseNode)) {
            availPath = baseNode + "/" + NODE_AVAILABLE_FREQUENCIES;
        }
        return AxKernelUtils.readSysfsIntList(availPath);
    }

    private static long parseMultiplier(TypedXmlPullParser parser) {
        String mult = getAttr(parser, ATTR_FREQ_MULTIPLIER, "frequencymultiplier");
        if (TextUtils.isEmpty(mult)) return MULTIPLIER_DIRECT;
        int val = AxKernelUtils.extractNumber(mult);
        return val > 0 ? val : MULTIPLIER_DIRECT;
    }

    private static String getAttr(TypedXmlPullParser parser, String primary, String fallback) {
        String val = parser.getAttributeValue(null, primary);
        return !TextUtils.isEmpty(val) ? val : parser.getAttributeValue(null, fallback);
    }

    private static List<File> findPolicyDirs() {
        Set<File> canonicalDirs = new LinkedHashSet<>();
        File[] files = new File(DIR_CPUFREQ).listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory() && f.getName().startsWith(NODE_POLICY_PREFIX)) {
                    canonicalDirs.add(toCanonicalOrSelf(f));
                }
            }
        }
        if (!canonicalDirs.isEmpty()) {
            return new ArrayList<>(canonicalDirs);
        }
        File[] cpuFiles = new File(DIR_SYS_CPU).listFiles();
        if (cpuFiles != null) {
            for (File cpuDir : cpuFiles) {
                if (!cpuDir.getName().startsWith("cpu")) continue;
                File cpufreqDir = new File(cpuDir, NODE_CPUFREQ);
                if (cpufreqDir.isDirectory()) {
                    canonicalDirs.add(toCanonicalOrSelf(cpufreqDir));
                }
            }
        }
        return new ArrayList<>(canonicalDirs);
    }

    private static File toCanonicalOrSelf(File file) {
        try {
            return file.getCanonicalFile();
        } catch (IOException e) {
            return file;
        }
    }

    private static void findCpuFallback(ArrayList<KernelControlNode> controls, AxKernelMetricsReader.Config metricsConfig) {
        List<File> policyDirs = findPolicyDirs();
        policyDirs.sort((a, b) -> {
            int maxFreqCmp = Integer.compare(readPolicyMaxFreq(a), readPolicyMaxFreq(b));
            if (maxFreqCmp != 0) return maxFreqCmp;
            return Integer.compare(AxKernelUtils.extractNumber(a.getName()), AxKernelUtils.extractNumber(b.getName()));
        });

        int clusterIndex = DEFAULT_VALUE_ZERO;
        for (File policyDir : policyDirs) {
            int policyIndex = AxKernelUtils.extractNumber(policyDir.getName());
            if (policyIndex < 0) policyIndex = clusterIndex;

            int[] cpuIds = readCpuIds(policyDir, policyIndex);
            String group = GROUP_CPU_PREFIX + AxKernelUtils.formatCpuRange(cpuIds) + GROUP_CPU_SUFFIX;

            int[] frequencies = readPolicyFrequencies(policyDir);
            addPolicyFreqControls(policyIndex, group, policyDir, frequencies, controls);
            addPolicyGovControls(policyIndex, group, policyDir, controls);

            String curFreqPath = resolveCurFreqPath(policyDir);
            String minPath = new File(policyDir, NODE_SCALING_MIN_FREQ).getAbsolutePath();
            String maxPath = new File(policyDir, NODE_SCALING_MAX_FREQ).getAbsolutePath();
            metricsConfig.addCpu(new AxKernelMetricsReader.CpuConfig(ID_POLICY_PREFIX + policyIndex, group, cpuIds, curFreqPath, minPath, maxPath, MULTIPLIER_CPU_HZ));
            clusterIndex++;
        }
    }

    private static int readPolicyMaxFreq(File policyDir) {
        int maxF = AxKernelUtils.readSysfsInt(new File(policyDir, NODE_CPUINFO_MAX_FREQ).getAbsolutePath(), DEFAULT_VALUE_ZERO);
        if (maxF > 0) return maxF;
        return AxKernelUtils.readSysfsInt(new File(policyDir, NODE_SCALING_MAX_FREQ).getAbsolutePath(), DEFAULT_VALUE_ZERO);
    }

    private static int[] readPolicyFrequencies(File policyDir) {
        int[] baseFreqs = AxKernelUtils.readSysfsIntList(new File(policyDir, NODE_SCALING_AVAIL_FREQS).getAbsolutePath());
        int[] boostFreqs = AxKernelUtils.readSysfsIntList(new File(policyDir, NODE_SCALING_BOOST_FREQS).getAbsolutePath());
        if (baseFreqs.length > 0 || boostFreqs.length > 0) {
            TreeSet<Integer> merged = new TreeSet<>();
            for (int f : baseFreqs) {
                if (f > 0) merged.add(f);
            }
            for (int f : boostFreqs) {
                if (f > 0) merged.add(f);
            }
            if (!merged.isEmpty()) {
                int[] result = new int[merged.size()];
                int idx = 0;
                for (int f : merged) result[idx++] = f;
                return result;
            }
        }
        return readFallbackFrequencies(policyDir);
    }

    private static void addPolicyFreqControls(int policyIndex, String group, File policyDir, int[] freqs, List<KernelControlNode> controls) {
        if (freqs.length == 0) return;
        String minPath = new File(policyDir, NODE_SCALING_MIN_FREQ).getAbsolutePath();
        String maxPath = new File(policyDir, NODE_SCALING_MAX_FREQ).getAbsolutePath();
        int defMin = freqs[0];
        int defMax = freqs[freqs.length - 1];
        String[] labels = AxKernelUtils.formatFrequencyLabels(freqs);
        String[] writeValues = AxKernelUtils.toStringValues(freqs);
        controls.add(new KernelControlNode(ID_POLICY_PREFIX + policyIndex + SUFFIX_MIN_FREQ, group, AxKernelControl.TYPE_CPU_MIN_FREQ, minPath, defMin, freqs, labels, writeValues));
        controls.add(new KernelControlNode(ID_POLICY_PREFIX + policyIndex + SUFFIX_MAX_FREQ, group, AxKernelControl.TYPE_CPU_MAX_FREQ, maxPath, defMax, freqs, labels, writeValues));
    }

    private static void addPolicyGovControls(int policyIndex, String group, File policyDir, List<KernelControlNode> controls) {
        File availGovFile = new File(policyDir, NODE_SCALING_AVAIL_GOVERNORS);
        String[] governors = AxKernelUtils.readSysfsTokens(availGovFile.getAbsolutePath());
        if (governors.length == 0) return;
        String govPath = new File(policyDir, NODE_SCALING_GOVERNOR).getAbsolutePath();
        int defGov = stringIndex(governors, AxKernelUtils.readSysfsString(govPath));
        int[] indices = indexedValues(governors.length);
        controls.add(new KernelControlNode(ID_POLICY_PREFIX + policyIndex + SUFFIX_GOVERNOR, group, AxKernelControl.TYPE_CPU_GOVERNOR, govPath, defGov, indices, governors, governors));
    }

    private static String resolveCurFreqPath(File policyDir) {
        File scalingCur = new File(policyDir, NODE_SCALING_CUR_FREQ);
        return scalingCur.exists() ? scalingCur.getAbsolutePath() : new File(policyDir, NODE_CPUINFO_CUR_FREQ).getAbsolutePath();
    }

    private static int[] readFallbackFrequencies(File policyDir) {
        int minF = AxKernelUtils.readSysfsInt(new File(policyDir, NODE_CPUINFO_MIN_FREQ).getAbsolutePath(), DEFAULT_VALUE_ZERO);
        int maxF = AxKernelUtils.readSysfsInt(new File(policyDir, NODE_CPUINFO_MAX_FREQ).getAbsolutePath(), DEFAULT_VALUE_ZERO);
        if (minF <= 0 || maxF <= 0 || minF > maxF) return new int[0];
        return minF == maxF ? new int[] { minF } : new int[] { minF, maxF };
    }

    private static void addGpuControlsIfPresent(File minFreq, File maxFreq, int[] freqs, List<KernelControlNode> controls, long multiplier) {
        if (freqs.length == 0 || !minFreq.isFile() || !maxFreq.isFile()) return;
        int rawDefMin = freqs[0];
        int rawDefMax = freqs[freqs.length - 1];
        int[] availableKhz = AxKernelUtils.toKhzList(freqs, multiplier);
        String[] writeValues = AxKernelUtils.toStringValues(freqs);
        String[] labels = AxKernelUtils.formatFrequencyLabels(availableKhz);
        int defMinKhz = AxKernelUtils.toKhz(rawDefMin, multiplier);
        int defMaxKhz = AxKernelUtils.toKhz(rawDefMax, multiplier);
        controls.add(new KernelControlNode(ID_GPU_MIN_FREQ, GROUP_GPU, AxKernelControl.TYPE_GPU_MIN_FREQ, minFreq.getAbsolutePath(), defMinKhz, availableKhz, labels, writeValues));
        controls.add(new KernelControlNode(ID_GPU_MAX_FREQ, GROUP_GPU, AxKernelControl.TYPE_GPU_MAX_FREQ, maxFreq.getAbsolutePath(), defMaxKhz, availableKhz, labels, writeValues));
    }

    private static void findGpuFallback(ArrayList<KernelControlNode> controls, AxKernelMetricsReader.Config metricsConfig) {
        File kgslDir = new File(DIR_KGSL);
        if (kgslDir.isDirectory()) {
            File curFreq = new File(kgslDir, NODE_DEVFREQ_CUR_FREQ);
            if (!curFreq.isFile()) curFreq = new File(kgslDir, NODE_KGSL_GPUCLK);
            File maxFreq = new File(kgslDir, NODE_DEVFREQ_MAX_FREQ);
            if (!maxFreq.isFile()) maxFreq = new File(kgslDir, NODE_KGSL_MAX_GPUCLK);
            File minFreq = new File(kgslDir, NODE_DEVFREQ_MIN_FREQ);
            if (!minFreq.isFile()) minFreq = new File(kgslDir, NODE_KGSL_MIN_GPUCLK);
            File availFreq = new File(kgslDir, NODE_DEVFREQ_AVAIL_FREQS);
            if (!availFreq.isFile()) availFreq = new File(kgslDir, NODE_KGSL_AVAIL_FREQS);
            File busy = new File(kgslDir, NODE_KGSL_BUSY);

            int[] freqs = AxKernelUtils.readSysfsIntList(availFreq.getAbsolutePath());
            addGpuControlsIfPresent(minFreq, maxFreq, freqs, controls, MULTIPLIER_DIRECT);
            metricsConfig.addGpu(new AxKernelMetricsReader.GpuConfig(
                    curFreq.isFile() ? curFreq.getAbsolutePath() : null,
                    minFreq.isFile() ? minFreq.getAbsolutePath() : null,
                    maxFreq.isFile() ? maxFreq.getAbsolutePath() : null,
                    busy.isFile() ? busy.getAbsolutePath() : null,
                    MULTIPLIER_DIRECT));
            return;
        }

        File devfreqDir = new File(DIR_DEVFREQ);
        if (devfreqDir.isDirectory()) {
            File[] files = devfreqDir.listFiles();
            if (files != null) {
                for (File file : files) {
                    String name = file.getName().toLowerCase();
                    if (name.contains(KEYWORD_GPU) || name.contains(KEYWORD_MALI) || name.contains(KEYWORD_KGSL)) {
                        File curFreq = new File(file, NODE_CUR_FREQ);
                        File maxFreq = new File(file, NODE_MAX_FREQ);
                        File minFreq = new File(file, NODE_MIN_FREQ);
                        File availFreq = new File(file, NODE_AVAILABLE_FREQUENCIES);
                        File load = new File(file, NODE_LOAD);

                        int[] freqs = AxKernelUtils.readSysfsIntList(availFreq.getAbsolutePath());
                        addGpuControlsIfPresent(minFreq, maxFreq, freqs, controls, MULTIPLIER_DIRECT);
                        metricsConfig.addGpu(new AxKernelMetricsReader.GpuConfig(
                                curFreq.isFile() ? curFreq.getAbsolutePath() : null,
                                minFreq.isFile() ? minFreq.getAbsolutePath() : null,
                                maxFreq.isFile() ? maxFreq.getAbsolutePath() : null,
                                load.isFile() ? load.getAbsolutePath() : null,
                                MULTIPLIER_DIRECT));
                        break;
                    }
                }
            }
        }
    }

    private static int[] readCpuIds(File policyDir, int fallbackId) {
        File relatedFile = new File(policyDir, NODE_RELATED_CPUS);
        if (relatedFile.isFile()) {
            String text = AxKernelUtils.readSysfsString(relatedFile.getAbsolutePath());
            int[] ids = AxKernelUtils.parseCpuIds(text);
            if (ids.length > 0) return ids;
        }
        File affectedFile = new File(policyDir, NODE_AFFECTED_CPUS);
        if (affectedFile.isFile()) {
            String text = AxKernelUtils.readSysfsString(affectedFile.getAbsolutePath());
            int[] ids = AxKernelUtils.parseCpuIds(text);
            if (ids.length > 0) return ids;
        }
        return new int[] { fallbackId };
    }

    private static int[] indexedValues(int length) {
        int[] values = new int[length];
        for (int i = 0; i < length; i++) values[i] = i;
        return values;
    }

    /** The position of a name, or -1. */
    private static int stringIndex(String[] items, String target) {
        if (items != null && target != null) {
            for (int i = 0; i < items.length; i++) {
                if (items[i].equals(target)) return i;
            }
        }
        return -1;
    }

    private static boolean canUse(String path) {
        return !TextUtils.isEmpty(path) && new File(path).exists();
    }
}
