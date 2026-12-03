package org.micromanager.lightsheetmanager.gui.tabs.experiment;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.Rectangle;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import mmcorej.CMMCore;
import mmcorej.Configuration;
import mmcorej.PropertySetting;
import org.micromanager.MultiStagePosition;
import org.micromanager.PositionList;
import org.micromanager.StagePosition;
import org.micromanager.Studio;
import org.micromanager.internal.MMStudio;
import org.micromanager.lightsheetmanager.LightSheetManager;
import org.micromanager.lightsheetmanager.LightSheetManagerPlugin;
import org.micromanager.lightsheetmanager.api.data.CameraData;
import org.micromanager.lightsheetmanager.api.internal.ScapeAcquisitionSettings;
import org.micromanager.lightsheetmanager.liveview.LiveViewOrientation;
import org.micromanager.lightsheetmanager.model.devices.DeviceBase;

/**
 * The setup file (scapecontrol ADR-0041, schema {@code scape-setup} version 1): one sample's setup
 * as this window holds it, for scapecontrol to run from. LSM's acquisition and plugin settings go
 * in verbatim; beside them each active imaging camera's ROI, binning and the mirror its acquired
 * images need (the Live view's, {@link LiveViewOrientation}), the voltages and presets the Devices
 * panel shows, and Micro-Manager's Stage Position List. Writing reads only; nothing is set.
 */
public final class SetupFile {

    public static final String SCHEMA = "scape-setup";
    public static final int VERSION = 1;
    public static final String EXTENSION = ".scape-setup.json";

