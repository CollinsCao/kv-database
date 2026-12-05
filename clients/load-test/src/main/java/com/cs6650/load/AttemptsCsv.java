package com.cs6650.load;

import com.cs6650.kv.VersionedValue;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Writes attempts.csv with exactly the columns of contracts/attempts-header.csv.
 * A value that is absent (no reply, no reference, a key's first gap, a write's stale verdict)
 * is an empty field, never 0. Fields containing a comma, quote or line break are quoted (RFC 4180).
 */
public final class AttemptsCsv {
    private AttemptsCsv() {}

    public static final List<String> HEADER = List.of(
            "run_id", "request_id", "key", "operation", "target_node", "coordinator_node",
            "start_epoch_ms", "start_offset_ns", "end_offset_ns", "latency_ns", "http_status",
            "returned_version", "returned_writer_id", "returned_operation_id",
            "reference_version_at_start", "reference_writer_id_at_start", "reference_operation_id_at_start",
            "stale", "previous_op_same_key", "gap_ns", "inflight_write_at_start", "error");

    public static void write(Path file, List<AttemptRecord> records) throws IOException {
        try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            out.write(String.join(",", HEADER));
            out.write('\n');
            for (AttemptRecord record : records) {
                out.write(row(record));
                out.write('\n');
            }
        }
    }

    static String row(AttemptRecord r) {
        VersionedValue returned = r.returned();
        VersionedValue reference = r.referenceAtStart();
        String[] fields = {
                r.runId(),
                Long.toString(r.requestId()),
                r.key(),
                r.operation().csvName(),
                r.targetNode(),
                orEmpty(r.coordinatorNode()),
                Long.toString(r.startEpochMs()),
                Long.toString(r.startOffsetNs()),
                Long.toString(r.endOffsetNs()),
                Long.toString(r.latencyNs()),
                r.httpStatus() == 0 ? "" : Integer.toString(r.httpStatus()),
                returned == null ? "" : Long.toString(returned.version()),
                returned == null ? "" : returned.writer_id(),
                returned == null ? "" : returned.operation_id(),
                reference == null ? "" : Long.toString(reference.version()),
                reference == null ? "" : reference.writer_id(),
                reference == null ? "" : reference.operation_id(),
                r.stale() == null ? "" : r.stale().csvValue(),
                r.previousOpSameKey() == null ? "" : r.previousOpSameKey().csvName(),
                r.gapNs() == null ? "" : Long.toString(r.gapNs()),
                Boolean.toString(r.inflightWriteAtStart()),
                orEmpty(r.error()),
        };
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) {
                line.append(',');
            }
            line.append(escape(fields[i]));
        }
        return line.toString();
    }

    static String escape(String field) {
        if (field.indexOf(',') < 0 && field.indexOf('"') < 0 && field.indexOf('\n') < 0 && field.indexOf('\r') < 0) {
            return field;
        }
        return '"' + field.replace("\"", "\"\"") + '"';
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }
}
