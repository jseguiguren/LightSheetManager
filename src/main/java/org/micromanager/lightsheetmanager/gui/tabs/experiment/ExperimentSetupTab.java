package org.micromanager.lightsheetmanager.gui.tabs.experiment;

import java.awt.Component;
import java.awt.Container;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Future;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.filechooser.FileNameExtensionFilter;
import org.micromanager.Studio;
import org.micromanager.lightsheetmanager.LightSheetManager;
import org.micromanager.lightsheetmanager.LightSheetManagerFrame;
import org.micromanager.lightsheetmanager.api.AcquisitionSettings;
import org.micromanager.lightsheetmanager.api.internal.ScapeAcquisitionSettings;
import org.micromanager.lightsheetmanager.gui.components.Button;
import org.micromanager.lightsheetmanager.gui.components.CheckBox;
import org.micromanager.lightsheetmanager.gui.components.ComboBox;
import org.micromanager.lightsheetmanager.gui.components.ListeningPanel;
import org.micromanager.lightsheetmanager.gui.components.Panel;
import org.micromanager.lightsheetmanager.gui.components.SettingsListener;
import org.micromanager.lightsheetmanager.gui.components.Spinner;
import org.micromanager.lightsheetmanager.gui.tabs.acquisition.CameraPanel;
import org.micromanager.lightsheetmanager.gui.tabs.acquisition.DurationPanel;
import org.micromanager.lightsheetmanager.gui.tabs.acquisition.StatusPanel;
import org.micromanager.lightsheetmanager.gui.tabs.acquisition.SavePanel;
import org.micromanager.lightsheetmanager.gui.tabs.acquisition.TimePointsPanel;
import org.micromanager.lightsheetmanager.gui.tabs.channels.ChannelTablePanel;
import org.micromanager.lightsheetmanager.gui.utils.DialogUtils;
import org.micromanager.lightsheetmanager.model.devices.cameras.CameraBase;

/**
 * Everything needed to find a sample and choose its imaging settings, on one tab: the cameras,
 * one exposure for every active camera, the volume, channels, time points, positions and the
 * devices of Micro-Manager's configuration groups, with Snap, Live and a test volume. It edits
 * the same acquisition settings as the Acquisition tab, so the two always agree.
 */
public class ExperimentSetupTab extends Panel implements ListeningPanel, SettingsListener {

    private final LightSheetManager model_;
    private final LightSheetManagerFrame frame_;
    // the cameras take the exposure once the spinner has settled, not at every step
    private final Timer exposureCommit_;

    private Spinner spnExposure_;
    private boolean refreshingExposure_;
    private CheckBox cbxUseChannels_;
    private ChannelTablePanel pnlChannels_;
    private CheckBox cbxUseTimePoints_;
    private TimePointsPanel pnlTimePoints_;
    private CheckBox cbxUseMultiplePositions_;
    private PositionsPanel pnlPositions_;
    private DevicesPanel pnlDevices_;
    private PiezoFocusPanel pnlPiezo_;
    private CropPanel pnlCrop_;
    private Panel pnlLeft_;
    private Panel pnlCenter_;

    private Button btnSnap_;
    private Button btnLive_;
    private Button btnTestVolume_;
    private Button btnStop_;
    private Button btnStart_;
    private boolean running_;
    // a Test autofocus drives the hardware without an LSM run: lock as for one
    private boolean busy_;
    // the controls a run disabled, enabled again when it ends; the others stay as they were
    private final List<Component> lockedByRun_ = new ArrayList<>();
    // runs can also start from the Acquisition tab or from a script
    private final Timer runPoll_;

    public ExperimentSetupTab(final LightSheetManager model, final LightSheetManagerFrame frame) {
        model_ = Objects.requireNonNull(model);
        frame_ = Objects.requireNonNull(frame);
        exposureCommit_ = new Timer(400, e -> setCameraExposure(spnExposure_.getDouble()));
        exposureCommit_.setRepeats(false);
        createUserInterface();
        createEventHandlers();
        model_.userSettings().addChangeListener(this);
        runPoll_ = new Timer(200, e -> {
            showRunning(model_.acquisitions().isRunning() || busy_);
            // Live can also be started and stopped from Micro-Manager's own window
            btnLive_.setText(model_.studio().live().isLiveModeOn() ? "Stop Live" : "Live");
        });
    }

