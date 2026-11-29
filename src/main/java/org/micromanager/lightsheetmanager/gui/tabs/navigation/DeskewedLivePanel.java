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
 */
public class DeskewedLivePanel extends Panel {

    private static final SliceDepth[] DEPTHS = {
            SliceDepth.TOP, SliceDepth.MIDDLE, SliceDepth.BOTTOM};

    private final LightSheetManager model_;
    private final ComboBox<String> cmbCamera_;
    private final ComboBox<SliceDepth> cmbDepth_;
    private final Spinner spnScanUm_;
    private final Spinner spnExposureMs_;
    private final Button btnStartStop_;
    private final JLabel lblStatus_;
    // the EDT only
    private boolean running_;

    public DeskewedLivePanel(final LightSheetManager model) {
        super("Deskewed Live");
        model_ = Objects.requireNonNull(model);
        final ScapeAcquisitionSettings settings = model_.acquisitions().settings();

        cmbCamera_ = new ComboBox<>(model_.devices().imagingCameraNames(),
                model_.devices().firstActiveCameraName(), 120, 20);
        cmbDepth_ = new ComboBox<>(DEPTHS, SliceDepth.MIDDLE, 90, 20);
        spnScanUm_ = Spinner.createDoubleSpinner(currentScanUm(settings), 1.0, 10000.0, 10.0);
        spnExposureMs_ = Spinner.createDoubleSpinner(
                settings.slice().sampleExposure(), 0.25, 1000.0, 0.25);
        btnStartStop_ = new Button("Start Deskewed Live", 160, 30);
        lblStatus_ = new JLabel(" ");

        cmbCamera_.setToolTipText("The one camera this live run uses.");
        cmbDepth_.setToolTipText("The camera is cropped to " + LiveSliceRun.BAND_ROWS
                + " rows at this depth of its current crop, which is put back on Stop. Top is "
                + "the first camera rows.");
        spnScanUm_.setToolTipText("The scan along the sample, in µm, at the acquisition "
                + "settings' slice step. This run only.");
        spnExposureMs_.setToolTipText("The sample exposure per slice. This run only.");

        add(new JLabel("Camera:"), "");
        add(cmbCamera_, "wrap");
        add(new JLabel("Depth:"), "");
        add(cmbDepth_, "wrap");
        add(new JLabel("Scan (µm):"), "");
        add(spnScanUm_, "wrap");
        add(new JLabel("Exposure (ms):"), "");
        add(spnExposureMs_, "wrap");
        add(btnStartStop_, "span 2, wrap");
        add(lblStatus_, "span 2");

        btnStartStop_.registerListener(() -> {
            if (running_) {
                model_.acquisitions().requestStop();
                // the run ends first, then the crop goes back, which can take a while
                btnStartStop_.setEnabled(false);
                lblStatus_.setText("Stopping; putting the crop back...");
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

    private void start() {
        if (model_.acquisitions().isRunning()) {
            lblStatus_.setText("An acquisition is running.");
            return;
        }
        final ScapeAcquisitionSettings settings = model_.acquisitions().settings();
        final String role = cmbCamera_.getSelected();
        final SliceDepth depth = cmbDepth_.getSelected();
        final LiveSliceRun run;
        try {
            final double lateralUm = VolumeRange.lateralStepUm(
                    settings.volume().sliceStepSize(), settings.stageScan().firstViewAngle());
            run = new LiveSliceRun(role, spnExposureMs_.getDouble(),
                    VolumeRange.slicesFor(spnScanUm_.getDouble(), lateralUm));
        } catch (IllegalArgumentException e) {
            lblStatus_.setText(e.getMessage());
            return;
        }
        final CameraBase camera = model_.devices().device2(role, CameraBase.class).orElse(null);
        if (camera == null) {
            lblStatus_.setText("No camera is assigned to " + role + ".");
            return;
        }
        setRunning(true, "Cropping " + camera.getDeviceName() + "...");
        btnStartStop_.setEnabled(false); // until the run is requested, there is nothing to stop
        // off the EDT: an ROI change can take a long time (77 s once at the rig, D-73)
        new Thread(() -> runLive(camera, depth, run), "LSM deskewed live").start();
    }

    private void runLive(final CameraBase camera, final SliceDepth depth,
                         final LiveSliceRun run) {
        final Rectangle saved = camera.getROI();
        if (saved.width <= 0 || saved.height <= 0) {
            finished("Could not read the crop of " + camera.getDeviceName() + ".");
            return;
        }
        final Rectangle band = LiveSliceRun.band(saved, depth);
        if (!camera.setROI(band)) {
            restore(camera, saved);
            finished(camera.getDeviceName() + " refused a band of " + band.height + " rows at row "
                    + band.y + "; see the CoreLog.");
            return;
        }
        String end = "Stopped.";
        try {
            final Future<?> done = model_.acquisitions().requestLiveSlice(run);
            SwingUtilities.invokeLater(() -> {
                btnStartStop_.setEnabled(true);
                lblStatus_.setText("Running: " + camera.getDeviceName() + ", rows " + band.y
                        + " to " + (band.y + band.height - 1) + ".");
            });
            done.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            end = "Interrupted.";
        } catch (ExecutionException e) {
            end = "Failed: " + e.getCause();
        } finally {
            restore(camera, saved);
        }
        finished(end);
    }

    private void restore(final CameraBase camera, final Rectangle saved) {
        if (!camera.setROI(saved)) {
            model_.studio().logs().showError("Deskewed live could not put the crop of "
                    + camera.getDeviceName() + " back to " + saved.width + " x " + saved.height
                    + " at (" + saved.x + ", " + saved.y + "); set it on the Camera tab.");
        }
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
        spnScanUm_.setEnabled(!running);
        spnExposureMs_.setEnabled(!running);
        lblStatus_.setText(status);
    }
}
