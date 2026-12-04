import fraymus.FraynixBoot;
import fraymus.core.DreamscapeBridge;
import fraymus.neural.HrmNeuromorphic;
import fraymus.neural.HyperCortex;
import fraymus.net.AkashicSyncDaemon;

import java.awt.Frame;
import java.awt.event.WindowEvent;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;

public final class FraynixRuntimeProbe {
    private static final Path CHECKPOINT = Path.of(".akashic", "cortex_state.dat");
    private static final Duration WAIT = Duration.ofSeconds(15);

    public static void main(String[] args) {
        try {
            require(args.length == 1, "Expected a probe name");
            switch (args[0]) {
                case "cortex-advance" -> advance();
                case "cortex-restore" -> restore();
                case "cortex-truncated" -> truncated();
                case "port-conflict" -> portConflict();
                case "port-ready" -> portReady();
                case "hrm" -> hrm();
                case "doom-builders" -> doomBuilders();
                case "llm-builder" -> llmBuilder();
                default -> throw new IllegalArgumentException("Unknown probe");
            }
            System.out.println("PASS " + args[0]);
            System.exit(0);
        } catch (Throwable error) {
            System.err.println("FAIL " + error);
            System.exit(1);
        }
    }

    private static void advance() throws Exception {
        Snapshot before = Snapshot.read();
        HyperCortex engine = HyperCortex.getInstance();
        require(engine.getCyclesCompleted() == before.cycles, "Initial cycle count differs");
        before.assertMatches(engine);
        engine.executeCycle();
        require(engine.saveCheckpoint(), "HyperCortex reported a failed checkpoint save");
        Snapshot after = Snapshot.read();
        require(after.cycles == before.cycles + 1, "One cycle must advance the saved count by one");
        after.assertMatches(engine);
        int changed = 0;
        for (int i = 0; i < after.values.length; i++) {
            if (before.values[i] != after.values[i]) changed++;
        }
        require(changed > 0, "The state payload did not change");
        System.out.printf("cycles %d -> %d; %d of %d state values changed%n",
                before.cycles, after.cycles, changed, after.values.length);
    }

    private static void restore() throws Exception {
        Snapshot expected = Snapshot.read();
        HyperCortex engine = HyperCortex.getInstance();
        require(engine.getCyclesCompleted() == expected.cycles, "Restart cycle count differs");
        expected.assertMatches(engine);
        System.out.printf("fresh JVM cycle=%d, bit-exact state values=%d%n",
                engine.getCyclesCompleted(), expected.values.length);
    }

    private static void truncated() throws Exception {
        byte[] suspect = Files.readAllBytes(CHECKPOINT);
        require(suspect.length == 48, "Truncation fixture should contain a header and one state value");
        HyperCortex engine = HyperCortex.getInstance();
        System.out.printf("truncated checkpoint bytes=%d, runtime cycles=%d%n",
                suspect.length, engine.getCyclesCompleted());
        require(engine.getCyclesCompleted() == 0,
                "Truncated checkpoint left its saved cycle count in the runtime");
        require(!engine.saveCheckpoint(), "Explicit save accepted a rejected checkpoint");
        require(Arrays.equals(suspect, Files.readAllBytes(CHECKPOINT)), "Rejected checkpoint was modified");
        require(engine.getStatus().contains("REJECTED"), "Status did not report the rejected checkpoint");
    }

    private static void portConflict() throws Exception {
        try (ServerSocket occupied = new ServerSocket()) {
            occupied.setReuseAddress(false);
            occupied.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            int port = occupied.getLocalPort();
            DreamscapeBridge bridge = new DreamscapeBridge(port);
            FutureTask<Boolean> binding = new FutureTask<>(() -> {
                try {
                    bridge.start();
                    return false;
                } catch (BindException expected) {
                    return true;
                }
            });
            Thread attempt = new Thread(binding, "Dreamscape-probe");
            attempt.setDaemon(true);
            attempt.start();
            try {
                require(binding.get(3, TimeUnit.SECONDS), "Dreamscape unexpectedly bound the occupied socket");
            } finally {
                bridge.stop();
            }
            System.out.println("Dreamscape propagated BindException to its caller");

            AkashicSyncDaemon sync = new AkashicSyncDaemon(null, port);
            try {
                sync.start();
                throw new AssertionError("Akashic start accepted an occupied port");
            } catch (UncheckedIOException expected) {
                require(expected.getCause() instanceof BindException, "Expected a bind exception");
                require(!sync.isAlive(), "Akashic daemon started despite bind failure");
                System.out.println("Akashic start propagated bind failure before starting the daemon");
            } finally {
                sync.shutdown();
            }
        }
    }

