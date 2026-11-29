package org.micromanager.lightsheetmanager.liveview;

import com.google.common.eventbus.Subscribe;
import ij.ImagePlus;
import ij.measure.Calibration;
import ij.process.ShortProcessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import mmcorej.TaggedImage;
import mmcorej.org.json.JSONObject;
import org.micromanager.Studio;
import org.micromanager.acqj.api.AcqEngJDataSink;
import org.micromanager.acqj.main.AcqEngMetadata;
import org.micromanager.acqj.main.Acquisition;
import org.micromanager.data.DataProviderHasNewImageEvent;
import org.micromanager.data.Datastore;
import org.micromanager.data.Image;
import org.micromanager.lightsheetmanager.gui.tabs.experiment.VolumeRange;

/**
 * A window with one deskewed slice per camera, parallel to the coverslip, at the depth chosen
 * on the Camera tab, filled in as a galvo-scan acquisition's planes reach its datastore. It
 * reads the images and never changes them; nothing it shows is saved.
 *
 * <p>The datastore posts each new image on the thread that put it (DefaultDatastore.putImage,
 * MMJ_ nightly 20261103), so {@link #onNewImage} only copies about two rows per plane; the
 * window is updated on its own thread every {@link #UPDATE_MS} ms.
 */
public final class DeskewedSliceView {

    private static final long UPDATE_MS = 50;

    private final Studio studio_;
    private final Supplier<SliceDepth> depth_;

    // guarded by this
    // shortcut: one slice per channel, so the positions of a multi-position run take turns in
    // it; key by position too if those runs need one slice each
    private final Map<Integer, DepthSlice> slices_ = new HashMap<>();
    private final Map<Integer, Double> pixelUm_ = new HashMap<>();
    private final Set<Integer> changed_ = new HashSet<>();
    private Datastore source_;
    private boolean following_;
    private double lateralUm_;
    private int planes_;
    private List<String> channelNames_ = Collections.emptyList();
    private boolean newRun_;
    private boolean warned_;
    // per run, for the CoreLog: frames received, whether the window was updated once, and
    // whether an update failure was logged; the flags are also written by the update thread
    private long frames_;
    private volatile boolean shown_;
    private volatile boolean failureLogged_;

    // one ImageJ window per channel slot; the EDT only
    private final Map<Integer, ImagePlus> windows_ = new HashMap<>();

    public DeskewedSliceView(final Studio studio, final Supplier<SliceDepth> depth) {
        studio_ = studio;
        depth_ = depth;
        final ScheduledExecutorService updater = Executors.newSingleThreadScheduledExecutor(r -> {
            final Thread thread = new Thread(r, "LSM deskewed slice view");
            thread.setDaemon(true);
            return thread;
        });
        updater.scheduleWithFixedDelay(this::update, UPDATE_MS, UPDATE_MS, TimeUnit.MILLISECONDS);
    }

    /**
     * Follows {@code source}, a galvo-scan dataset, in place of the one before.
     *
     * @param alphaDeg the sheet angle from the vertical (LSM's first view angle)
     * @param sliceStepUm LSM's slice step, the perpendicular distance between sheets
     * @param planes the planes of one volume
     * @param newRun true for a run's first dataset: a window the operator closed opens again
     */
    public synchronized void attach(final Datastore source, final double alphaDeg,
                                    final double sliceStepUm, final int planes,
                                    final boolean newRun) {
        try {
            follow(alphaDeg, sliceStepUm, planes,
                    source.getSummaryMetadata().getChannelNameList(), newRun);
        } catch (IllegalArgumentException e) {
            studio_.logs().logError("Deskewed slice view: " + e.getMessage());
            return;
        }
        source_ = source;
        source.registerForEvents(this);
    }

    /**
     * A sink for a deskewed live run: each frame goes into the slices and is dropped, so the run
     * holds no images however long it goes. Its window opens again if the operator closed it.
     *
     * @param channelNames the name of each channel slot the run's frames carry
     * @throws IllegalArgumentException if the angle, step and planes make no volume
     */
    public synchronized AcqEngJDataSink liveSink(final double alphaDeg, final double sliceStepUm,
                                                 final int planes,
                                                 final List<String> channelNames) {
        follow(alphaDeg, sliceStepUm, planes, channelNames, true);
        return new LiveSink();
    }