    // scapecontrol's experiment names (experiment.NAME_RE): the prefix names the experiment
    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]*");

    private SetupFile() {
    }

    /**
     * Where the setup goes (scapecontrol ADR-0041, amended 2026-12-03): the Save Settings
     * directory is the experiment folder, so {@code <directory>/config/<prefix>.scape-setup.json}.
     * Refuses ({@link IllegalStateException}, saying why) an empty directory or prefix, a prefix
     * scapecontrol cannot name an experiment with, and a folder whose {@code raw/} holds data.
     */
    public static File target(final String directory, final String prefix) {
        if (directory == null || directory.trim().isEmpty()) {
            throw new IllegalStateException("no save directory: set the experiment's folder in "
                    + "Save Settings");
        }
        if (prefix == null || !PREFIX.matcher(prefix).matches()) {
            throw new IllegalStateException("the save name prefix \"" + prefix + "\" names the "
                    + "experiment: use letters, digits, '_' and '-' only, starting with a letter "
                    + "or digit");
        }
        final File experiment = new File(directory);
        final String[] raw = new File(experiment, "raw").list();
        if (raw != null && raw.length > 0) {
            throw new IllegalStateException(experiment + " has run already (its raw folder holds "
                    + "data): pick a new folder in Save Settings");
        }
        return new File(new File(experiment, "config"), prefix + EXTENSION);
    }

    /**
     * Reads the window, the cameras and the position list, and writes them to {@code file}.
     * Refuses ({@link IllegalStateException}, saying why) what scapecontrol could not run from.
     */
    public static void write(final LightSheetManager model, final File file) throws Exception {
        final String kept = model.acquisitions().liveBandKept();
        if (kept != null) {
            // the cameras are at the live run's band and binning, not the sample's crop
            throw new IllegalStateException("a camera is still at Deskewed Live's band: " + kept);
        }
        // MMStudio.getSysConfigFile: the Studio interface has no getter (mmstudio @ f6ee784d2);
        // null when no config is loaded
        final String configPath = MMStudio.getInstance().getSysConfigFile();
        if (configPath == null || configPath.isEmpty()) {
            throw new IllegalStateException("no Micro-Manager configuration is loaded");
        }
        final Studio studio = model.studio();
        final CMMCore core = studio.core();

        // one build: the cameras and the acquisition section must name the same active cameras
        final ScapeAcquisitionSettings settings = model.acquisitions().settingsBuilder().build();
        final LiveViewOrientation orientation = model.pluginSettings().liveViewOrientation();
        final JsonArray cameras = new JsonArray();
        for (final CameraData role : settings.imagingCameraOrder()) {
            if (!role.isActive()) {
                continue;
            }
            final DeviceBase device = model.devices().device(role.name());
            if (device == null) {
                throw new IllegalStateException(role.name() + " is active but has no camera "
                        + "assigned in the LightSheetDeviceManager");
            }
            final String name = device.getDeviceName();
            // MMCoreJ.i:506 @ mmCoreAndDevices 1d4de4d: the camera's ROI as a java.awt.Rectangle
            final Rectangle roi = core.getROI(name);
            cameras.add(camera(name, role.name(), roi.x, roi.y, roi.width, roi.height,
                    binning(core.getProperty(name, "Binning")),
                    orientation.flipsHorizontally(name), orientation.flipsVertically(name)));
        }
        if (cameras.size() == 0) {
            throw new IllegalStateException("no imaging camera is active");
        }

        final JsonObject lasers = new JsonObject();
        final JsonObject presets = new JsonObject();
        for (final String group : core.getAvailableConfigGroups()) {
            readGroup(core, group, lasers, presets);
        }

        final String z = deviceName(model, "SampleZ");
        final String piezo = deviceName(model, "ImagingFocus");
        final JsonArray positions = new JsonArray();
        final PositionList list = studio.positions().getPositionList();
        for (int i = 0; i < list.getNumberOfPositions(); i++) {
            final MultiStagePosition msp = list.getPosition(i);
            Double zUm = null;
            Double piezoUm = null;
            for (int j = 0; j < msp.size(); j++) {
                final StagePosition s = msp.get(j);
                if (s.getNumberOfStageAxes() != 1) {
                    continue;
                }
                if (s.getStageDeviceLabel().equals(z)) {
                    zUm = s.get1DPosition();
                } else if (s.getStageDeviceLabel().equals(piezo)) {
                    piezoUm = s.get1DPosition();
                }
            }
            positions.add(position(msp.getLabel(), msp.getX(), msp.getY(), zUm, piezoUm));
        }

        final JsonObject json = assemble(
                OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS)
                        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                LightSheetManagerPlugin.version, studio.compat().getVersion(),
                core.getVersionInfo(), new File(configPath).getName(),
                settings.toJson(), model.pluginSettings().toJson(),
                cameras, lasers, presets, positions);
        writeJson(json, file);
    }

    /** The file's content from what was read: the format itself, kept apart so tests pin it. */
    static JsonObject assemble(final String written, final String lsm, final String studio,
                               final String mmcore, final String configFile,
                               final String acquisitionJson, final String pluginJson,
                               final JsonArray cameras, final JsonObject lasers,
                               final JsonObject presets, final JsonArray positions) {
        final JsonObject software = new JsonObject();
        software.addProperty("lsm", lsm);
        software.addProperty("studio", studio);
        software.addProperty("mmcore", mmcore);
        software.addProperty("config_file", configFile);
        final JsonObject devices = new JsonObject();
        devices.add("lasers", lasers);
        devices.add("presets", presets);
        final JsonObject json = new JsonObject();
        json.addProperty("schema", SCHEMA);
        json.addProperty("version", VERSION);
        json.addProperty("written", written);
        json.add("software", software);
        json.add("acquisition", new JsonParser().parse(acquisitionJson)); // Gson 2.2.4: no parseString
        json.add("plugin", new JsonParser().parse(pluginJson));
        json.add("cameras", cameras);
        json.add("devices", devices);
        json.add("positions", positions);
        return json;
    }

    static JsonObject camera(final String name, final String role, final int x, final int y,
                             final int width, final int height, final int binning,
                             final boolean flipX, final boolean flipY) {
        final JsonObject roi = new JsonObject();
        roi.addProperty("x", x);
        roi.addProperty("y", y);
        roi.addProperty("width", width);
        roi.addProperty("height", height);
        final JsonObject camera = new JsonObject();
        camera.addProperty("name", name);
        camera.addProperty("role", role);
        camera.add("roi", roi);
        camera.addProperty("binning", binning);
        camera.addProperty("flip_x", flipX);
        camera.addProperty("flip_y", flipY);
        return camera;
    }

    /** A position in µm; {@code z} and {@code piezo} are left out when the position has none. */
    static JsonObject position(final String label, final double x, final double y,
                               final Double z, final Double piezo) {
        final JsonObject p = new JsonObject();
        p.addProperty("label", label);
        p.addProperty("x", finite(x, label + " x"));
        p.addProperty("y", finite(y, label + " y"));
        if (z != null) {
            p.addProperty("z", finite(z, label + " z"));
        }
        if (piezo != null) {
            p.addProperty("piezo", finite(piezo, label + " piezo"));
        }
        return p;
    }

    /**
     * A camera's "Binning" value as one number: "2x2" (PVCAM) or "2" -> 2. The file has one
     * binning per camera, so an asymmetric one ("1x4") is refused.
     */
    static int binning(final String value) {
        final String[] parts = value.split("x");
        final int x = Integer.parseInt(parts[0].trim());
        if (parts.length > 1 && Integer.parseInt(parts[1].trim()) != x) {
            throw new IllegalStateException("binning " + value + " is not the same on both axes");
        }
        return x;
    }

    /** Gson 2.2.4 writes NaN and Infinity as bare words here, which no JSON reader takes. */
    static double finite(final double v, final String what) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            throw new IllegalStateException(what + " is " + v);
        }
        return v;
    }

    /** Through a sibling temporary file, so a failed write never leaves a truncated setup. */
    static void writeJson(final JsonObject json, final File file) throws IOException {
        final String text = new GsonBuilder().setPrettyPrinting().create().toJson(json) + "\n";
        final Path tmp = file.toPath().resolveSibling(file.getName() + ".tmp");
        Files.write(tmp, text.getBytes(StandardCharsets.UTF_8));
        Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * A group the Devices panel shows: the Voltage of a one-property group (the laser lines, the
     * AOM) into {@code lasers}, the current preset of a dropdown group into {@code presets}.
     */
    private static void readGroup(final CMMCore core, final String group, final JsonObject lasers,
                                  final JsonObject presets) throws Exception {
        final List<String> names = new ArrayList<>();
        final List<String[]> settings = new ArrayList<>();
        for (final String preset : core.getAvailableConfigs(group)) {
            names.add(preset);
            final Configuration data = core.getConfigData(group, preset);
            for (long i = 0; i < data.size(); i++) {
                final PropertySetting s = data.getSetting(i);
                settings.add(new String[] {s.getDeviceLabel(), s.getPropertyName()});
            }
        }
        final int first = names.isEmpty() ? 0 : (int) core.getConfigData(group, names.get(0)).size();
        switch (ConfigGroupKind.of(names, first, settings)) {
            case PROPERTY:
                final String[] s = settings.get(0);
                if ("Voltage".equals(s[1])) {
                    lasers.addProperty(s[0], finite(Double.parseDouble(core.getProperty(s[0], s[1])),
                            s[0] + " " + s[1]));
                }
                break;
            case PRESETS:
                // the cache, as the Devices panel shows it: no matching preset leaves it out
                final String current = core.getCurrentConfigFromCache(group);
                if (!current.isEmpty()) {
                    presets.addProperty(group, current);
                }
                break;
            default:
                break;
        }
    }

    private static String deviceName(final LightSheetManager model, final String role) {
        final DeviceBase device = model.devices().device(role);
        return device == null ? null : device.getDeviceName();
    }
}
