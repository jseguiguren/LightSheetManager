package org.micromanager.lightsheetmanager.model.acquisitions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.awt.Rectangle;
import org.junit.Test;
import org.micromanager.lightsheetmanager.api.data.CameraData;
import org.micromanager.lightsheetmanager.api.internal.ScapeAcquisitionSettings;
import org.micromanager.lightsheetmanager.liveview.SliceDepth;

public class LiveSliceRunTest {

    private static final Rectangle FULL = new Rectangle(0, 0, 1200, 1200);

    @Test
    public void middleBandIsCentred() {
        // row 599.5 of 1200: 128 rows from 535.5, rounded
        assertEquals(new Rectangle(0, 536, 1200, 128),
                LiveSliceRun.band(FULL, SliceDepth.MIDDLE, 2));
    }

    @Test
    public void topAndBottomBandsStayInsideTheCrop() {
        final Rectangle crop = new Rectangle(100, 200, 800, 300);
        final Rectangle top = LiveSliceRun.band(crop, SliceDepth.TOP, 2);
        final Rectangle bottom = LiveSliceRun.band(crop, SliceDepth.BOTTOM, 2);
        assertEquals(new Rectangle(100, 200, 800, 128), top); // 10% in is too close to the edge
        assertEquals(new Rectangle(100, 372, 800, 128), bottom);
        assertTrue(top.y < bottom.y);
    }

    @Test
    public void aCropNoTallerThanTheBandIsKept() {
        final Rectangle crop = new Rectangle(0, 10, 1200, 100);
        assertEquals(crop, LiveSliceRun.band(crop, SliceDepth.TOP, 2));
    }

    @Test(expected = IllegalArgumentException.class)
    public void offIsNoDepth() {
        LiveSliceRun.band(FULL, SliceDepth.OFF, 2);
    }

    @Test
    public void onlyTheChosenCameraIsActive() {
        final CameraData[] cameras = {
                new CameraData("ImagingCamera1", true), new CameraData("ImagingCamera2", true)};
        final CameraData[] live = LiveSliceRun.onlyActive(cameras, "ImagingCamera2");
        assertEquals("ImagingCamera1", live[0].name());
        assertFalse(live[0].isActive());
        assertTrue(live[1].isActive());
        assertTrue(cameras[0].isActive()); // the user's order is not changed
    }

    @Test(expected = IllegalArgumentException.class)
    public void anUnknownCameraIsRefused() {
        LiveSliceRun.onlyActive(new CameraData[] {new CameraData("ImagingCamera1", true)},
                "ImagingCamera2");
    }

    @Test
    public void applyMakesAnUnsavedRunOfBackToBackVolumes() {
        final ScapeAcquisitionSettings user = ScapeAcquisitionSettings.builder()
                .saveImagesDuringAcquisition(true)
                .separateTimePoints(true)
                .useMultiplePositions(true)
                .imagingCameraOrder(new CameraData[] {
                        new CameraData("ImagingCamera1", true),
                        new CameraData("ImagingCamera2", true)})
                .build();
        final ScapeAcquisitionSettings live =
                new LiveSliceRun("ImagingCamera1", 7.5, 101, false).apply(user, 2.83);
        assertFalse(live.isSavingImagesDuringAcquisition());
        assertFalse(live.isUsingSeparateTimePoints());
        assertFalse(live.isUsingMultiplePositions());
        assertTrue(live.isUsingTimePoints());
        assertEquals(LiveSliceRun.VOLUMES, live.numTimePoints());
        assertEquals(2.83, live.timePointIntervalSec(), 0.0);
        assertFalse(live.isUsingAdvancedTiming());
        assertEquals(7.5, live.slice().sampleExposure(), 0.0);
        assertEquals(101, live.volume().slicesPerView());
        assertTrue(live.imagingCameraOrder()[0].isActive());
        assertFalse(live.imagingCameraOrder()[1].isActive());
        assertTrue(user.isSavingImagesDuringAcquisition()); // the user's settings are not changed
    }

    @Test
    public void fillingTheSliceKeepsTheUsersTiming() {
        final ScapeAcquisitionSettings user = ScapeAcquisitionSettings.builder()
                .useAdvancedTiming(true)
                .imagingCameraOrder(new CameraData[] {new CameraData("ImagingCamera1", true)})
                .build();
        final ScapeAcquisitionSettings live =
                new LiveSliceRun("ImagingCamera1", 7.5, 101, true).apply(user, 2.83);
        assertTrue(live.isUsingAdvancedTiming());
        assertEquals(user.slice().sampleExposure(), live.slice().sampleExposure(), 0.0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void refusesNoExposure() {
        new LiveSliceRun("ImagingCamera1", 0.0, 101, false);
    }

    @Test(expected = IllegalArgumentException.class)
    public void refusesASingleSlice() {
        new LiveSliceRun("ImagingCamera1", 10.0, 1, false);
    }

    @Test
    public void actualRangeIsTheScan() {
        // 1 um step at 49.5 deg is 1.540 um along the scan: 100 um is 64.9 steps, so 65 slices
        assertEquals(65, LiveSliceRun.slicesFor(100.0, false, 128, 0.391, 49.5, 1.0));
    }

    @Test
    public void effectiveRangeAddsTheBandsReachAtBothEnds() {
        // g = 64 rows x 0.391 um x sin(49.5) = 19.03 um: the scan is 138.06 um, 89.7 steps
        assertEquals(91, LiveSliceRun.slicesFor(100.0, true, 128, 0.391, 49.5, 1.0));
    }

    @Test(expected = IllegalArgumentException.class)
    public void effectiveRangeNeedsAPixelSize() {
        LiveSliceRun.slicesFor(100.0, true, 128, 0.0, 49.5, 1.0);
    }

    @Test
    public void theBandIsTheSameSensorRowsAtEveryBinning() {
        assertEquals(256, LiveSliceRun.bandRows(1));
        assertEquals(128, LiveSliceRun.bandRows(2));
        assertEquals(64, LiveSliceRun.bandRows(4));
        assertEquals(new Rectangle(0, 268, 600, 64),
                LiveSliceRun.band(new Rectangle(0, 0, 600, 600), SliceDepth.MIDDLE, 4));
    }

    @Test
    public void rebinKeepsThePartOfTheSensor() {
        assertEquals(new Rectangle(0, 0, 600, 600), LiveSliceRun.rebin(FULL, 2, 4));
        assertEquals(new Rectangle(200, 100, 2000, 400),
                LiveSliceRun.rebin(new Rectangle(100, 50, 1000, 200), 2, 1));
    }
}