    private void follow(final double alphaDeg, final double sliceStepUm, final int planes,
                        final List<String> channelNames, final boolean newRun) {
        detach();
        final double lateralUm = VolumeRange.lateralStepUm(sliceStepUm, alphaDeg);
        if (!(lateralUm > 0.0) || planes < 1) {
            throw new IllegalArgumentException("a slice step of " + sliceStepUm + " µm and "
                    + planes + " slices make no volume.");
        }
        lateralUm_ = lateralUm;
        planes_ = planes;
        channelNames_ = new ArrayList<>(channelNames);
        newRun_ = newRun;
        warned_ = false;
        frames_ = 0;
        shown_ = false;
        failureLogged_ = false;
        following_ = true;
    }

    /** Stops following the current dataset or live run, if any. */
    public synchronized void detach() {
        following_ = false;
        if (source_ != null) {
            source_.unregisterForEvents(this);
            source_ = null;
        }
    }

    @Subscribe
    public void onNewImage(final DataProviderHasNewImageEvent event) {
        try {
            final Image image = event.getImage();
            if (image.getBytesPerPixel() != 2 || image.getNumComponents() != 1) {
                warnOnce("it shows 16-bit grayscale images only.");
                return;
            }
            add(image.getCoords().getChannel(), image.getCoords().getZ(), image.getWidth(),
                    image.getHeight(), image.getMetadata().getPixelSizeUm(),
                    (short[]) image.getRawPixels());
        } catch (RuntimeException e) {
            warnOnce("could not use an image: " + e);
        }
    }

    private synchronized void add(final int channel, final int z, final int width,
                                  final int height, final Double pixelUm, final short[] pixels) {
        final SliceDepth depth = depth_.get();
        if (!following_ || depth == null || depth == SliceDepth.OFF) {
            return;
        }
        if (pixelUm == null || !(pixelUm > 0.0)) {
            warnOnce("the images carry no pixel size; set one for this camera and binning.");
            return;
        }
        if (z < 0 || z >= planes_) {
            warnOnce("slice " + z + " is outside the volume of " + planes_ + ".");
            return;
        }
        final double stepPx = lateralUm_ / pixelUm;
        final double row = depth.row(height);
        DepthSlice slice = slices_.get(channel);
        if (slice == null || !slice.matches(width, height, planes_, stepPx, row)) {
            slice = new DepthSlice(width, height, planes_, stepPx, row);
            slices_.put(channel, slice);
        }
        slice.addPlane(z, pixels);
        pixelUm_.put(channel, pixelUm);
        changed_.add(channel);
        if (++frames_ == 1) {
            studio_.logs().logMessage("Deskewed slice view: first frame, channel " + channel
                    + ", slice " + z + ", " + width + " x " + height + " at " + pixelUm
                    + " µm; slice " + slice.width() + " x " + slice.outHeight());
        }
    }

    /** Hands a live run's frames to the slices and keeps none of them. */
    private final class LiveSink implements AcqEngJDataSink {

        private volatile boolean finished_;
        private volatile boolean acquired_;

        @Override
        public void initialize(final Acquisition acquisition, final JSONObject summaryMetadata) {
        }

        @Override
        public Object putImage(final TaggedImage image) {
            acquired_ = true;
            if (finished_) {
                return null;
            }
            try {
                // the same tags AcqEngJMDADataSink reads (AcqEngMetadata, AcqEngJ 0.39.4)
                final JSONObject tags = image.tags;
                if (AcqEngMetadata.getBytesPerPixel(tags) != 2) {
                    warnOnce("it shows 16-bit grayscale images only.");
                    return null;
                }
                // LSM packs channel and camera into AcqEngJ's channel axis as an int
                // (LightSheetEventAdapter.CAMERA_AXIS)
                final Object channel = AcqEngMetadata.getAxisPosition(tags,
                        AcqEngMetadata.CHANNEL_AXIS);
                final Object z = AcqEngMetadata.getAxisPosition(tags, AcqEngMetadata.Z_AXIS);
                add(channel instanceof Integer ? (Integer) channel : 0, (Integer) z,
                        AcqEngMetadata.getWidth(tags), AcqEngMetadata.getHeight(tags),
                        AcqEngMetadata.getPixelSizeUm(tags), (short[]) image.pix);
            } catch (RuntimeException e) {
                warnOnce("could not use an image: " + e);
            }
            return null;
        }

