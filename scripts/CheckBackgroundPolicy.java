import java.util.Random;
import static me.rerere.rikkahub.service.background.BackgroundPolicy.*;

// Compile alongside BackgroundPolicy.java with javac -d <temporary-directory>.
public class CheckBackgroundPolicy {
    static void check(boolean ok, int step) {
        if (!ok) throw new AssertionError("seed 206, step " + step);
    }

    public static void main(String[] args) {
        Random random = new Random(206);
        long start = 1_800_000_000_000L;
        for (int i = 0; i < 512; i++) {
            long approved = start + random.nextInt(86400) * 1000L;
            long due = approved + (1 + random.nextInt(2880)) * 60000L;
            long cutoff = followUpExpiry(approved, due);
            check(cutoff == due + 21600000L, i);
            check(!authorized(false, approved, cutoff, due), i);
            check(!authorized(true, approved, cutoff, approved - 1), i);
            check(authorized(true, approved, cutoff, cutoff - 1), i);
            check(!authorized(true, approved, cutoff, cutoff), i);
            check(!authorized(true, approved, approved + 194400001L, due), i);

            // Independent minute scan against the UTC wall clock and a rolling quota.
            int limit = 1 + random.nextInt(4);
            long[] attempts = new long[random.nextInt(6)];
            for (int j = 0; j < attempts.length; j++)
                attempts[j] = start - random.nextInt(1800) * 60000L;
            long expected = start;
            for (int minute = 0; minute < 2880; minute++, expected += 60000L) {
                int count = 0;
                boolean spaced = true;
                for (long attempt : attempts) {
                    if (expected - attempt < 86400000L) count++;
                    if (expected - attempt < 3600000L) spaced = false;
                }
                long hour = expected / 3600000L % 24;
                if (count < limit && spaced && hour >= 8 && hour < 22) break;
            }
            check(nextAllowed(start, "UTC", 22, 8, attempts, limit) == expected, i);
        }
        System.out.println("PASS BackgroundPolicy seed=206 steps=512");
    }
}
