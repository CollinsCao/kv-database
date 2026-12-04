package com.cs6650.load;

import com.cs6650.kv.VersionedValue;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClassifiedTest {

    private static final String WRITE_REPLY =
            "{\"key\":\"hot-1\",\"version\":2,\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"n1\"}";
    private static final String VALUE_REPLY =
            "{\"key\":\"hot-1\",\"value\":\"v\",\"version\":2,\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"n3\"}";

    private static Classified write(HttpOutcome http) {
        return Classified.of(OpType.WRITE, "hot-1", "sent", http);
    }

    private static Classified read(HttpOutcome http) {
        return Classified.of(OpType.READ, "hot-1", null, http);
    }

    @Test
    void expectedStatusWithAValidBodyIsOk() {
        Classified w = write(HttpOutcome.response(201, WRITE_REPLY));
        assertEquals(Outcome.OK, w.outcome());
        assertEquals(new VersionedValue("hot-1", "sent", 2, "n1", "op"), w.reply().tuple());
        assertEquals("", w.error());
        Classified r = read(HttpOutcome.response(200, VALUE_REPLY));
        assertEquals(Outcome.OK, r.outcome());
        assertEquals("n3", r.reply().nodeId());
    }

    @Test
    void theOtherOperationsSuccessStatusIsNotASuccess() {
        assertEquals(Outcome.OTHER_HTTP, write(HttpOutcome.response(200, VALUE_REPLY)).outcome());
        assertEquals(Outcome.OTHER_HTTP, read(HttpOutcome.response(201, WRITE_REPLY)).outcome());
    }

    @Test
    void notFoundIsItsOwnOutcomeForReadsOnly() {
        String body = "{\"error\":\"NOT_FOUND\",\"message\":\"Key not found\"}";
        Classified r = read(HttpOutcome.response(404, body));
        assertEquals(Outcome.NOT_FOUND, r.outcome());
        assertEquals("http_404:NOT_FOUND", r.error());
        assertNull(r.reply());
        assertEquals(Outcome.OTHER_HTTP, write(HttpOutcome.response(404, body)).outcome());
    }

    @Test
    void notFoundWithoutAnErrorBodyIsNotAMissingKey() {
        // What the Terraform ALB returns for a path outside its /kv rule
        Classified alb = read(HttpOutcome.response(404, "Unknown public API path"));
        assertEquals(Outcome.OTHER_HTTP, alb.outcome());
        assertEquals("http_404", alb.error());
        assertEquals(Outcome.OTHER_HTTP, read(HttpOutcome.response(404, "")).outcome());
    }

    @Test
    void errorStatusesKeepTheirErrorCode() {
        Classified unavailable = read(HttpOutcome.response(503, "{\"error\":\"DEPENDENCY_FAILURE\",\"message\":\"m\"}"));
        assertEquals(Outcome.UNAVAILABLE, unavailable.outcome());
        assertEquals("http_503:DEPENDENCY_FAILURE", unavailable.error());
        Classified notLeader = write(HttpOutcome.response(409, "{\"error\":\"NOT_LEADER\",\"message\":\"m\"}"));
        assertEquals(Outcome.OTHER_HTTP, notLeader.outcome());
        assertEquals("http_409:NOT_LEADER", notLeader.error());
        Classified badGateway = read(HttpOutcome.response(502, "<html>Bad Gateway</html>"));
        assertEquals(Outcome.OTHER_HTTP, badGateway.outcome());
        assertEquals("http_502", badGateway.error());
    }

    @Test
    void failuresWithoutAResponseKeepTheirDetail() {
        Classified timeout = read(HttpOutcome.timeout("TimeoutException"));
        assertEquals(Outcome.TIMEOUT, timeout.outcome());
        assertEquals("timeout: TimeoutException", timeout.error());
        Classified refused = write(HttpOutcome.transport("ConnectException: refused"));
        assertEquals(Outcome.TRANSPORT, refused.outcome());
        assertEquals("transport: ConnectException: refused", refused.error());
    }

    @Test
    void expectedStatusWithABadBodyIsAProtocolFailure() {
        Classified c = read(HttpOutcome.response(200, "{\"key\":\"hot-1\"}"));
        assertEquals(Outcome.PROTOCOL, c.outcome());
        assertTrue(c.error().startsWith("protocol: "));
        assertNull(c.reply());
    }
}
