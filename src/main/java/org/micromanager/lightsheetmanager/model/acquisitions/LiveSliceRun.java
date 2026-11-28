package org.micromanager.lightsheetmanager.model.acquisitions;

import java.awt.Rectangle;
import java.util.Objects;
import org.micromanager.lightsheetmanager.api.data.CameraData;
import org.micromanager.lightsheetmanager.api.internal.ScapeAcquisitionSettings;
import org.micromanager.lightsheetmanager.liveview.SliceDepth;

/**
 * A deskewed live run: the user's settings with one camera, its own exposure and slice count,
 * nothing saved, and volumes back to back on hardware time points until Stop.
 */
public final class LiveSliceRun {

    // shortcut: about 45 min at 2.8 s per volume, then Start again; the controller's limit on
    // SPIMNumRepeats is not in the adapter source (ASIScanner.cpp OnSPIMNumRepeats), so unverified
    static final int VOLUMES = 1000;

    // the band the camera is cropped to: 128 rows gave 97% of the speed-up of any narrower band
    // (crop timing at the rig, 2026-11-28, scapecontrol D-73)
    public static final int BAND_ROWS = 128;

    private final String camera_;
    private final double sampleExposureMs_;
    private final int slicesPerView_;

    /**
     * @param camera the logical camera name, e.g. "ImagingCamera2"
     * @param sampleExposureMs the sample exposure per slice
     * @param slicesPerView the slices of one volume
     */
    public LiveSliceRun(final String camera, final double sampleExposureMs,
                        final int slicesPerView) {
        if (!(sampleExposureMs > 0.0)) {
            throw new IllegalArgumentException("the exposure must be above 0 ms, got "
                    + sampleExposureMs);
        }
        if (slicesPerView < 2) {
            throw new IllegalArgumentException("a volume needs at least 2 slices, got "
                    + slicesPerView);
        }
        camera_ = Objects.requireNonNull(camera);
        sampleExposureMs_ = sampleExposureMs;
        slicesPerView_ = slicesPerView;
    }

    public String camera() {
        return camera_;
    }

    /** {@code settings} changed for this run, with volumes every {@code intervalSec}. */
    ScapeAcquisitionSettings apply(final ScapeAcquisitionSettings settings,
                                   final double intervalSec) {
        final ScapeAcquisitionSettings.Builder builder = settings.copyBuilder()
                .saveImagesDuringAcquisition(false)
                .separateTimePoints(false)
                .useMultiplePositions(false)
                .useTimePoints(true)
                .numTimePoints(VOLUMES)
                .timePointIntervalSec(intervalSec)
                .imagingCameraOrder(onlyActive(settings.imagingCameraOrder(), camera_));
        // the exposure below sets the timing only when the timing is computed
        builder.useAdvancedTiming(false);
        builder.sliceBuilder().sampleExposure(sampleExposureMs_);
        builder.volumeBuilder().slicesPerView(slicesPerView_);
        return builder.build();
    }

    /** The cameras in their order, with only {@code camera} active. */
    static CameraData[] onlyActive(final CameraData[] cameras, final String camera) {
        final CameraData[] result = new CameraData[cameras.length];
        boolean found = false;
        for (int i = 0; i < cameras.length; i++) {
            final boolean active = cameras[i].name().equals(camera);
            found |= active;
            result[i] = new CameraData(cameras[i].name(), active);
        }
        if (!found) {
            throw new IllegalArgumentException("no imaging camera " + camera + " in the settings");
        }
        return result;
    }

    /**
     * The band of {@link #BAND_ROWS} rows of {@code roi} at {@code depth}, full width, kept inside
     * {@code roi}; {@code roi} itself if it is no taller.
     */
    public static Rectangle band(final Rectangle roi, final SliceDepth depth) {
        if (depth == SliceDepth.OFF) {
            throw new IllegalArgumentException("a live slice needs a depth");
        }
        if (roi.height <= BAND_ROWS) {
            return new Rectangle(roi);
        }
        final double centre = roi.y + depth.row(roi.height);
        final int y = (int) Math.round(centre - BAND_ROWS / 2.0);
        final int clamped = Math.max(roi.y, Math.min(roi.y + roi.height - BAND_ROWS, y));
        return new Rectangle(roi.x, clamped, roi.width, BAND_ROWS);
    }
}