    private static void portReady() throws Exception {
        AkashicSyncDaemon sync = new AkashicSyncDaemon(null, 0);
        try {
            sync.start();
            Field field = AkashicSyncDaemon.class.getDeclaredField("serverSocket");
            field.setAccessible(true);
            ServerSocket listener = (ServerSocket) field.get(sync);
            require(listener.isBound() && listener.getInetAddress().isLoopbackAddress(),
                    "Akashic start did not bind a loopback socket");
            try (Socket client = new Socket()) {
                client.connect(listener.getLocalSocketAddress(), 1000);
                require(client.isConnected(), "Connection to the listener failed");
            }
            require(AkashicSyncDaemon.DEFAULT_PORT == 42101, "Unexpected AkashicSync default port");
            System.out.println("Akashic was listening on loopback when start returned");
        } finally {
            sync.shutdown();
            sync.join(2_000);
        }
        require(!sync.isAlive(), "Akashic test daemon failed to stop");
    }

    private static void hrm() throws Exception {
        Map<Thread, Throwable> failures = new ConcurrentHashMap<>();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> failures.put(thread, error));
        boolean clean = true;
        for (int attempt = 1; attempt <= 2; attempt++) {
            var earlierThreads = Thread.getAllStackTraces().keySet();
            HrmNeuromorphic.launch();
            AtomicReference<Frame> frame = new AtomicReference<>();
            waitFor(() -> {
                onEdt(() -> {
                    for (Frame candidate : Frame.getFrames()) {
                        if (candidate.isShowing() && candidate.getTitle().contains("NEUROMORPHIC CORTEX")) {
                            frame.set(candidate);
                        }
                    }
                });
                return frame.get() != null;
            }, "HRM displayable window");
            AtomicReference<Thread> renderer = new AtomicReference<>();
            waitFor(() -> {
                Thread.getAllStackTraces().forEach((thread, stack) -> {
                    if (!earlierThreads.contains(thread) && thread.getName().equals("HRM-Neuromorphic")) {
                        renderer.set(thread);
                    }
                });
                return renderer.get() != null;
            }, "HRM render thread");
            Thread.sleep(300);
            onEdt(() -> frame.get().dispatchEvent(new WindowEvent(frame.get(), WindowEvent.WINDOW_CLOSING)));
            renderer.get().join(2_000);
            Throwable error = failures.get(renderer.get());
            boolean running = renderer.get().isAlive();
            System.out.printf("launch=%d, window closed, renderer alive=%s, uncaught=%s%n",
                    attempt, running, error == null ? "none" : error.toString());
            clean &= !running && error == null;
        }
        require(clean, "Expected both HRM renderers to terminate normally on window close");
    }

    private static void doomBuilders() throws Exception {
        Path output = Path.of("fraynix_src");
        require(!Files.exists(output), "Use an empty fixture directory for this generator probe");
        Method dispatch = FraynixBoot.class.getDeclaredMethod("executeRoutedCommand", String.class);
        dispatch.setAccessible(true);
        Path doomFile = output.resolve("doom.c");
        Path mapsFile = output.resolve("maps.c");
        String generated = invokeAndCapture(dispatch, "builders generate\tDOOM");
        require(generated.contains("Running builder: FrayDoomBuilder"), "Generate alias missed the Doom builder");
        require(generated.contains("FRAY-DOOM SOURCE GENERATED"), "Missing source generation status");
        require(!generated.contains("INSTALLED") && !generated.contains("'doom' to launch"), "Misleading launch status");
        byte[] doom = Files.readAllBytes(doomFile);
        byte[] maps = Files.readAllBytes(mapsFile);
        require(doom.length > 0 && maps.length > 0, "Generated sources should be nonempty");

        String direct = invokeAndCapture(dispatch, "builders run doom");
        require(direct.contains("Running builder: FrayDoomBuilder"), "Existing run command missed the Doom builder");
        require(Arrays.equals(doom, Files.readAllBytes(doomFile)), "Generator forms produced different doom.c");
        require(Arrays.equals(maps, Files.readAllBytes(mapsFile)), "Generator forms produced different maps.c");

        String help = invokeAndCapture(dispatch, "help builders");
        require(help.contains("builders generate [name]") && help.contains("builders run <name>"), "Builder help is stale");
        String invalid = invokeAndCapture(dispatch, "builders generate absent-builder-test");
        require(invalid.contains("Unknown builder: absent-builder-test"), "Unknown key reached the core pipeline");
        System.out.printf("both Doom commands wrote identical sources: doom.c=%d bytes, maps.c=%d bytes%n",
                doom.length, maps.length);
    }

    private static void llmBuilder() throws Exception {
        Path output = Path.of("fraynix_src");
        require(!Files.exists(output), "Use an empty fixture directory for this generator probe");
        Method route = FraynixBoot.class.getDeclaredMethod("routeNaturalLanguageRequest", String.class, boolean.class);
        route.setAccessible(true);
        Method dispatch = FraynixBoot.class.getDeclaredMethod("executeRoutedCommand", String.class);
        dispatch.setAccessible(true);
        String routed = invokeAndCapture(route, "run the llm builder", true);
        require(routed.contains("[router] BUILDERS -> builders run llm"), "The LLM intent did not select its builder");
        require(routed.contains("Running builder: FrayLLMBuilder"), "The LLM builder did not execute");
        require(routed.contains("FRAY-LLM SOURCE GENERATED"), "Missing source generation status");
        require(!routed.contains("FRAY-LLM INSTALLED") && !routed.contains("Type 'ask"), "Misleading install or launch status");
        require(routed.contains("use: ai <question>"), "Missing Java shell guidance");

        String[] files = {"math_kernel.c", "transformer.c", "tokenizer.c", "llm.c", "llm_demo_model.h"};
        byte[][] sources = new byte[files.length][];
        for (int i = 0; i < files.length; i++) {
            sources[i] = Files.readAllBytes(output.resolve(files[i]));
            require(sources[i].length > 0, "Empty file: " + files[i]);
        }
        String direct = invokeAndCapture(dispatch, "builders run llm");
        require(direct.contains("Running builder: FrayLLMBuilder"), "Direct command missed the LLM builder");
        for (int i = 0; i < files.length; i++) {
            require(Arrays.equals(sources[i], Files.readAllBytes(output.resolve(files[i]))),
                    "Routed and direct commands produced different " + files[i]);
            System.out.printf("identical through both paths: %s=%d bytes%n", files[i], sources[i].length);
        }
    }

    private static String invokeAndCapture(Method entrypoint, Object... args) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream capture = new ByteArrayOutputStream();
        try (PrintStream output = new PrintStream(capture, true, StandardCharsets.UTF_8)) {
            System.setOut(output);
            require(Boolean.TRUE.equals(entrypoint.invoke(null, args)), "Command was not dispatched: " + args[0]);
        } finally {
            System.setOut(original);
        }
        return capture.toString(StandardCharsets.UTF_8);
    }

    private static void onEdt(Runnable action) {
        try {
            SwingUtilities.invokeAndWait(action);
        } catch (Exception error) {
            throw new IllegalStateException("EDT action failed", error);
        }
    }

    private static void waitFor(BooleanSupplier condition, String operation) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            require(System.nanoTime() < deadline, "Timed out waiting for " + operation);
            Thread.sleep(25);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Snapshot(int nodes, int dimensions, int cycles, long[] values) {
        static Snapshot read() throws Exception {
            try (DataInputStream input = new DataInputStream(Files.newInputStream(CHECKPOINT))) {
                int nodes = input.readInt();
                int dimensions = input.readInt();
                int cycles = input.readInt();
                require(nodes == 4096 && dimensions == 16, "Unexpected checkpoint shape");
                input.skipNBytes(28);
                long[] values = new long[nodes * dimensions];
                for (int i = 0; i < values.length; i++) {
                    values[i] = input.readLong();
                    require(Double.isFinite(Double.longBitsToDouble(values[i])), "Non-finite checkpoint value");
                }
                require(input.read() == -1, "Extra bytes in the HyperCortex checkpoint");
                return new Snapshot(nodes, dimensions, cycles, values);
            }
        }

        void assertMatches(HyperCortex engine) throws Exception {
            Field cortexField = HyperCortex.class.getDeclaredField("cortex");
            cortexField.setAccessible(true);
            Object[] cortex = (Object[]) cortexField.get(engine);
            require(cortex.length == nodes, "Runtime node count differs");
            Field stateField = cortex[0].getClass().getDeclaredField("state");
            stateField.setAccessible(true);
            int offset = 0;
            for (Object node : cortex) {
                double[] vector = (double[]) stateField.get(node);
                require(vector.length == dimensions, "Runtime state dimension differs");
                for (double value : vector) {
                    if (Double.doubleToRawLongBits(value) != values[offset++]) {
                        throw new AssertionError("Runtime checkpoint value differs at offset " + (offset - 1));
                    }
                }
            }
        }
    }
}
