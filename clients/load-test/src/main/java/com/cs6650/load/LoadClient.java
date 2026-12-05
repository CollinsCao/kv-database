package com.cs6650.load;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Load client entry point: runs one experiment and writes attempts.csv and summary.json.
 *
 * Exit codes: 0 when the run completed, even if requests failed (failures are measurements);
 * 1 if the run could not complete or its output could not be written; 2 for invalid arguments,
 * including an output directory that already holds results. See LoadConfig.USAGE.
 */
public final class LoadClient {
    private LoadClient() {}

    static final String ATTEMPTS_FILE = "attempts.csv";
    static final String SUMMARY_FILE = "summary.json";
    private static final long PROGRESS_SECONDS = 10;

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (Arrays.asList(args).contains("--help")) {
            out.print(LoadConfig.USAGE);
            return 0;
        }
        LoadConfig config;
        try {
            config = LoadConfig.parse(args);
            refuseExistingResults(config.output());
        } catch (UsageException e) {
            err.println("error: " + e.getMessage());
            err.println();
            err.print(LoadConfig.USAGE);
            return 2;
        }

        LoadRunner runner = new LoadRunner(config, new HttpKvTransport(config.timeout()),
                Router.forConfig(config), Clock.SYSTEM);
        err.printf("run %s: %d requests (%d writes, %d reads) on %d threads, %d hot keys, seed %d%n",
                config.runId(), config.requests(), config.writeCount(), config.readCount(),
                config.threads(), config.hotKeys(), config.seed());

        ScheduledExecutorService progress = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "progress");
            thread.setDaemon(true);
            return thread;
        });
        progress.scheduleAtFixedRate(
                () -> err.printf("progress: %d/%d%n", runner.completed(), config.requests()),
                PROGRESS_SECONDS, PROGRESS_SECONDS, TimeUnit.SECONDS);
        try {
            LoadRunner.Result result = runner.run();
            progress.shutdownNow();
            RunSummary summary = RunSummary.from(config, result, System.getProperty("java.version"));
            Files.createDirectories(config.output());
            AttemptsCsv.write(config.output().resolve(ATTEMPTS_FILE), result.attempts());
            summary.write(config.output().resolve(SUMMARY_FILE));
            out.println(headline(summary, config.output()));
            return 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("error: interrupted; no results written");
            return 1;
        } catch (IOException | RuntimeException e) {
            err.println("error: " + e);
            return 1;
        } finally {
            progress.shutdownNow();
        }
    }

    // A rerun with the same --run-id must not silently overwrite an earlier run's evidence
    private static void refuseExistingResults(Path output) {
        for (String name : new String[]{ATTEMPTS_FILE, SUMMARY_FILE}) {
            if (Files.exists(output.resolve(name))) {
                throw new UsageException(output.resolve(name) + " already exists; choose another --output");
            }
        }
    }

    private static String headline(RunSummary s, Path output) {
        return String.format(Locale.ROOT,
                "run %s done in %.1f s: %d ok, %d not ok; stale %d of %d judged reads; results in %s",
                s.runId(), s.wallTimeMs() / 1000, s.successful(), s.unsuccessful(),
                s.staleness().stale(), s.staleness().judged(), output.toAbsolutePath());
    }
}
