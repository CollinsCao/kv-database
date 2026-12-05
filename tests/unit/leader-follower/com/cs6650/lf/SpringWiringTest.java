package com.cs6650.lf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Optional;

import com.cs6650.kv.LocalStore;
import com.cs6650.kv.VersionedValue;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class SpringWiringTest {

    @Test
    void validLocalStoreBeanRegistersServiceAndControllerDependencies() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(LocalStore.class, () -> new TestLocalStore());
            context.registerBean(PeerTransport.class, () -> mock(PeerTransport.class));
            context.registerBean(LfConfiguration.class, SpringWiringTest::configuration);
            context.registerBean(DelaySupport.class, SpringWiringTest::noDelay);
            context.registerBean(OperationIdGenerator.class, () -> () -> "op-test");
            context.registerBean(OrderedReplicationCoordinator.class, OrderedReplicationCoordinator::new);
            context.registerBean(LeaderFollowerService.class);
            context.registerBean(ScaffoldController.class);
            context.refresh();

            assertThat(context.getBean(LeaderFollowerService.class)).isNotNull();
            assertThat(context.getBean(ScaffoldController.class)).isNotNull();
            assertThat(context.getBean(LocalStore.class)).isInstanceOf(TestLocalStore.class);
        }
    }

    @Test
    void missingLocalStoreProducesExplicitConstructorDependencyFailure() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(PeerTransport.class, () -> mock(PeerTransport.class));
            context.registerBean(LfConfiguration.class, SpringWiringTest::configuration);
            context.registerBean(DelaySupport.class, SpringWiringTest::noDelay);
            context.registerBean(OperationIdGenerator.class, () -> () -> "op-test");
            context.registerBean(OrderedReplicationCoordinator.class, OrderedReplicationCoordinator::new);
            context.registerBean(LeaderFollowerService.class);

            org.junit.jupiter.api.Assertions.assertThrows(Exception.class, context::refresh);
        }
    }

    private static LfConfiguration configuration() {
        LfConfiguration c = new LfConfiguration();
        c.setNodeId("n1");
        c.setRole("leader");
        c.setNodeCount(5);
        c.setLeaderUrl("http://lf1:8080");
        c.setFollowerUrls(List.of("http://lf2:8080", "http://lf3:8080", "http://lf4:8080", "http://lf5:8080"));
        c.setWriteQuorumSize(5);
        c.setReadQuorumSize(1);
        c.validate();
        return c;
    }

    private static final class TestLocalStore implements LocalStore {
        @Override public Optional<VersionedValue> get(String key) { return Optional.empty(); }
        @Override public boolean applyIfNewer(VersionedValue value) { return true; }
        @Override public long reserveNextVersion(String key) { return 1L; }
    }

    private static DelaySupport noDelay() {
        return new DelaySupport() {
            @Override public void awaitWriteDelay() {}
            @Override public void awaitReadDelay() {}
        };
    }
}
