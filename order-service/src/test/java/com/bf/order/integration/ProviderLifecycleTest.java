package com.bf.order.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

class ProviderLifecycleTest {
    private static final Duration RELEASE_DEADLINE = Duration.ofSeconds(3);

    @TempDir private Path directory;

    @Test
    void preparedSnapshotRemainsAtomicAndUnchangedUntilAnOwnedReaderReleasesIt() throws Exception {
        Path target = directory.resolve("grants.json");
        Path next = directory.resolve("grants.json.next");
        String prepared = "fixed original timestamps, scope and verifier snapshot";
        Files.writeString(target, "previous complete snapshot");
        Files.writeString(next, prepared);
        boolean windows = System.getProperty("os.name", "").startsWith("Windows");
        try (var reader = new FileInputStream(target.toFile());
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                if (windows) {
                    // A known owned handle reproduces Windows's non-delete-sharing failure
                    // directly.
                    assertThatThrownBy(
                                    () ->
                                            Files.move(
                                                    next,
                                                    target,
                                                    StandardCopyOption.REPLACE_EXISTING,
                                                    StandardCopyOption.ATOMIC_MOVE))
                            .isInstanceOf(AccessDeniedException.class);
                }
                var published =
                        executor.submit(
                                () -> {
                                    RoutingProvidersPostgresTest.Provider.publishRegistrySnapshot(
                                            next, target);
                                    return true;
                                });
                if (windows) {
                    assertThatThrownBy(() -> published.get(100, TimeUnit.MILLISECONDS))
                            .isInstanceOf(TimeoutException.class);
                }
                reader.close();
                assertThat(published.get(2, TimeUnit.SECONDS)).isTrue();
                assertThat(Files.readString(target)).isEqualTo(prepared);
                assertThat(next).doesNotExist();
            } finally {
                reader.close();
            }
        }
    }

    @Test
    void aPersistentlyLockedSnapshotHasABoundedFailureWithoutChangingPreparedBytes()
            throws Exception {
        Path target = directory.resolve("locked.json");
        Path next = directory.resolve("locked.json.next");
        Files.writeString(target, "old complete snapshot");
        Files.writeString(next, "new fixed snapshot");
        try (var reader = new FileInputStream(target.toFile())) {
            if (System.getProperty("os.name", "").startsWith("Windows")) {
                long started = System.nanoTime();
                assertThatThrownBy(
                                () ->
                                        RoutingProvidersPostgresTest.Provider
                                                .publishRegistrySnapshot(next, target))
                        .isInstanceOf(AccessDeniedException.class);
                assertThat(Duration.ofNanos(System.nanoTime() - started))
                        .isLessThan(Duration.ofSeconds(2));
                assertThat(Files.readString(target)).isEqualTo("old complete snapshot");
                assertThat(Files.readString(next)).isEqualTo("new fixed snapshot");
            } else {
                RoutingProvidersPostgresTest.Provider.publishRegistrySnapshot(next, target);
                assertThat(Files.readString(target)).isEqualTo("new fixed snapshot");
            }
        }
    }

    @Test
    void ownedChildTerminatesBeforeItsPortIsExclusivelyReserved() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes =
                Path.of(
                                ProviderLifecycleTest.class
                                        .getProtectionDomain()
                                        .getCodeSource()
                                        .getLocation()
                                        .toURI())
                        .toString();
        Process child = new ProcessBuilder(java, "-cp", classes, Child.class.getName()).start();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var portLine =
                        executor.submit(
                                () ->
                                        new BufferedReader(
                                                        new InputStreamReader(
                                                                child.getInputStream()))
                                                .readLine());
                int port = Integer.parseInt(portLine.get(5, TimeUnit.SECONDS));
                assertThat(child.isAlive()).isTrue();
                RoutingProvidersPostgresTest.Provider.terminateOwned(child);
                assertThat(child.isAlive()).isFalse();
                try (var reservation =
                        RoutingProvidersPostgresTest.Provider.reserveAfterTermination(
                                child, port, RELEASE_DEADLINE)) {
                    assertThat(reservation.getLocalPort()).isEqualTo(port);
                    assertThatThrownBy(
                                    () ->
                                            new ServerSocket(
                                                    port, 1, InetAddress.getLoopbackAddress()))
                            .isInstanceOf(BindException.class);
                }
            } finally {
                RoutingProvidersPostgresTest.Provider.terminateOwned(child);
            }
        }
    }

    @Test
    void reservationRefusesAnUnterminatedProcess() {
        var process = new ControlledProcess(true);
        assertThatThrownBy(
                        () ->
                                RoutingProvidersPostgresTest.Provider.reserveAfterTermination(
                                        process, 0, RELEASE_DEADLINE))
                .isInstanceOf(IllegalStateException.class);
        assertThat(process.destroyed).isFalse();
    }

    @Test
    void forcedTerminationMustActuallyComplete() {
        var process = new ControlledProcess(true);
        assertThatThrownBy(() -> RoutingProvidersPostgresTest.Provider.terminateOwned(process))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("did not terminate");
        assertThat(process.destroyed).isTrue();
        assertThat(process.forced).isTrue();
    }

    @Test
    void portReleaseIsAnObservedConditionRatherThanAnImmediateBindAssumption() throws Exception {
        var stopped = new ControlledProcess(false);
        try (var blocker = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            int port = blocker.getLocalPort();
            assertThatThrownBy(() -> new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")))
                    .isInstanceOf(BindException.class);
            var future =
                    executor.submit(
                            () ->
                                    RoutingProvidersPostgresTest.Provider.reserveAfterTermination(
                                            stopped, port, RELEASE_DEADLINE));
            assertThat(stopped.observed.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(future.isDone()).isFalse();
            blocker.close();
            try (var reservation = future.get(2, TimeUnit.SECONDS)) {
                assertThat(reservation.getLocalPort()).isEqualTo(port);
            }
        }
    }

    @Test
    void persistentListenerFailsWithinDeadlineAndIsNeverTakenOver() throws Exception {
        try (var blocker = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            long started = System.nanoTime();
            assertThatThrownBy(
                            () ->
                                    RoutingProvidersPostgresTest.Provider.reserveAfterTermination(
                                            new ControlledProcess(false),
                                            blocker.getLocalPort(),
                                            Duration.ofMillis(80)))
                    .isInstanceOf(BindException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - started))
                    .isLessThan(Duration.ofSeconds(1));
            assertThat(blocker.isClosed()).isFalse();
        }
    }

    @Test
    void interruptedWaitPreservesTheExistingListener() throws Exception {
        try (var blocker = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread.currentThread().interrupt();
            try {
                assertThatThrownBy(
                                () ->
                                        RoutingProvidersPostgresTest.Provider
                                                .reserveAfterTermination(
                                                        new ControlledProcess(false),
                                                        blocker.getLocalPort(),
                                                        RELEASE_DEADLINE))
                        .isInstanceOf(InterruptedException.class);
                assertThat(blocker.isClosed()).isFalse();
            } finally {
                Thread.interrupted();
            }
        }
    }

    public static class Child {
        public static void main(String[] args) throws Exception {
            try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                System.out.println(server.getLocalPort());
                System.out.flush();
                System.in.read();
            }
        }
    }

    private static class ControlledProcess extends Process {
        private final boolean alive;
        private final CountDownLatch observed = new CountDownLatch(1);
        private boolean destroyed;
        private boolean forced;

        ControlledProcess(boolean alive) {
            this.alive = alive;
        }

        @Override
        public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public int waitFor() {
            return exitValue();
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) {
            return !alive;
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("Controlled process is still alive");
            }
            return 0;
        }

        @Override
        public void destroy() {
            destroyed = true;
        }

        @Override
        public Process destroyForcibly() {
            forced = true;
            return this;
        }

        @Override
        public boolean isAlive() {
            observed.countDown();
            return alive;
        }
    }
}
