package com.cs6650.kv;
import java.util.Comparator;
/** Internal wire value. An integer version plus stable tie-break metadata. */
public record VersionedValue(String key, String value, long version, String writer_id, String operation_id) {
    public static final Comparator<VersionedValue> ORDER = Comparator.comparingLong(VersionedValue::version)
        .thenComparing(VersionedValue::writer_id).thenComparing(VersionedValue::operation_id);
    public VersionedValue {
        new WriteRequest(key, value);
        if (version < 1) throw new IllegalArgumentException("version starts at 1");
        if (writer_id == null || writer_id.isEmpty() || operation_id == null || operation_id.isEmpty())
            throw new IllegalArgumentException("writer_id and operation_id are required");
    }
}
