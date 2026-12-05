package com.cs6650.kv;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DelaySupportTest {
    @Test
    void defaultsMatchTheAssignment() {
        DelaySupport delays = DelaySupport.defaults();
        assertEquals(Duration.ofMillis(200), delays.writeDelay());
        assertEquals(Duration.ofMillis(50), delays.readDelay());
    }

    @Test
    void injectedSleeperReceivesTheConfiguredDelaysWithoutActuallyWaiting() throws Exception {
        List<Duration> observed = new ArrayList<>();
        DelaySupport delays = new DelaySupport(Duration.ofMillis(7), Duration.ofMillis(3), observed::add);
        delays.awaitWrite();
        delays.awaitRead();
        assertEquals(List.of(Duration.ofMillis(7), Duration.ofMillis(3)), observed);
    }

    @Test
    void interruptedSleepIsPropagated() {
        DelaySupport delays = new DelaySupport(Duration.ZERO, Duration.ZERO, ignored -> {
            throw new InterruptedException("stop");
        });
        assertThrows(InterruptedException.class, delays::awaitWrite);
    }

    @Test
    void negativeAndNullConfigurationIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new DelaySupport(Duration.ofMillis(-1), Duration.ZERO, ignored -> {}));
        assertThrows(NullPointerException.class,
                () -> new DelaySupport(Duration.ZERO, null, ignored -> {}));
        assertThrows(NullPointerException.class,
                () -> new DelaySupport(Duration.ZERO, Duration.ZERO, null));
    }
}
