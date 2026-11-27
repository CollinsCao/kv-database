package com.cs6650.kv;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class WireAgreementTest {
    @Test void emptyValueIsValid() throws Exception {
        assertEquals("", ProtocolJson.mapper().readValue("{\"key\":\"a\",\"value\":\"\"}", WriteRequest.class).value());
    }
    @Test void emptyOrMissingKeyIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new WriteRequest("", "v"));
        assertThrows(IllegalArgumentException.class, () -> new WriteRequest(null, "v"));
    }
    @Test void missingValueIsRejected() { assertThrows(IllegalArgumentException.class, () -> new WriteRequest("k", null)); }
    @Test void unknownAndCoercedFieldsAreRejected() {
        for (String s : new String[]{"{\"key\":\"a\",\"value\":3}", "{\"key\":\"a\",\"value\":\"v\",\"extra\":true}"})
            assertThrows(Exception.class, () -> ProtocolJson.mapper().readValue(s, WriteRequest.class));
    }
    @Test void versionsCannotStartAtZero() {
        assertThrows(IllegalArgumentException.class, () -> new VersionedValue("a", "v", 0, "n1", "op"));
    }
    @Test void highestVersionWinsBeforeTieBreaks() {
        var older = new VersionedValue("a", "old", 1, "n5", "z");
        var newer = new VersionedValue("a", "new", 2, "n1", "a");
        assertTrue(VersionedValue.ORDER.compare(newer, older) > 0);
    }
    @Test void concurrentEqualVersionsHaveDeterministicOrder() {
        var a = new VersionedValue("a", "x", 2, "n1", "a");
        var b = new VersionedValue("a", "y", 2, "n2", "a");
        assertTrue(VersionedValue.ORDER.compare(b, a) > 0);
        assertTrue(VersionedValue.ORDER.compare(a, b) < 0);
    }
}