    @Override
    public void addNotify() {
        super.addNotify();
        runPoll_.start();
    }

    @Override
    public void removeNotify() {
        // the plugin window closed: stop asking a model that is going away
        runPoll_.stop();
        exposureCommit_.stop();
        super.removeNotify();
    }

    private void createUserInterface() {
        final ScapeAcquisitionSettings settings = model_.acquisitions().settings();
        setMigLayout("", "[]10[]10[]", "[]10[]5[]");

        pnlLeft_ = new Panel();
        pnlLeft_.setMigLayout("insets 0", "[]", "[]5[]");
        pnlCenter_ = new Panel();
        pnlCenter_.setMigLayout("insets 0", "[]", "[]5[]");
        final Panel pnlRight = new Panel();
        pnlRight.setMigLayout("insets 0", "[]", "[]5[]");

        final Panel pnlExposure = new Panel("Exposure");
        spnExposure_ = Spinner.createDoubleSpinner(
                settings.slice().sampleExposure(), 0.01, 10000.0, 0.25, 6);
        spnExposure_.setToolTipText("One exposure for every active imaging camera: the "
                + "acquisition's sample exposure, and the cameras' exposure for Snap and Live.");
        pnlExposure.add(new JLabel("Exposure [ms]:"), "");
        pnlExposure.add(spnExposure_, "");

        // the cameras, and their crop: one tab each, they share the column's space
        final JTabbedPane tabsCameras = new JTabbedPane();
        tabsCameras.addTab("Cameras", new CameraPanel(model_));
        pnlCrop_ = new CropPanel(model_, busy -> {
            busy_ = busy; // a crop being applied: lock as for a run
            showRunning(model_.acquisitions().isRunning() || busy);
        });
        tabsCameras.addTab("Crop", pnlCrop_);
        tabsCameras.addChangeListener(e -> pnlCrop_.refresh());
        pnlLeft_.add(tabsCameras, "growx, wrap");
        pnlLeft_.add(pnlExposure, "growx, wrap");
        pnlLeft_.add(new VolumeRangePanel(model_), "growx, wrap");
        pnlLeft_.add(new SavePanel(model_, frame_), "growx");

        cbxUseChannels_ = new CheckBox("Channels", settings.channels().enabled());
        pnlChannels_ = new ChannelTablePanel(model_, cbxUseChannels_);
        pnlChannels_.setItemsEnabled(settings.channels().enabled());
        pnlChannels_.setAbsoluteSize(280, 300);
        cbxUseTimePoints_ = new CheckBox("Time Points", settings.isUsingTimePoints());
        pnlTimePoints_ = new TimePointsPanel(model_, cbxUseTimePoints_);
        pnlTimePoints_.setPanelEnabled(settings.isUsingTimePoints());
        cbxUseMultiplePositions_ = new CheckBox(
                "Use multiple positions", settings.isUsingMultiplePositions());
        cbxUseMultiplePositions_.setToolTipText("Acquire at every position of the Stage "
                + "Position List.");
        pnlPositions_ = new PositionsPanel(model_);

        pnlCenter_.add(pnlChannels_, "wrap");
        pnlCenter_.add(pnlTimePoints_, "growx, wrap");
        pnlCenter_.add(cbxUseMultiplePositions_, "wrap");
        pnlCenter_.add(pnlPositions_, "growx");

        pnlDevices_ = new DevicesPanel(model_);
        final JScrollPane scrDevices = new JScrollPane(pnlDevices_);
        scrDevices.setBorder(null);
        scrDevices.getVerticalScrollBar().setUnitIncrement(16);

        final Panel pnlButtons = new Panel();
        btnStart_ = new Button("Start acquisition", 140, 30);
        btnStart_.setToolTipText("Start an acquisition with these settings, as the Acquisition "
                + "tab's Start Acquisition does; Stop ends it.");
        btnSnap_ = new Button("Snap", 90, 30);
        btnLive_ = new Button("Live", 90, 30);
        btnTestVolume_ = new Button("Test volume", 110, 30);
        btnStop_ = new Button("Stop", 90, 30);
        btnSnap_.setToolTipText("Snap the active cameras, flipped as set on the Cameras tab.");
        btnLive_.setToolTipText("Start or stop Live, flipped as set on the Cameras tab.");
        btnLive_.setText(model_.studio().live().isLiveModeOn() ? "Stop Live" : "Live");
        btnTestVolume_.setToolTipText("Acquire one volume with these settings, without saving "
                + "it, flipped as set on the Cameras tab.");
        btnStop_.setToolTipText("Stop the acquisition or the Test autofocus in progress.");
        // one row under the columns; Live camera and Send sit beside Durations, where there is room
        pnlButtons.add(btnStart_, "");
        pnlButtons.add(btnTestVolume_, "");
        pnlButtons.add(btnStop_, "");
        pnlButtons.add(btnSnap_, "gapleft 20");
        pnlButtons.add(btnLive_, "");
        final Panel pnlSide = new Panel();
        pnlSide.setMigLayout("insets 0", "[]", "[]5[]");
        final Button btnSend = new Button("Send to scapecontrol", 160, 30);
        btnSend.setToolTipText("Save these settings, the autofocus setup included, to "
                + "Micro-Manager's profile, where scapecontrol's import_setup and autofocus "
                + "read them (also done when LSM closes). If a setup file was saved, it is "
                + "replaced with these settings too.");
        btnSend.registerListener(this::sendToScapecontrol);
        final Button btnSaveSetup = new Button("Save setup...", 160, 30);
        btnSaveSetup.setToolTipText("Save this setup to a file, for scapecontrol to run from: "
                + "the settings, each camera's crop and mirror, the Devices and the positions. "
                + "Also sends the settings to scapecontrol, as Send does.");
        btnSaveSetup.registerListener(() -> saveSetup(null));
        final ComboBox<String> cmbLiveCamera = pnlDevices_.liveCameraControl();
        if (cmbLiveCamera != null) {
            cmbLiveCamera.setToolTipText("Switch the camera Live shows; Live keeps running.");
            pnlSide.add(new JLabel("Live camera:"), "wrap");
            pnlSide.add(cmbLiveCamera, "wrap");
        }
        pnlSide.add(btnSend, "gaptop 5, wrap");
        pnlSide.add(btnSaveSetup, "");

        pnlPiezo_ = new PiezoFocusPanel(model_, busy -> {
            busy_ = busy;
            frame_.setTabsEnabled(!busy); // no run from another tab during the test
            showRunning(model_.acquisitions().isRunning() || busy);
        });
        // two sub-tabs share the right column: stacked, they did not fit the window
        final JTabbedPane tabsRight = new JTabbedPane();
        // devices first: they are set up before the piezo and its autofocus
        tabsRight.addTab("Devices", scrDevices);
        tabsRight.addTab("Piezo / Autofocus", pnlPiezo_);
        pnlRight.add(tabsRight, "w 360!, h 430!, wrap");
        pnlRight.add(new DurationPanel(model_), "split 2, aligny top");
        pnlRight.add(pnlSide, "gapleft 10, aligny top");

        add(pnlLeft_, "aligny top");
        add(pnlCenter_, "aligny top");
        add(pnlRight, "aligny top, wrap");
        // under all three columns, as on the Acquisition tab, and the run's status under them
        add(pnlButtons, "span 3, center, wrap");
        add(new StatusPanel(model_, true), "span 3, center, w 640!");
        btnStop_.setEnabled(false);
        showRunning(model_.acquisitions().isRunning());
    }

