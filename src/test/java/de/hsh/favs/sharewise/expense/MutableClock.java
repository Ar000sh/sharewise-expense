package de.hsh.favs.sharewise.expense;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/** Controllable UTC clock for deterministic tests of deadlines and timestamps. */
public class MutableClock extends Clock {

	public static final Instant START = Instant.parse("2027-06-02T12:00:00Z");

	private final AtomicReference<Instant> current = new AtomicReference<>(START);

	public void reset() {
		current.set(START);
	}

	public void set(Instant instant) {
		current.set(instant);
	}

	public void advance(Duration duration) {
		current.updateAndGet(now -> now.plus(duration));
	}

	@Override
	public ZoneId getZone() {
		return ZoneOffset.UTC;
	}

	@Override
	public Clock withZone(ZoneId zone) {
		return this;
	}

	@Override
	public Instant instant() {
		return current.get();
	}

}
