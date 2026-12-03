package org.micromanager.lightsheetmanager.gui.tabs.navigation;

import java.awt.Rectangle;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.micromanager.lightsheetmanager.LightSheetManager;
import org.micromanager.lightsheetmanager.api.internal.ScapeAcquisitionSettings;
import org.micromanager.lightsheetmanager.gui.components.Button;
import org.micromanager.lightsheetmanager.gui.components.CheckBox;
import org.micromanager.lightsheetmanager.gui.components.ComboBox;
import org.micromanager.lightsheetmanager.gui.components.Panel;
import org.micromanager.lightsheetmanager.gui.components.Spinner;
import org.micromanager.lightsheetmanager.gui.tabs.experiment.VolumeRange;
import org.micromanager.lightsheetmanager.liveview.SliceDepth;
import org.micromanager.lightsheetmanager.model.acquisitions.LiveSliceRun;
import org.micromanager.lightsheetmanager.model.devices.cameras.CameraBase;

/**
 * Deskewed live: volumes back to back from one camera, cropped to a band at the chosen depth,
 * shown as a slice parallel to the coverslip and never saved. Channels, lasers and everything
 * else come from the acquisition settings; the scan and exposure here apply to this run only.
 * Minimize keeps the acquisition settings' timing and fills each slice with exposure.
 */
public class DeskewedLivePanel extends Panel {

    private static final SliceDepth[] DEPTHS = {
            SliceDepth.TOP, SliceDepth.MIDDLE, SliceDepth.BOTTOM};
    // the Experiment Setup tab's Volume panel's choice, with its words
    private static final String EFFECTIVE = "Effective range";
    private static final String ACTUAL = "Actual range";

    private final LightSheetManager model_;
    private final ComboBox<String> cmbCamera_;
    private final ComboBox<SliceDepth> cmbDepth_;
    private final ComboBox<String> cmbBinning_;
    // the factors cmbBinning_ lists, in its order; the EDT only
    private int[] binnings_ = new int[0];
    private final ComboBox<String> cmbMeaning_;
    private final Spinner spnScanUm_;
    private final JLabel lblScan_;
    private final Spinner spnExposureMs_;
    private final CheckBox cbxMinimize_;
    private final CheckBox cbxKeepBand_;
    private final Button btnStartStop_;
    private final JLabel lblStatus_;
    // the EDT only
    private boolean running_;
    // read by the run's thread when the run ends
    private volatile boolean keepBand_;
    // the camera Keep deskewed live settings left at the live binning and band; null if none
    private volatile Kept kept_;

    /** A camera left at a live run's binning and band, with what to put back. */
    private static final class Kept {
        final CameraBase camera;
        final int binning;
        final Rectangle roi;
        final int liveBinning;

        Kept(final CameraBase camera, final int binning, final Rectangle roi,
             final int liveBinning) {
            this.camera = camera;
            this.binning = binning;
            this.roi = roi;
            this.liveBinning = liveBinning;
        }
    }

