package t3gunworks.network;

/**
 * Depth of the Hit.process calls the server is in.
 *
 * The ZombieBuddy advice on Hit.process matches both overloads, and the three-argument one calls the two-argument
 * helper last, right after target.Hit has applied the wound. Without this guard the helper's entry started a new
 * PvP mark (clearing the one that had just recorded the hit) and its exit ended that empty mark, so no PvP log line
 * was ever written. Only the outermost call begins and ends a hit.
 */
public final class HitNesting {
    private static final ThreadLocal<int[]> DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    private HitNesting() {}

    /** Hit.process entry: true for the outermost call. */
    public static boolean enter() {
        return DEPTH.get()[0]++ == 0;
    }

    /** Hit.process exit (also on a throwable): true when the outermost call ends. */
    public static boolean exit() {
        int[] d = DEPTH.get();
        if (d[0] <= 0) {
            d[0] = 0;
            return true;
        }
        return --d[0] == 0;
    }

    /** Current depth (tests). */
    public static int depth() {
        return DEPTH.get()[0];
    }
}
