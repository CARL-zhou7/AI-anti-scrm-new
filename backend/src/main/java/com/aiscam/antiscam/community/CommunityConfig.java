package com.aiscam.antiscam.community;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Module-2 clock: every review boundary (24h window, expiry settlement) is driven by one UTC clock. */
@Configuration
public class CommunityConfig {
    /** Injectable UTC clock so expiry and vote boundaries are fixed in tests. */
    public static final class ReviewClock {
        private final Clock clock;

        public ReviewClock(Clock clock) {
            this.clock = clock;
        }

        public Instant now() {
            return clock.instant().truncatedTo(ChronoUnit.MILLIS);
        }
    }

    @Bean
    ReviewClock reviewClock() {
        return new ReviewClock(Clock.systemUTC());
    }
}
