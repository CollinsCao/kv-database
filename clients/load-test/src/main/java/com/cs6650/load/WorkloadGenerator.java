package com.cs6650.load;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Builds the exact, seeded sequence of operations a run executes.
 *
 * Exact ratio: the run has exactly {@code writes} writes and {@code reads} reads, shuffled together,
 * so the observed write share equals the requested one (no per-request coin flip).
 *
 * Same-key clustering: every operation uses one of a small set of hot keys, chosen uniformly.
 * With K keys, consecutive operations on a key are on average K positions apart in the sequence,
 * and the workers start operations in sequence order, so with T workers about T/K operations on
 * each key are in flight at once. Reads and writes on a key therefore interleave closely in time;
 * the gap_ns and previous_op_same_key columns of attempts.csv measure exactly how closely.
 *
 * Determinism: java.util.Random's algorithm is fixed by the Java specification, so a seed gives
 * the same sequence on every JVM and machine.
 */
public final class WorkloadGenerator {
    private WorkloadGenerator() {}

    /** The hot keys {@code hot-1} .. {@code hot-<count>}, matching the contract examples. */
    public static List<String> hotKeys(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("need at least one hot key, got " + count);
        }
        List<String> keys = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            keys.add("hot-" + i);
        }
        return List.copyOf(keys);
    }

    /** The timed operations: exactly {@code writes} writes and {@code reads} reads, in seeded order. */
    public static List<Operation> generate(int writes, int reads, List<String> keys, long seed) {
        if (writes < 0 || reads < 0) {
            throw new IllegalArgumentException("write and read counts must be non-negative");
        }
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("need at least one key");
        }
        int total = Math.addExact(writes, reads);
        OpType[] types = new OpType[total];
        for (int i = 0; i < total; i++) {
            types[i] = i < writes ? OpType.WRITE : OpType.READ;
        }

        Random random = new Random(seed);
        // Fisher–Yates shuffle: every arrangement of the types is equally likely
        for (int i = total - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            OpType t = types[i];
            types[i] = types[j];
            types[j] = t;
        }

        List<Operation> operations = new ArrayList<>(total);
        for (int i = 0; i < total; i++) {
            String key = keys.get(random.nextInt(keys.size()));
            // The value names its request, so a value read back identifies the write that produced it
            String value = types[i] == OpType.WRITE ? "r" + i : null;
            operations.add(new Operation(i, key, types[i], value));
        }
        return List.copyOf(operations);
    }

    /** One write per key, in key order, run before the timed operations so every key has a version. */
    public static List<Operation> warmup(List<String> keys) {
        List<Operation> operations = new ArrayList<>(keys.size());
        for (int i = 0; i < keys.size(); i++) {
            operations.add(new Operation(-(i + 1), keys.get(i), OpType.WRITE, "warmup"));
        }
        return List.copyOf(operations);
    }
}
