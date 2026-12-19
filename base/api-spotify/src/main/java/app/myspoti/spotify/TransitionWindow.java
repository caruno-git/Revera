package app.myspoti.spotify;

/** Owned by one break on one document. Time arguments are elapsed milliseconds.
 * Only a refusal BEFORE dispatch can reopen a slot. A lost reply may have played.
 * A permitted Next and a proven paused successor require different operations.
 */
public final class TransitionWindow {
    public static final class Permit {
        private int checks;
        private long next;
        private boolean spent;
        public synchronized boolean eligible(long now) {
            return !spent && checks < 3 && now >= next;
        }
        public synchronized boolean reserve(long now) {
            if (!eligible(now)) return false;
            checks++;
            next = now + 1500L;
            return true;
        }
        public synchronized void dispatched() { spent = true; }
        public synchronized void refusedBeforeSend() { spent = false; }
        public synchronized boolean used() { return spent; }
    }
    public final Permit advance = new Permit();
    public final Permit resume = new Permit();
    private long lastProgress;
    private long blankAt;
    private long lastSample;
    private int blankCount;
    private int failures;
    private boolean stopped;
    private boolean cancelled;
    public TransitionWindow(long now) { lastProgress = lastSample = now; }

    public synchronized void cancel() { cancelled = true; }
    public synchronized boolean active() { return !stopped && !cancelled; }
    public synchronized void stop() { stopped = true; }
    public synchronized boolean stopped() { return stopped; }
    public synchronized void progress(long now) {
        lastProgress = now;
        clearSamples();
    }
    public synchronized void clearSamples() {
        blankCount = 0;
        failures = 0;
    }
    private void sample(long now) {
        if (now < lastSample || now - lastSample > 9000L) clearSamples();
        if (now < lastProgress) lastProgress = now;
        lastSample = now;
    }
    public synchronized boolean failed(long now) {
        sample(now);
        blankCount = 0;
        failures++;
        return failures >= 3 && now - lastProgress >= 15000L;
    }
    public synchronized void blank(long now) {
        sample(now);
        failures = 0;
        if (blankCount++ == 0) blankAt = now;
    }
    public synchronized boolean confirmed(long now) {
        return blankCount >= 2 && now - blankAt >= 3000L && now - lastProgress >= 4000L;
    }
    public synchronized boolean expired(long now) {
        return confirmed(now) && now - blankAt >= 12000L;
    }
    public synchronized boolean stalled(long now) { return now - lastProgress >= 22000L; }
}
