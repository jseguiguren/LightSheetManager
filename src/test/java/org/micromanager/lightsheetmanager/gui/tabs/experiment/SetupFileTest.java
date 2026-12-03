package org.micromanager.lightsheetmanager.gui.tabs.experiment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.micromanager.lightsheetmanager.api.data.CameraData;
import org.micromanager.lightsheetmanager.api.internal.ScapeAcquisitionSettings;
import org.micromanager.lightsheetmanager.liveview.LiveViewOrientation;
import org.micromanager.lightsheetmanager.model.PluginSettings;

/**
 * The setup file's format (scapecontrol ADR-0041). {@link #sample()} is a Convallaria setup as
 * this window would write it, from LSM's real settings classes; it must equal the committed
 * {@code src/test/resources/setup/sample.scape-setup.json}, which scapecontrol's tests check
 * against its schema and read.
 */
public class SetupFileTest {

    private static final String SAMPLE = "src/test/resources/setup/sample.scape-setup.json";

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    static JsonObject sample() {
        final ScapeAcquisitionSettings.Builder b = ScapeAcquisitionSettings.builder();
        b.imagingCameraOrder(new CameraData[] {
                new CameraData("ImagingCamera2", true), new CameraData("ImagingCamera1", true)});
        b.stageScanBuilder().firstViewAngle(49.5); // Main's, set by hand on the Settings tab
        b.saveDirectory(""); // the builder's default is user.home: no account's path in the sample
        final PluginSettings plugin = new PluginSettings();
        plugin.liveViewOrientation(LiveViewOrientation.none().with("Kinetix22-2", true, false));

        final JsonArray cameras = new JsonArray();
        cameras.add(SetupFile.camera("Kinetix22-2", "ImagingCamera2", 650, 650, 300, 300, 2,
                plugin.liveViewOrientation().flipsHorizontally("Kinetix22-2"), false));
        cameras.add(SetupFile.camera("Kinetix22-1", "ImagingCamera1", 650, 650, 300, 300, 2,
                plugin.liveViewOrientation().flipsHorizontally("Kinetix22-1"), false));
        final JsonObject lasers = new JsonObject();
        lasers.addProperty("488", 0.4);
        lasers.addProperty("561", 0.6);
        lasers.addProperty("LaserPower-AOM", 5.0);
        final JsonObject presets = new JsonObject();
        presets.addProperty("Channel+Filter", "488+561");
        final JsonArray positions = new JsonArray();
        positions.add(SetupFile.position("Pos_000", 5201.0, -3759.0, 10.3, 13.765));
        positions.add(SetupFile.position("Pos_001", 5221.0, -3759.0, 10.3, null));

        return SetupFile.assemble("2026-12-02T16:00:00+01:00", "0.8.22", "2.0.3 20261103",
                "MMCore version 12.5.1", "mm2p0_pluginTest_v4.cfg",
                b.build().toJson(), plugin.toJson(), cameras, lasers, presets, positions);
    }

    @Test
    public void theFileNamesItsSchemaAndVersion() {
        final JsonObject json = sample();
        assertEquals("scape-setup", json.get("schema").getAsString());
        assertEquals(1, json.get("version").getAsInt());
    }

    @Test
    public void lsmsSettingsGoInVerbatim() {
        final JsonObject acquisition = sample().getAsJsonObject("acquisition");
        assertEquals(49.5, acquisition.getAsJsonObject("stageScan").get("firstViewAngle")
                .getAsDouble(), 0.0);
        assertTrue(acquisition.has("imagingCameraOrder"));
        assertTrue(sample().getAsJsonObject("plugin").has("liveViewOrientation"));
    }

    @Test
    public void aCameraCarriesItsRoiAsIntegersAndTheLiveViewsMirror() {
        final JsonObject camera = sample().getAsJsonArray("cameras").get(0).getAsJsonObject();
        assertEquals("Kinetix22-2", camera.get("name").getAsString());
        assertEquals("650", camera.getAsJsonObject("roi").get("x").toString());
        assertTrue(camera.get("flip_x").getAsBoolean());
        assertFalse(camera.get("flip_y").getAsBoolean());
    }

    @Test
    public void aPositionWithoutAPiezoEntryLeavesItOut() {
        final JsonArray positions = sample().getAsJsonArray("positions");
        assertTrue(positions.get(0).getAsJsonObject().has("piezo"));
        assertFalse(positions.get(1).getAsJsonObject().has("piezo"));
    }

    @Test
    public void binningReadsBothForms() {
        assertEquals(2, SetupFile.binning("2x2"));
        assertEquals(1, SetupFile.binning("1"));
    }

    @Test
    public void theSampleIsTheCommittedOne() throws Exception {
        // the format changed on purpose: copy target/sample.scape-setup.json over SAMPLE
        final File written = new File("target", "sample.scape-setup.json");
        written.getParentFile().mkdirs();
        SetupFile.writeJson(sample(), written);
        assertEquals(text(Paths.get(SAMPLE).toFile()), text(written));
    }

    /** The text with LF line ends: a Windows checkout may turn the committed file's into CRLF. */
    private static String text(final File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    @Test(expected = IllegalStateException.class)
    public void aPositionThatIsNotANumberIsRefused() {
        SetupFile.position("Pos_000", Double.NaN, 0.0, null, null);
    }

    @Test(expected = IllegalStateException.class)
    public void anAsymmetricBinningIsRefused() {
        SetupFile.binning("1x4");
    }

    @Test
    public void theFileGoesInTheExperimentsConfigFolderUnderThePrefix() throws Exception {
        final File experiment = tmp.newFolder("convallaria_001");
        assertEquals(new File(new File(experiment, "config"), "convallaria" + SetupFile.EXTENSION),
                SetupFile.target(experiment.getPath(), "convallaria"));
    }

    @Test
    public void anExperimentWithAnEmptyRawFolderTakesASetup() throws Exception {
        final File experiment = tmp.newFolder("convallaria_001");
        new File(experiment, "raw").mkdir();
        SetupFile.target(experiment.getPath(), "convallaria");
    }

    @Test(expected = IllegalStateException.class)
    public void anExperimentThatHasRunIsRefused() throws Exception {
        final File experiment = tmp.newFolder("convallaria_001");
        new File(new File(experiment, "raw"), "convallaria").mkdirs();
        SetupFile.target(experiment.getPath(), "convallaria");
    }

    @Test(expected = IllegalStateException.class)
    public void noSaveDirectoryIsRefused() {
        SetupFile.target("", "convallaria");
    }

    @Test(expected = IllegalStateException.class)
    public void noPrefixIsRefused() throws Exception {
        SetupFile.target(tmp.getRoot().getPath(), "");
    }

    @Test
    public void aPrefixThatIsNotAPlainNameIsRefused() {
        for (final String prefix : new String[] {"a/b", "a\\b", "..", "_x", "a b", "a.b"}) {
            try {
                SetupFile.target(tmp.getRoot().getPath(), prefix);
                throw new AssertionError(prefix + " was taken");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("prefix"));
            }
        }
    }
}