    public DeskewedLivePanel(final LightSheetManager model) {
        super("Deskewed Live");
        model_ = Objects.requireNonNull(model);
        final ScapeAcquisitionSettings settings = model_.acquisitions().settings();

        cmbCamera_ = new ComboBox<>(model_.devices().imagingCameraNames(),
                model_.devices().firstActiveCameraName(), 120, 20);
        cmbDepth_ = new ComboBox<>(DEPTHS, SliceDepth.MIDDLE, 90, 20);
        cmbBinning_ = new ComboBox<>(new String[0], null, 90, 20);
        cmbMeaning_ = new ComboBox<>(new String[] {EFFECTIVE, ACTUAL},
                model_.pluginSettings().isVolumeFullCoverage() ? EFFECTIVE : ACTUAL, 125, 22);
        spnScanUm_ = Spinner.createDoubleSpinner(currentScanUm(settings), 1.0, 10000.0, 10.0);
        lblScan_ = new JLabel(" ");
        spnExposureMs_ = Spinner.createDoubleSpinner(
                settings.slice().sampleExposure(), 0.25, 1000.0, 0.25);
        cbxMinimize_ = new CheckBox("Minimize", false);
        cbxKeepBand_ = new CheckBox("Keep deskewed live settings", false);
        btnStartStop_ = new Button("Start Deskewed Live", 160, 30);
        lblStatus_ = new JLabel(" ");

        cmbCamera_.setToolTipText("The one camera this live run uses.");
        cmbDepth_.setToolTipText("The camera is cropped to " + LiveSliceRun.BAND_SENSOR_ROWS
                + " sensor rows at this depth of its current crop, which is restored on Stop. "
                + "Top is the first camera rows.");
        cmbBinning_.setToolTipText("This run only; the camera's binning is restored on Stop. "
                + "The readout follows the sensor rows, so binning alone is not faster: it puts "
                + "more light in each pixel (4x4 gets 4 times what 2x2 gets), so a shorter "
                + "exposure gives the same image.");
        cmbMeaning_.setToolTipText("Effective range: the region every row of the band covers; "
                + "the scan adds g = half the band height x pixel size x sin(angle) at both ends. "
                + "Actual range: the scan itself, 2g included. This run only.");
        spnScanUm_.setToolTipText("Length along the scan, at the acquisition settings' slice "
                + "step. This run only.");
        spnExposureMs_.setToolTipText("The sample exposure per slice. This run only.");
        cbxMinimize_.setToolTipText("Keep the acquisition settings' timing, Advanced Timing "
                + "included, and expose for all of each slice but the cropped camera's readout. "
                + "The exposure used is in the CoreLog. This run only.");
        cbxKeepBand_.setToolTipText("After Stop, leave the camera at the live binning and crop, "
                + "so the next Start begins at once: the camera driver can take up to a minute "
                + "to leave them. Other acquisitions are refused until it is unticked, which "
                + "restores the camera's original binning and crop.");

        // the settings on the left, Start and the status on their right: the tab is wider than
        // it is tall, and rows added below the settings fell off the window's bottom
        final Panel settingsPanel = new Panel();
        settingsPanel.add(new JLabel("Camera:"), "");
        settingsPanel.add(cmbCamera_, "wrap");
        settingsPanel.add(new JLabel("Depth:"), "");
        settingsPanel.add(cmbDepth_, "wrap");
        settingsPanel.add(new JLabel("Binning:"), "");
        settingsPanel.add(cmbBinning_, "wrap");
        settingsPanel.add(cmbMeaning_, "");
        settingsPanel.add(spnScanUm_, "split 2");
        settingsPanel.add(new JLabel("µm"), "wrap");
        settingsPanel.add(lblScan_, "span 2, w 250!, wrap");
        settingsPanel.add(new JLabel("Exposure (ms):"), "");
        settingsPanel.add(spnExposureMs_, "split 2");
        settingsPanel.add(cbxMinimize_, "");
        final Panel runPanel = new Panel();
        runPanel.add(btnStartStop_, "wrap");
        runPanel.add(cbxKeepBand_, "wrap");
        runPanel.add(lblStatus_, "w 260!");
        add(settingsPanel, "top");
        add(runPanel, "top, gapleft 20");

        spnScanUm_.registerListener(this::showScan);
        cmbMeaning_.registerListener(this::showScan);
        cmbCamera_.registerListener(() -> {
            showBinnings();
            showScan();
        });
        showBinnings();
        showScan();

        cbxMinimize_.registerListener(() -> spnExposureMs_.setEnabled(!cbxMinimize_.isSelected()));

        cbxKeepBand_.registerListener(() -> {
            keepBand_ = cbxKeepBand_.isSelected();
            final Kept kept = kept_;
            if (!keepBand_ && kept != null && !running_) {
                setRunning(true, restoring(kept.camera, kept.binning, kept.roi));
                btnStartStop_.setEnabled(false);
                new Thread(() -> finished(restored(kept.camera, kept.binning, kept.roi,
                        putBack(kept))), "LSM deskewed live").start();
            }
        });

        btnStartStop_.registerListener(() -> {
            if (running_) {
                model_.acquisitions().requestStop();
                btnStartStop_.setEnabled(false);
                showStatus("Stopping...");
            } else {
                start();
            }
        });
    }

