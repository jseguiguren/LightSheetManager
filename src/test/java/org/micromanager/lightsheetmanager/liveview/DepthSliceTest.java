package org.micromanager.lightsheetmanager.liveview;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DepthSliceTest {

    // a 2 x 3 plane whose row r holds value + 10 * r in both columns
    private static short[] plane(final int value) {
        return new short[] {
                (short) value, (short) value,
                (short) (value + 10), (short) (value + 10),
                (short) (value + 20), (short) (value + 20)};
    }

    @Test
    public void takesTheChosenRowOfEachPlaneOneStepApart() {
        final DepthSlice slice = new DepthSlice(2, 3, 3, 1.0, 1.0);
        slice.addPlane(0, plane(100));
        slice.addPlane(1, plane(200));
        slice.addPlane(2, plane(300));
        assertEquals(3, slice.outHeight());
        assertArrayEquals(new short[] {110, 110, 210, 210, 310, 310}, slice.copyPixels());
    }

    @Test
    public void interpolatesBetweenPlanesAndBetweenRows() {
        // step 2: one output row between each pair of planes; row 0.5: between camera rows 0 and 1
        final DepthSlice slice = new DepthSlice(2, 3, 3, 2.0, 0.5);
        slice.addPlane(0, plane(100));
        slice.addPlane(1, plane(200));
        slice.addPlane(2, plane(300));
        assertEquals(5, slice.outHeight());
        assertArrayEquals(new short[] {105, 105, 155, 155, 205, 205, 255, 255, 305, 305},
                slice.copyPixels());
    }

    @Test
    public void lastRowsUseTheLastCameraRow() {
        final DepthSlice slice = new DepthSlice(2, 3, 1, 1.0, 2.0);
        slice.addPlane(0, plane(100));
        assertArrayEquals(new short[] {120, 120}, slice.copyPixels());
    }

    @Test
    public void aWholeNumberOfRowsIsNotOneShort() {
        // 100 * 0.29 is 28.999999999999996 in doubles: 29 rows past the first plane, not 28
        assertEquals(30, new DepthSlice(1, 1, 101, 0.29, 0).outHeight());
    }

    @Test
    public void aNewVolumeOverwritesThePreviousOnePlaneByPlane() {
        final DepthSlice slice = new DepthSlice(2, 3, 2, 1.0, 0.0);
        slice.addPlane(0, plane(100));
        slice.addPlane(1, plane(200));
        slice.addPlane(0, plane(500));
        assertArrayEquals(new short[] {500, 500, 200, 200}, slice.copyPixels());
    }

    @Test
    public void readsPixelsAsUnsigned() {
        final DepthSlice slice = new DepthSlice(1, 1, 1, 1.0, 0.0);
        slice.addPlane(0, new short[] {(short) 60000});
        assertEquals(60000, slice.copyPixels()[0] & 0xFFFF);
    }

    @Test
    public void matchesOnlyTheSameInputs() {
        final DepthSlice slice = new DepthSlice(2, 3, 3, 1.5, 1.0);
        assertTrue(slice.matches(2, 3, 3, 1.5, 1.0));
        assertFalse(slice.matches(2, 3, 4, 1.5, 1.0));
        assertFalse(slice.matches(2, 3, 3, 1.5, 2.0));
    }

    @Test(expected = IllegalArgumentException.class)
    public void refusesAPlaneOutsideTheVolume() {
        new DepthSlice(2, 3, 3, 1.0, 1.0).addPlane(3, plane(0));
    }

    @Test(expected = IllegalArgumentException.class)
    public void refusesAPlaneOfTheWrongSize() {
        new DepthSlice(2, 3, 3, 1.0, 1.0).addPlane(0, new short[4]);
    }

    @Test(expected = IllegalArgumentException.class)
    public void refusesARowOutsideTheImage() {
        new DepthSlice(2, 3, 3, 1.0, 3.0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void refusesAZeroStep() {
        new DepthSlice(2, 3, 3, 0.0, 1.0);
    }
}
