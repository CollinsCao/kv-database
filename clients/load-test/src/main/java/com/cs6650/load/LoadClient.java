package com.cs6650.load;

import java.util.Arrays;

/**
 * Load client entry point. Exit codes: 0 on success or --help, 2 for invalid arguments.
 * See LoadConfig.USAGE for the arguments.
 */
public final class LoadClient {
    private LoadClient() {}

    public static void main(String[] args) {
        if (Arrays.asList(args).contains("--help")) {
            System.out.print(LoadConfig.USAGE);
            return;
        }
        LoadConfig config;
        try {
            config = LoadConfig.parse(args);
        } catch (UsageException e) {
            System.err.println("error: " + e.getMessage());
            System.err.println();
            System.err.print(LoadConfig.USAGE);
            System.exit(2);
            return;
        }
        System.err.println("NOT_IMPLEMENTED: arguments for run " + config.runId()
                + " are valid, but the workload runner is pending.");
        System.exit(2);
    }
}