    private void createEventHandlers() {
        spnExposure_.registerListener(() -> {
            if (!refreshingExposure_) {
                setSampleExposure(spnExposure_.getDouble());
            }
        });
        cbxUseChannels_.registerListener(() -> {
            final boolean selected = cbxUseChannels_.isSelected();
            model_.acquisitions().settingsBuilder().channelBuilder().enabled(selected);
            model_.acquisitions().updateDurationLabels();
            pnlChannels_.setItemsEnabled(selected);
        });
        cbxUseTimePoints_.registerListener(() -> {
            final boolean selected = cbxUseTimePoints_.isSelected();
            model_.acquisitions().settingsBuilder().useTimePoints(selected);
            model_.acquisitions().updateDurationLabels();
            pnlTimePoints_.setPanelEnabled(selected);
        });
        cbxUseMultiplePositions_.registerListener(() -> {
            model_.acquisitions().settingsBuilder()
                    .useMultiplePositions(cbxUseMultiplePositions_.isSelected());
            model_.acquisitions().updateDurationLabels();
        });
        btnSnap_.registerListener(() -> model_.studio().live().snap(true));
        btnLive_.registerListener(() -> model_.studio().live().setLiveModeOn(
                !model_.studio().live().isLiveModeOn()));
        btnTestVolume_.registerListener(() -> startRun(true));
        btnStop_.registerListener(() -> {
            if (busy_) {
                pnlPiezo_.cancel(); // a Test autofocus: it puts everything back as it stops
            }
            // confirm first, as the Acquisition tab does: one stray click discards a run
            if (model_.acquisitions().isRunning() && DialogUtils.showYesNoDialog(this,
                    "Stop Acquisition", "Stop the current acquisition?")
                    && model_.acquisitions().isRunning()) {
                model_.acquisitions().requestStop();
            }
        });
        btnStart_.registerListener(() -> startRun(false));
    }

