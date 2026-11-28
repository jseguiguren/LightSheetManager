package org.micromanager.lightsheetmanager.liveview;

/**
 * One deskewed slice parallel to the coverslip, built plane by plane as a galvo-scan volume
 * arrives.
 *
 * <p>Image rows run along the tilted sheet, so every point of one camera row lies at the same
 * depth: the slice at that depth is that row of every plane, placed one lateral step apart.
 * Output rows between two planes are interpolated linearly between them; a row between two
 * camera rows is interpolated between those. Each plane only touches the output rows around it,
 * so the slice is current up to the newest plane, and the rest still holds the previous volume.
 *
 * <p>Not thread safe: the caller locks, except that {@link #copyPixels} may run alongside
 * {@link #addPlane}, and then returns the rows being written partly updated.
 */
public final class DepthSlice {

    // so (planes - 1) * step that should be a whole number of rows is not one row short
    private static final double WHOLE = 1e-9;

    private final int width_;
    private final int height_;
    private final int planes_;
    private final double stepPx_;
    private final double row_;
    private final int row0_;
    private final float frac_;
    private final int outHeight_;
    private final float[][] lines_;
    private final float[] empty_;
    private final short[] out_;

    /**
     * @param width the image width in pixels
     * @param height the image height in pixels (the axis along the sheet)
     * @param planes the planes of one volume
     * @param stepPx the lateral step between planes, in image pixels
     * @param row the camera row to slice at, from 0 to height - 1
     */
    public DepthSlice(final int width, final int height, final int planes, final double stepPx,
                      final double row) {
        if (width < 1 || height < 1 || planes < 1) {
            throw new IllegalArgumentException("a slice needs at least one pixel and one plane, got "
                    + width + " x " + height + " x " + planes);
        }
        if (!(stepPx > 0.0) || Double.isInfinite(stepPx)) {
            throw new IllegalArgumentException("the lateral step must be above 0 pixels, got "
                    + stepPx);
        }
        if (!(row >= 0.0 && row <= height - 1)) {
            throw new IllegalArgumentException("row " + row + " is outside the image height "
                    + height);
        }
        width_ = width;
        height_ = height;
        planes_ = planes;
        stepPx_ = stepPx;
        row_ = row;
        row0_ = (int) Math.min(Math.floor(row), Math.max(0, height - 2));
        frac_ = (float) (row - row0_);
        outHeight_ = (int) Math.floor((planes - 1) * stepPx + WHOLE) + 1;
        lines_ = new float[planes][];
        empty_ = new float[width];
        out_ = new short[width * outHeight_];
    }

    /** Whether this slice was built for these inputs, so it can go on taking their planes. */
    public boolean matches(final int width, final int height, final int planes,
                           final double stepPx, final double row) {
        return width == width_ && height == height_ && planes == planes_
                && stepPx == stepPx_ && row == row_;
    }

    public int width() {
        return width_;
    }

    /** The slice height: the scan, resampled to the image pixel size. */
    public int outHeight() {
        return outHeight_;
    }

    /**
     * Adds one plane and updates the output rows on both sides of it.
     *
     * @param plane the plane's index in the volume
     * @param pixels the plane, 16-bit, row-major, width x height
     */
    public void addPlane(final int plane, final short[] pixels) {
        if (plane < 0 || plane >= planes_) {
            throw new IllegalArgumentException("plane " + plane + " is outside the volume of "
                    + planes_);
        }
        if (pixels.length != width_ * height_) {
            throw new IllegalArgumentException("the plane has " + pixels.length
                    + " pixels, not " + width_ + " x " + height_);
        }
        float[] line = lines_[plane];
        if (line == null) {
            line = new float[width_];
            lines_[plane] = line;
        }
        final int a = row0_ * width_;
        final int b = height_ > 1 ? a + width_ : a;
        for (int x = 0; x < width_; x++) {
            final float va = pixels[a + x] & 0xFFFF;
            final float vb = pixels[b + x] & 0xFFFF;
            line[x] = va + frac_ * (vb - va);
        }
        fillAfter(plane - 1);
        fillAfter(plane);
    }

    /** A copy of the slice, 16-bit, row-major, width x outHeight. */
    public short[] copyPixels() {
        return out_.clone();
    }

    // output rows j with p <= j / step < p + 1
    private void fillAfter(final int p) {
        if (p < 0 || p >= planes_) {
            return;
        }
        final float[] a = lines_[p] != null ? lines_[p] : empty_;
        final float[] b = p + 1 < planes_ && lines_[p + 1] != null ? lines_[p + 1]
                : (p + 1 < planes_ ? empty_ : a);
        final int first = (int) Math.ceil(p * stepPx_ - WHOLE);
        final int last = Math.min(outHeight_ - 1, (int) Math.ceil((p + 1) * stepPx_ - WHOLE) - 1);
        for (int j = Math.max(0, first); j <= last; j++) {
            final float w = (float) Math.min(1.0, Math.max(0.0, j / stepPx_ - p));
            final int base = j * width_;
            for (int x = 0; x < width_; x++) {
                final float v = a[x] + w * (b[x] - a[x]);
                out_[base + x] = (short) Math.min(65535, Math.max(0, Math.round(v)));
            }
        }
    }
}
