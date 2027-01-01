package io.github.tianmaoyu.less;

/** Counts refer to the first mismatched chunk. Let this exception escape the transaction. */
public final class BatchCountMismatchException extends IllegalStateException {
    private static final long serialVersionUID = 1L;
    private final int expected;
    private final int actual;

    BatchCountMismatchException(int expected, int actual) {
        super("Batch chunk expected " + expected + " rows, driver reported " + actual + ". Roll back the transaction.");
        this.expected = expected;
        this.actual = actual;
    }
    public int expected() { return expected; }
    public int actual() { return actual; }
}