    /**
     * Sets the acquisition's sample exposure, then, once the spinner settles, every active
     * imaging camera's, so Live shows what a run records. Refused during a run, when LSM owns
     * both.
     */
    private void setSampleExposure(final double exposureMs) {
        if (model_.acquisitions().isRunning()) {
            showSettings();
            return;
        }
        model_.acquisitions().settingsBuilder().sliceBuilder().sampleExposure(exposureMs);
        model_.acquisitions().updateDurationLabels();
        exposureCommit_.restart();
    }

    private void setCameraExposure(final double exposureMs) {
        if (model_.acquisitions().isRunning()) {
            return;
        }
        final Studio studio = model_.studio();
        // Studio's way to change the exposure under Live: suspend, change, resume
        studio.live().setSuspended(true);
        try {
            for (final CameraBase camera : model_.devices().activeImagingCameras().values()) {
                camera.setExposure(exposureMs);
            }
        } finally {
            studio.live().setSuspended(false);
        }
        studio.app().refreshGUIFromCache();
    }

    /** A test volume (never saved) or an acquisition, with these settings. */
    private void startRun(final boolean testVolume) {
        if (model_.studio().live().isLiveModeOn()) {
            model_.studio().live().setLiveModeOn(false);
        }
        if (model_.acquisitions().isRunning()) {
            return; // the lock has not caught up with a run that just started
        }
        // the cameras take a pending exposure before the run, not during it
        if (exposureCommit_.isRunning()) {
            exposureCommit_.stop();
            setCameraExposure(spnExposure_.getDouble());
        }
        runAndWait(testVolume
                ? model_.acquisitions().requestTestAcquisition()
                : model_.acquisitions().requestRun());
    }

    /** Locks the tabs until the run ends, as the Acquisition tab's buttons do. */
    private void runAndWait(final Future<?> finished) {
        frame_.setTabsEnabled(false); // no second run from another tab meanwhile
        showRunning(true);
        final Thread waiter = new Thread(() -> {
            try {
                finished.get();
            } catch (Exception e) {
                model_.logging().reportError(e, "The acquisition ended with an error");
            }
            SwingUtilities.invokeLater(() -> {
                frame_.setTabsEnabled(true);
                showRunning(model_.acquisitions().isRunning() || busy_);
            });
        }, "Experiment Setup acquisition");
        waiter.setDaemon(true);
        waiter.start();
    }

    /** Locks every control but Stop while a run is in progress. */
    private void showRunning(final boolean running) {
        if (running == running_) {
            return;
        }
        running_ = running;
        if (running) {
            lockEnabled(this);
        } else {
            lockedByRun_.forEach(c -> c.setEnabled(true));
            lockedByRun_.clear();
        }
        btnStop_.setEnabled(running);
    }

    private void lockEnabled(final Container container) {
        for (final Component c : container.getComponents()) {
            if (c != btnStop_ && c.isEnabled()) {
                c.setEnabled(false);
                lockedByRun_.add(c);
            }
            if (c instanceof Container) {
                lockEnabled((Container) c);
            }
        }
    }

