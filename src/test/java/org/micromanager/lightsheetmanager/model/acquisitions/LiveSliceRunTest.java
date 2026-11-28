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
                LiveSliceRun.band(FULL, SliceDepth.MIDDLE));
    }

    @Test
    public void topAndBottomBandsStayInsideTheCrop() {
        final Rectangle crop = new Rectangle(100, 200, 800, 300);
        final Rectangle top = LiveSliceRun.band(crop, SliceDepth.TOP);
        final Rectangle bottom = LiveSliceRun.band(crop, SliceDepth.BOTTOM);
        assertEquals(new Rectangle(100, 200, 800, 128), top); // 10% in is too close to the edge
        assertEquals(new Rectangle(100, 372, 800, 128), bottom);
        assertTrue(top.y < bottom.y);
    }

    @Test
    public void aCropNoTallerThanTheBandIsKept() {
        final Rectangle crop = new Rectangle(0, 10, 1200, 100);
        assertEquals(crop, LiveSliceRun.band(crop, SliceDepth.TOP));
    }

    @Test(expected = IllegalArgumentException.class)
    public void offIsNoDepth() {
        LiveSliceRun.band(FULL, SliceDepth.OFF);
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
                new LiveSliceRun("ImagingCamera1", 7.5, 101).apply(user, 2.83);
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

    @Test(expected = IllegalArgumentException.class)
    public void refusesNoExposure() {
        new LiveSliceRun("ImagingCamera1", 0.0, 101);
    }

    @Test(expected = IllegalArgumentException.class)
    public void refusesASingleSlice() {
        new LiveSliceRun("ImagingCamera1", 10.0, 1);
    }
}