        @Override
        public void finish() {
            finished_ = true;
            synchronized (DeskewedSliceView.this) {
                studio_.logs().logMessage("Deskewed live: " + frames_ + " frames received");
            }
            detach();
        }

        @Override
        public boolean isFinished() {
            return finished_;
        }

        @Override
        public boolean anythingAcquired() {
            return acquired_;
        }
    }

    private void update() {
        try {
            final List<Integer> channels = new ArrayList<>();
            final List<DepthSlice> slices = new ArrayList<>();
            final List<Double> pixelUm = new ArrayList<>();
            final List<String> names;
            final boolean newRun;
            synchronized (this) {
                for (final int channel : changed_) {
                    channels.add(channel);
                    slices.add(slices_.get(channel));
                    pixelUm.add(pixelUm_.get(channel));
                }
                changed_.clear();
                if (channels.isEmpty()) {
                    return;
                }
                names = channelNames_;
                newRun = newRun_;
                newRun_ = false;
            }
            int max = 0;
            for (int i = 0; i < channels.size(); i++) {
                final DepthSlice slice = slices.get(i);
                // copied outside the lock, so the acquisition thread never waits on it: a row
                // written meanwhile may show half old, half new until the next update
                final short[] pixels = slice.copyPixels();
                if (!shown_) {
                    for (final short v : pixels) {
                        max = Math.max(max, v & 0xFFFF);
                    }
                }
                final int channel = channels.get(i);
                final String name = channel < names.size() ? names.get(channel)
                        : "channel " + channel;
                final double um = pixelUm.get(i);
                // waits for the EDT, so a busy display slows the updates instead of queueing them
                SwingUtilities.invokeAndWait(() -> show(channel, name, slice.width(),
                        slice.outHeight(), pixels, um, newRun));
            }
            if (!shown_) {
                shown_ = true;
                studio_.logs().logMessage("Deskewed slice view: window updated, channels "
                        + channels + ", brightest pixel " + max);
            }
        } catch (Throwable t) {
            // on the update thread, anything thrown cancels the schedule and the window stays
            // empty with nothing in the CoreLog; logged once per run, with its stack, also after
            // updates that worked
            if (!failureLogged_) {
                failureLogged_ = true;
                studio_.logs().logError(t instanceof Exception ? (Exception) t : new Exception(t),
                        "Deskewed slice view: could not update the window");
            }
        }
    }

    /**
     * Shows one channel's slice in its ImageJ window, opening it the first time. A plain ImageJ
     * window: a Micro-Manager display of a rewritable store stayed at "Waiting for image" at the
     * rig (2026-11-29) while every update went into the store without an error. EDT only.
     */
    private void show(final int channel, final String name, final int width, final int height,
                      final short[] pixels, final double pixelUm, final boolean newRun) {
        ImagePlus image = windows_.get(channel);
        final boolean closed = image == null || image.getWindow() == null;
        if (closed && image != null && !newRun) {
            return; // closed by the operator: it opens again with the next run
        }
        if (closed || image.getWidth() != width || image.getHeight() != height) {
            if (image != null) {
                image.close();
            }
            image = new ImagePlus("Deskewed slice - " + name + " - not saved",
                    new ShortProcessor(width, height, pixels, null));
            final Calibration calibration = image.getCalibration();
            calibration.pixelWidth = pixelUm;
            calibration.pixelHeight = pixelUm;
            calibration.setUnit("um");
            windows_.put(channel, image);
            image.show();
        } else {
            image.getProcessor().setPixels(pixels);
        }
        // shortcut: autoscaled on every update like a live view; keep the operator's display
        // range instead if they want to compare brightness between depths
        image.getProcessor().resetMinAndMax();
        image.updateAndDraw();
    }

    private synchronized void warnOnce(final String message) {
        if (!warned_) {
            warned_ = true;
            studio_.logs().logError("Deskewed slice view: " + message);
        }
    }
}
