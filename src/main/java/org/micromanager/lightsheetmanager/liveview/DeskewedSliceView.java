package org.micromanager.lightsheetmanager.liveview;

import com.google.common.eventbus.Subscribe;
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
import org.micromanager.Studio;
import org.micromanager.data.DataProviderHasNewImageEvent;
import org.micromanager.data.Datastore;
import org.micromanager.data.Image;
import org.micromanager.data.RewritableDatastore;
import org.micromanager.display.DisplayWindow;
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
    private double lateralUm_;
    private int planes_;
    private List<String> channelNames_ = Collections.emptyList();
    private boolean newRun_;
    private boolean warned_;

    // the update thread only
    private RewritableDatastore store_;
    private DisplayWindow display_;
    private List<String> storeChannelNames_;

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
        detach();
        final double lateralUm;
        try {
            lateralUm = VolumeRange.lateralStepUm(sliceStepUm, alphaDeg);
        } catch (IllegalArgumentException e) {
            studio_.logs().logError("Deskewed slice view: " + e.getMessage());
            return;
        }
        if (!(lateralUm > 0.0) || planes < 1) {
            studio_.logs().logError("Deskewed slice view: a slice step of " + sliceStepUm
                    + " µm and " + planes + " slices make no volume.");
            return;
        }
        lateralUm_ = lateralUm;
        planes_ = planes;
        channelNames_ = new ArrayList<>(source.getSummaryMetadata().getChannelNameList());
        newRun_ = newRun;
        warned_ = false;
        source_ = source;
        source.registerForEvents(this);
    }

    /** Stops following the current dataset, if any. */
    public synchronized void detach() {
        if (source_ != null) {
            source_.unregisterForEvents(this);
            source_ = null;
        }
    }

    @Subscribe
    public void onNewImage(final DataProviderHasNewImageEvent event) {
        try {
            add(event.getImage());
        } catch (RuntimeException e) {
            warnOnce("could not use an image: " + e);
        }
    }

    private synchronized void add(final Image image) {
        final SliceDepth depth = depth_.get();
        if (source_ == null || depth == null || depth == SliceDepth.OFF) {
            return;
        }
        if (image.getBytesPerPixel() != 2 || image.getNumComponents() != 1) {
            warnOnce("it shows 16-bit grayscale images only.");
            return;
        }
        final Double pixelUm = image.getMetadata().getPixelSizeUm();
        if (pixelUm == null || !(pixelUm > 0.0)) {
            warnOnce("the images carry no pixel size; set one for this camera and binning.");
            return;
        }
        final int z = image.getCoords().getZ();
        if (z < 0 || z >= planes_) {
            warnOnce("slice " + z + " is outside the volume of " + planes_ + ".");
            return;
        }
        final int channel = image.getCoords().getChannel();
        final int width = image.getWidth();
        final int height = image.getHeight();
        final double stepPx = lateralUm_ / pixelUm;
        final double row = depth.row(height);
        DepthSlice slice = slices_.get(channel);
        if (slice == null || !slice.matches(width, height, planes_, stepPx, row)) {
            slice = new DepthSlice(width, height, planes_, stepPx, row);
            slices_.put(channel, slice);
        }
        slice.addPlane(z, (short[]) image.getRawPixels());
        pixelUm_.put(channel, pixelUm);
        changed_.add(channel);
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
            if (store_ == null || !names.equals(storeChannelNames_)
                    || (newRun && display_.isClosed())) {
                open(names);
            } else if (display_.isClosed()) {
                return; // closed by the operator: it opens again with the next run
            }
            for (int i = 0; i < channels.size(); i++) {
                final DepthSlice slice = slices.get(i);
                // copied outside the lock, so the acquisition thread never waits on it: a row
                // written meanwhile may show half old, half new until the next update
                store_.putImage(studio_.data().createImage(slice.copyPixels(),
                        slice.width(), slice.outHeight(), 2, 1,
                        studio_.data().coordsBuilder().channel(channels.get(i)).build(),
                        studio_.data().metadataBuilder().pixelSizeUm(pixelUm.get(i)).build()));
            }
        } catch (Exception e) {
            // on the update thread: an exception would cancel the schedule
            warnOnce("could not update the window: " + e);
        }
    }

    private void open(final List<String> channelNames) throws Exception {
        if (store_ != null) {
            store_.close();
        }
        store_ = studio_.data().createRewritableRAMDatastore();
        store_.setSummaryMetadata(studio_.data().summaryMetadataBuilder()
                .channelNames(channelNames).build());
        storeChannelNames_ = channelNames;
        display_ = studio_.displays().createDisplay(store_);
        display_.setCustomTitle("Deskewed slice - not saved");
    }

    private synchronized void warnOnce(final String message) {
        if (!warned_) {
            warned_ = true;
            studio_.logs().logError("Deskewed slice view: " + message);
        }
    }
}
