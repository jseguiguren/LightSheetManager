package org.micromanager.lightsheetmanager.model.acquisitions;

import java.awt.Rectangle;
import java.util.Objects;
import org.micromanager.lightsheetmanager.api.data.CameraData;
import org.micromanager.lightsheetmanager.api.internal.ScapeAcquisitionSettings;
import org.micromanager.lightsheetmanager.gui.tabs.experiment.VolumeRange;
import org.micromanager.lightsheetmanager.liveview.SliceDepth;

/**
 * A deskewed live run: the user's settings with one camera, its own exposure and slice count,
 * nothing saved, and volumes back to back on hardware time points until Stop.
 */
public final class LiveSliceRun {

    // shortcut: about 45 min at 2.8 s per volume, then Start again; the controller's limit on
    // SPIMNumRepeats is not in the adapter source (ASIScanner.cpp OnSPIMNumRepeats), so unverified
    static final int VOLUMES = 1000;

    // the band the camera is cropped to, in sensor rows: readout follows the rows clocked out,
    // whatever the binning (CameraBase.getUnbinnedROI), and 128 rows at 2x2 gave 97% of the
    // speed-up of any narrower band (crop timing at the rig, 2026-11-28, scapecontrol D-73)
    public static final int BAND_SENSOR_ROWS = 256;

    private final String camera_;
    private final double sampleExposureMs_;
    private final int slicesPerView_;
    private final boolean fillSlice_;

    /**
     * @param camera the logical camera name, e.g. "ImagingCamera2"
     * @param sampleExposureMs the sample exposure per slice
     * @param slicesPerView the slices of one volume
     * @param fillSlice keep the user's timing and expose for all of its slice but the readout,
     *                  instead of {@code sampleExposureMs}
     */
    public LiveSliceRun(final String camera, final double sampleExposureMs,
                        final int slicesPerView, final boolean fillSlice) {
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
        fillSlice_ = fillSlice;
    }

    public String camera() {
        return camera_;
    }

    /** Whether the camera exposes for the user's slice period less the readout. */
    public boolean fillsSlice() {
        return fillSlice_;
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
        if (!fillSlice_) {
            // the exposure below sets the timing only when the timing is computed
            builder.useAdvancedTiming(false);
            builder.sliceBuilder().sampleExposure(sampleExposureMs_);
        }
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
     * The slices for {@code valueUm} typed as the effective range, the region every row of the
     * band covers, so the scan adds the band's reach g at both ends, or as the actual range, the
     * scan itself; as the Experiment Setup tab's Volume panel counts them ({@link VolumeRange}).
     *
     * @param bandRows the rows of the band the live run crops to
     * @param pixelUm the binned pixel size in the sample
     * @param alphaDeg the sheet angle from the vertical (LSM's first view angle)
     * @param stepUm LSM's slice step, the perpendicular distance between sheets
     * @throws IllegalArgumentException with what to change, if the inputs make no scan
     */
    public static int slicesFor(final double valueUm, final boolean effective, final int bandRows,
                                final double pixelUm, final double alphaDeg,
                                final double stepUm) {
        double scanUm = valueUm;
        if (effective) {
            if (!(bandRows > 0 && pixelUm > 0.0)) {
                throw new IllegalArgumentException("the effective range needs the camera's crop "
                        + "and a pixel size: set the pixel size, or choose Actual range");
            }
            scanUm += 2 * VolumeRange.extraPerEndUm(bandRows, pixelUm, alphaDeg);
        }
        return VolumeRange.slicesFor(scanUm, VolumeRange.lateralStepUm(stepUm, alphaDeg));
    }

    /** The band height in pixels at {@code binning}: {@link #BAND_SENSOR_ROWS} sensor rows. */
    public static int bandRows(final int binning) {
        if (binning < 1) {
            throw new IllegalArgumentException("binning must be at least 1, got " + binning);
        }
        return Math.max(1, BAND_SENSOR_ROWS / binning);
    }

    /**
     * The band of {@link #bandRows} rows at {@code binning} of {@code roi} at {@code depth}, full
     * width, kept inside {@code roi}; {@code roi} itself if it is no taller.
     *
     * @param roi the crop at {@code binning}, in its pixels
     */
    public static Rectangle band(final Rectangle roi, final SliceDepth depth, final int binning) {
        if (depth == SliceDepth.OFF) {
            throw new IllegalArgumentException("a live slice needs a depth");
        }
        final int rows = bandRows(binning);
        if (roi.height <= rows) {
            return new Rectangle(roi);
        }
        final double centre = roi.y + depth.row(roi.height);
        final int y = (int) Math.round(centre - rows / 2.0);
        final int clamped = Math.max(roi.y, Math.min(roi.y + roi.height - rows, y));
        return new Rectangle(roi.x, clamped, roi.width, rows);
    }

    /** {@code roi} at binning {@code from}, as the same sensor region at binning {@code to}. */
    public static Rectangle rebin(final Rectangle roi, final int from, final int to) {
        if (from < 1 || to < 1) {
            throw new IllegalArgumentException("binning must be at least 1, got " + from + " and "
                    + to);
        }
        return new Rectangle(roi.x * from / to, roi.y * from / to, roi.width * from / to,
                roi.height * from / to);
    }
}