    /**
     * Saves the settings to Micro-Manager's profile (UserSettings.save). scapecontrol talks to its
     * own LightSheetManager instance, which reads the profile (UserSettings.load) and not this
     * window, so this is how what the window shows reaches it.
     */
    private void sendToScapecontrol() {
        if (model_.acquisitions().isRunning()) {
            model_.studio().logs().showError("Not sent during an acquisition.");
            return;
        }
        model_.userSettings().save();
        model_.studio().logs().logMessage("Experiment Setup: settings sent to scapecontrol.");
        model_.studio().alerts().postAlert("Light Sheet Manager", ExperimentSetupTab.class,
                "Settings sent to scapecontrol.");
        final String last = model_.userSettings().lastSetupFile();
        if (last.isEmpty()) {
            model_.studio().logs().logMessage("Experiment Setup: no setup file saved yet; "
                    + "Save setup... writes one.");
            return;
        }
        saveSetup(new File(last));
    }

    /**
     * Writes the setup file (scapecontrol ADR-0041) to {@code file}, or to one the operator picks
     * when it is null, and remembers it in the profile for scapecontrol's import_setup().
     */
    private void saveSetup(final File file) {
        if (model_.acquisitions().isRunning()) {
            model_.studio().logs().showError("No setup saved during an acquisition.");
            return;
        }
        File target = file;
        if (target == null) {
            final String last = model_.userSettings().lastSetupFile();
            final JFileChooser chooser = new JFileChooser(
                    last.isEmpty() ? null : new File(last).getParentFile());
            chooser.setDialogTitle("Save the setup");
            chooser.setFileFilter(new FileNameExtensionFilter(
                    "Setup files (*" + SetupFile.EXTENSION + ")", "json"));
            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            target = chooser.getSelectedFile();
            final String name = target.getName();
            if (!name.toLowerCase().endsWith(SetupFile.EXTENSION)) {
                // "sample" or "sample.json" -> "sample.scape-setup.json"
                final String stem = name.toLowerCase().endsWith(".json")
                        ? name.substring(0, name.length() - ".json".length()) : name;
                target = new File(target.getParentFile(), stem + SetupFile.EXTENSION);
            }
            if (target.exists() && !DialogUtils.showYesNoDialog(this, "Save the setup",
                    target.getName() + " exists. Replace it?")) {
                return;
            }
        }
        try {
            SetupFile.write(model_, target);
        } catch (IllegalStateException e) {
            model_.studio().logs().showError("The setup was not saved: " + e.getMessage() + ".");
            return;
        } catch (Exception e) {
            model_.studio().logs().showError(e, "The setup was not saved to " + target + ".");
            return;
        }
        model_.userSettings().save(); // the profile and the file say the same
        model_.userSettings().lastSetupFile(target.getAbsolutePath());
        model_.studio().logs().logMessage("Experiment Setup: setup saved to " + target + ".");
        model_.studio().alerts().postAlert("Light Sheet Manager", ExperimentSetupTab.class,
                "Setup saved to " + target.getName() + ".");
    }

    /** Shows the acquisition settings as they are, undoing an edit that was refused. */
    private void showSettings() {
        model_.userSettings().notifyListeners(model_.acquisitions().settingsBuilder().build());
    }

    /** The settings the Acquisition tab edited, shown here, and the other way round. */
    private void shareSettings() {
        // not during a run: updateSettings would publish the builder over the run's settings
        if (model_.acquisitions().isRunning()) {
            return;
        }
        model_.acquisitions().updateSettings();
        model_.userSettings().notifyListeners(model_.acquisitions().settings());
    }

    @Override
    public void selected() {
        shareSettings();
        pnlPositions_.refresh();
        if (!model_.acquisitions().isRunning()) {
            pnlDevices_.refresh();
        }
    }

    @Override
    public void unselected() {
        shareSettings();
    }

    @Override
    public void onSettingsChanged(final AcquisitionSettings settings) {
        if (!(settings instanceof ScapeAcquisitionSettings)) {
            return;
        }
        final ScapeAcquisitionSettings scape = (ScapeAcquisitionSettings) settings;
        refreshingExposure_ = true;
        spnExposure_.setDouble(scape.slice().sampleExposure());
        refreshingExposure_ = false;
        cbxUseChannels_.setSelected(scape.channels().enabled(), false);
        cbxUseTimePoints_.setSelected(scape.isUsingTimePoints(), false);
        cbxUseMultiplePositions_.setSelected(scape.isUsingMultiplePositions(), false);
        if (!running_) {
            pnlChannels_.setItemsEnabled(scape.channels().enabled());
            pnlTimePoints_.setPanelEnabled(scape.isUsingTimePoints());
        }
    }
}
