package org.texboobcat.wcpu.region;

// Thrown on a region worker from inside a block entity tick that reads a block entity in a chunk
// that is not loaded. Vanilla would load that chunk on the main thread, so the tick is abandoned
// and run again there (see CompatibilityTicks.tickBlockEntity). Not a safety violation.
public final class MainThreadRetry extends RuntimeException {
    public MainThreadRetry() {
        super("block entity tick needs the main thread", null);
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }

    public static boolean causedBy(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof MainThreadRetry) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }
}
