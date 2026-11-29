package io.github.llm4j.businessdrive.store;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * How far each channel has earned the right to post without asking. Every channel starts by asking
 * a person. After {@link #PROMOTE_AFTER} approvals in a row it may post on its own, if the
 * workspace's ceiling for the channel allows it; even then every {@link #SPOT_CHECK_EVERY}th post
 * is put to a person. One decline sends the channel back to asking, with its streak at zero. The
 * numbers are rules in code: no model, and no wording in a post, can move a channel up. Thread-safe.
 */
public final class TrustLedger {

    /** Approvals in a row a channel needs before it may post on its own. */
    public static final int PROMOTE_AFTER = 10;

    /** While a channel posts on its own, one post in this many is still put to a person. */
    public static final int SPOT_CHECK_EVERY = 10;

    /** Where a channel stands. */
    public enum Level { ASKS, ACTS }

    /**
     * One channel's record.
     *
     * @param streak approvals in a row since the last decline
     * @param onItsOwn posts made without asking since the last person's decision
     */
    public record Standing(Level level, int streak, int onItsOwn, int approvals, int declines, int posted) {
        static final Standing NEW = new Standing(Level.ASKS, 0, 0, 0, 0, 0);
    }

    /** What the ledger says about the next post on a channel. */
    public record Decision(boolean acts, String reason) {}

    /** The document on disk: each channel's standing. */
    public record Book(Map<String, Standing> channels) {
        /** Copies the channels. */
        public Book {
            channels = Map.copyOf(channels);
        }
    }

    private final JsonFile<Book> file;

    /** A ledger kept at {@code file}, or in memory when it is null. */
    public TrustLedger(Path file) {
        this.file = new JsonFile<>(file, Book.class, () -> new Book(Map.of()));
    }

    /** Whether the next post on {@code channel} may go out without a person, and why. */
    public synchronized Decision next(String channel, boolean ceilingAllowsActing) {
        Standing s = standing(channel);
        if (!ceilingAllowsActing) return new Decision(false, "the workspace's ceiling for " + channel + " is to ask every time");
        if (s.level() != Level.ACTS) return new Decision(false, channel + " has " + s.streak() + " of the " + PROMOTE_AFTER + " approvals in a row it needs to post on its own");
        if (s.onItsOwn() >= SPOT_CHECK_EVERY - 1) return new Decision(false, "a spot check: one post in " + SPOT_CHECK_EVERY + " on " + channel + " is still put to a person");
        return new Decision(true, channel + " has earned the right to post on its own");
    }

    /** A person approved a post on {@code channel}, as written. */
    public synchronized Standing approved(String channel) {
        return change(channel, s -> {
            int streak = s.streak() + 1;
            Level level = streak >= PROMOTE_AFTER ? Level.ACTS : s.level();
            return new Standing(level, streak, 0, s.approvals() + 1, s.declines(), s.posted() + 1);
        });
    }

    /** {@code channel} posted without asking. */
    public synchronized Standing postedOnItsOwn(String channel) {
        return change(channel, s -> new Standing(s.level(), s.streak(), s.onItsOwn() + 1, s.approvals(), s.declines(), s.posted() + 1));
    }

    /** A person declined a post on {@code channel}: back to asking, from zero. */
    public synchronized Standing declined(String channel) {
        return change(channel, s -> new Standing(Level.ASKS, 0, 0, s.approvals(), s.declines() + 1, s.posted()));
    }

    /** Where {@code channel} stands now. */
    public synchronized Standing standing(String channel) {
        return file.get().channels().getOrDefault(Objects.requireNonNull(channel, "channel"), Standing.NEW);
    }

    /** Every channel's standing. */
    public synchronized Map<String, Standing> all() {
        return file.get().channels();
    }

    private Standing change(String channel, java.util.function.UnaryOperator<Standing> how) {
        Objects.requireNonNull(channel, "channel");
        Standing[] result = new Standing[1];
        file.update(book -> {
            Map<String, Standing> channels = new HashMap<>(book.channels());
            result[0] = how.apply(channels.getOrDefault(channel, Standing.NEW));
            channels.put(channel, result[0]);
            return new Book(channels);
        });
        return result[0];
    }
}
