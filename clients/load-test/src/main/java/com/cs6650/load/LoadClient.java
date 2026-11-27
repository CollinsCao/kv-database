package com.cs6650.load;
import java.util.Arrays;
public final class LoadClient {
    private LoadClient() {}
    public static void main(String[] args) {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println("Scaffold only. Implement the Assignment 2 client adaptation per docs/agreements.md.");
            return;
        }
        System.err.println("NOT_IMPLEMENTED: workload generator and CSV/summary outputs are pending.");
        System.exit(2);
    }
}