    private static double currentScanUm(final ScapeAcquisitionSettings settings) {
        try {
            return VolumeRange.rangeFor(settings.volume().slicesPerView(),
                    VolumeRange.lateralStepUm(settings.volume().sliceStepSize(),
                            settings.stageScan().firstViewAngle()));
        } catch (IllegalArgumentException e) {
            return 100.0; // no valid angle yet: the Start check names the problem
        }
    }

    private CameraBase camera(final String role) {
        return role == null ? null : model_.devices().device2(role, CameraBase.class).orElse(null);
    }

    /** The camera's binning factor, or 0 if it cannot be read. */
    private static int binningOf(final CameraBase camera) {
        try {
            return camera.getBinning();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Lists the binnings the chosen camera offers, with its current one selected. */
    private void showBinnings() {
        final CameraBase camera = camera(cmbCamera_.getSelected());
        cmbBinning_.removeAllItems();
        binnings_ = camera == null ? new int[0] : camera.getAllowedBinnings();
        for (final int factor : binnings_) {
            cmbBinning_.addItem(factor + "x" + factor);
        }
        final int current = camera == null ? 0 : binningOf(camera);
        for (int i = 0; i < binnings_.length; i++) {
            if (binnings_[i] == current) {
                cmbBinning_.setSelectedIndex(i);
            }
        }
    }

    /** The binning chosen for the run, or 0 if none is listed. */
    private int chosenBinning() {
        final int index = cmbBinning_.getSelectedIndex();
        return index >= 0 && index < binnings_.length ? binnings_[index] : 0;
    }

    /**
     * The slices for the scan typed. The band's reach g comes from its sensor rows and the
     * unbinned pixel size, so it is the same at every binning.
     */
    private int slices(final ScapeAcquisitionSettings settings, final String role) {
        final double[] band = bandSensorRowsAndPixel(role);
        return LiveSliceRun.slicesFor(spnScanUm_.getDouble(),
                EFFECTIVE.equals(cmbMeaning_.getSelected()), (int) band[0], band[1],
                settings.stageScan().firstViewAngle(), settings.volume().sliceStepSize());
    }

    /**
     * The band's height in sensor rows ({@link LiveSliceRun#BAND_SENSOR_ROWS}, or the crop if
     * lower) and the unbinned pixel size; zeros if the crop, binning or pixel size is unknown.
     */
    private double[] bandSensorRowsAndPixel(final String role) {
        final CameraBase camera = camera(role);
        if (camera == null) {
            return new double[] {0, 0};
        }
        final int binning = binningOf(camera);
        try {
            // from the Core, not CameraBase.getROI, which shows an error dialog on a failed read
            final Rectangle roi = model_.studio().core().getROI(camera.getDeviceName());
            // the Core camera's preset times the Core camera's binning, which may not be this
            // camera's (MMCore.cpp:5954-5960, mmCoreAndDevices @ 61567cf)
            final double pixel = model_.studio().core().getPixelSizeUm();
            final int coreBinning = coreCameraBinning();
            if (roi == null || binning < 1 || coreBinning < 1 || !(pixel > 0.0)) {
                return new double[] {0, 0};
            }
            return new double[] {
                    Math.min(LiveSliceRun.BAND_SENSOR_ROWS, roi.height * binning),
                    pixel / coreBinning};
        } catch (Exception e) {
            return new double[] {0, 0};
        }
    }

    /** The Core camera's binning if it is an imaging camera, else 0: its pixel size is not ours. */
    private int coreCameraBinning() throws Exception {
        final String coreCamera = model_.studio().core().getCameraDevice();
        for (final String role : model_.devices().imagingCameraNames()) {
            final CameraBase camera = camera(role);
            if (camera != null && camera.getDeviceName().equals(coreCamera)) {
                return binningOf(camera);
            }
        }
        return 0;
    }

    /** Both ranges the slices give, as the Experiment Setup tab's Volume panel shows them. */
    private void showScan() {
        final ScapeAcquisitionSettings settings = model_.acquisitions().settings();
        final String role = cmbCamera_.getSelected();
        final double alpha = settings.stageScan().firstViewAngle();
        try {
            final int slices = slices(settings, role);
            final double lateral = VolumeRange.lateralStepUm(
                    settings.volume().sliceStepSize(), alpha);
            final double actual = VolumeRange.rangeFor(slices, lateral);
            final double[] band = bandSensorRowsAndPixel(role);
            final int rows = (int) band[0];
            final String reach = rows > 0
                    ? String.format(", effective %.1f µm<br>g %.1f µm for %d sensor rows, ",
                            actual - 2 * VolumeRange.extraPerEndUm(rows, band[1], alpha),
                            VolumeRange.extraPerEndUm(rows, band[1], alpha), rows)
                    : "<br>";
            lblScan_.setText(String.format("<html>%d slices: actual %.1f µm%s"
                    + "%.3f µm along the scan</html>", slices, actual, reach, lateral));
        } catch (IllegalArgumentException e) {
            lblScan_.setText("<html>" + e.getMessage().replace("<", "&lt;") + "</html>");
        }
    }

    private void start() {
        if (model_.acquisitions().isRunning()) {
            showStatus("An acquisition is running.");
            return;
        }
        final ScapeAcquisitionSettings settings = model_.acquisitions().settings();
        final String role = cmbCamera_.getSelected();
        final SliceDepth depth = cmbDepth_.getSelected();
        final LiveSliceRun run;
        try {
            run = new LiveSliceRun(role, spnExposureMs_.getDouble(), slices(settings, role),
                    cbxMinimize_.isSelected());
        } catch (IllegalArgumentException e) {
            showStatus(e.getMessage());
            return;
        }
        final CameraBase camera = camera(role);
        if (camera == null) {
            showStatus("No camera is assigned to " + role + ".");
            return;
        }
        final int binning = chosenBinning();
        if (binning < 1) {
            showStatus(camera.getDeviceName() + " lists no binning.");
            return;
        }
        setRunning(true, "Cropping " + camera.getDeviceName() + "...");
        btnStartStop_.setEnabled(false); // until the run is requested, there is nothing to stop
        // off the EDT: an ROI change can take a long time (77 s once at the rig, D-73)
        new Thread(() -> runLive(camera, depth, binning, run), "LSM deskewed live").start();
    }

    private void runLive(final CameraBase camera, final SliceDepth depth, final int binning,
                         final LiveSliceRun run) {
        // refuse other runs from now: the camera is at the live binning and band before the
        // live run starts, and a crop change can take a minute (D-73)
        model_.acquisitions().setLiveBandKept("Deskewed Live is setting up "
                + camera.getDeviceName() + "; wait for it, or Stop it, before an acquisition.");
        final Kept previous = kept_;
        final int savedBinning;
        final Rectangle saved;
        if (previous != null && previous.camera == camera && previous.liveBinning == binning) {
            // still at this binning and a band from the last run: what to put back is known
            savedBinning = previous.binning;
            saved = previous.roi;
        } else {
            if (previous != null) {
                status(restoring(previous.camera, previous.binning, previous.roi));
                putBack(previous);
            }
            savedBinning = binningOf(camera);
            saved = camera.getROI();
            if (savedBinning < 1 || saved.width <= 0 || saved.height <= 0) {
                model_.acquisitions().setLiveBandKept(null);
                finished("Could not read the binning and crop of " + camera.getDeviceName()
                        + ".");
                return;
            }
            if (binning != savedBinning && !camera.setBinning(binning)) {
                restore(camera, savedBinning, saved);
                model_.acquisitions().setLiveBandKept(null);
                finished(camera.getDeviceName() + " refused binning " + binning + "x" + binning
                        + "; see the CoreLog.");
                return;
            }
        }
        // a binning change can reset the crop, so the band is cut from the saved one, rebinned
        final Rectangle band = LiveSliceRun.band(
                LiveSliceRun.rebin(saved, savedBinning, binning), depth, binning);
        if (!band.equals(camera.getROI()) && !camera.setROI(band)) {
            kept_ = null;
            model_.acquisitions().setLiveBandKept(null);
            restore(camera, savedBinning, saved);
            finished(camera.getDeviceName() + " refused a band of " + band.height + " rows at row "
                    + band.y + "; see the CoreLog.");
            return;
        }
        String end = "Stopped.";
        try {
            final Future<?> done = model_.acquisitions().requestLiveSlice(run);
            SwingUtilities.invokeLater(() -> {
                btnStartStop_.setEnabled(true);
                showStatus("Running: " + camera.getDeviceName() + " at " + binning + "x"
                        + binning + ", rows " + band.y + " to " + (band.y + band.height - 1)
                        + ".");
            });
            done.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            end = "Interrupted.";
        } catch (ExecutionException e) {
            end = "Failed: " + e.getCause();
        } finally {
            if (keepBand_) {
                kept_ = new Kept(camera, savedBinning, saved, binning);
                final String live = settings(binning, band);
                model_.acquisitions().setLiveBandKept(camera.getDeviceName() + " still has the "
                        + "Deskewed Live settings (" + live + "). Untick Keep deskewed live "
                        + "settings on the Navigation tab to restore its original binning and "
                        + "crop before an acquisition.");
                end += " " + camera.getDeviceName() + " keeps the live settings (" + live
                        + "); untick Keep deskewed live settings to restore its original ones.";
            } else {
                status(restoring(camera, savedBinning, saved));
                kept_ = null;
                end += " " + restored(camera, savedBinning, saved,
                        restore(camera, savedBinning, saved));
                model_.acquisitions().setLiveBandKept(null);
            }
        }
        finished(end);
    }

    /** Restores a kept camera's original binning and crop, and lifts the refusal. */
    private boolean putBack(final Kept kept) {
        final boolean ok = restore(kept.camera, kept.binning, kept.roi);
        kept_ = null;
        model_.acquisitions().setLiveBandKept(null);
        return ok;
    }

    private void status(final String text) {
        SwingUtilities.invokeLater(() -> showStatus(text));
    }

    /** The status line, wrapped to its width. EDT only. */
    private void showStatus(final String text) {
        lblStatus_.setText("<html>" + text.replace("<", "&lt;") + "</html>");
    }

    /**
     * Restores the camera's original binning first, since setting it can reset the crop, then
     * its original crop.
     *
     * @return true if both were restored; each failure has shown an error
     */
    private boolean restore(final CameraBase camera, final int savedBinning,
                            final Rectangle saved) {
        boolean ok = true;
        if (binningOf(camera) != savedBinning && !camera.setBinning(savedBinning)) {
            ok = false;
            model_.studio().logs().showError("Deskewed live could not restore the original "
                    + "binning of " + camera.getDeviceName() + " (" + savedBinning + "x"
                    + savedBinning + "); set it on the Camera tab.");
        }
        if (!camera.setROI(saved)) {
            ok = false;
            model_.studio().logs().showError("Deskewed live could not restore the original crop "
                    + "of " + camera.getDeviceName() + " (" + saved.width + " x " + saved.height
                    + " at " + saved.x + ", " + saved.y + "); set it on the Camera tab.");
        }
        return ok;
    }

    /** A binning and crop in words, e.g. "2x2, 1200 x 1200 crop". */
    private static String settings(final int binning, final Rectangle roi) {
        return binning + "x" + binning + ", " + roi.width + " x " + roi.height + " crop";
    }

    private static String restoring(final CameraBase camera, final int binning,
                                    final Rectangle roi) {
        return "Restoring the original settings of " + camera.getDeviceName() + " ("
                + settings(binning, roi) + "); the camera driver can take up to a minute.";
    }

    private static String restored(final CameraBase camera, final int binning,
                                   final Rectangle roi, final boolean ok) {
        return ok ? camera.getDeviceName() + " is back to its original settings ("
                + settings(binning, roi) + ")."
                : "Could not restore all original settings of " + camera.getDeviceName()
                + "; see the error.";
    }

    private void finished(final String status) {
        SwingUtilities.invokeLater(() -> setRunning(false, status));
    }

    private void setRunning(final boolean running, final String status) {
        running_ = running;
        btnStartStop_.setEnabled(true);
        btnStartStop_.setText(running ? "Stop Deskewed Live" : "Start Deskewed Live");
        cmbCamera_.setEnabled(!running);
        cmbDepth_.setEnabled(!running);
        cmbBinning_.setEnabled(!running);
        cmbMeaning_.setEnabled(!running);
        spnScanUm_.setEnabled(!running);
        spnExposureMs_.setEnabled(!running && !cbxMinimize_.isSelected());
        cbxMinimize_.setEnabled(!running);
        showStatus(status);
        if (!running) {
            showBinnings(); // the camera's own binning again, as put back
        }
    }
}
