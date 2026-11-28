package org.micromanager.lightsheetmanager.liveview;

/**
 * Where the deskewed slice view cuts the volume, as a camera row: Top is the first rows of the
 * image as acquired, Bottom the last.
 */
public enum SliceDepth {
    OFF("Off", Double.NaN),
    // shortcut: 10% in from each edge, where the sheet still lights the sample; make it a
    // spinner if a fixed depth is ever wanted
    TOP("Top", 0.1),
    MIDDLE("Middle", 0.5),
    BOTTOM("Bottom", 0.9);

    private final String label_;
    private final double fraction_;

    SliceDepth(final String label, final double fraction) {
        label_ = label;
        fraction_ = fraction;
    }

    /** The camera row to slice at, for an image {@code height} rows high. */
    public double row(final int height) {
        return fraction_ * (height - 1);
    }

    @Override
    public String toString() {
        return label_;
    }
}
