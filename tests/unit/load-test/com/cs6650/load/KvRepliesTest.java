package com.cs6650.load;

import com.cs6650.kv.VersionedValue;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KvRepliesTest {

    @Test
    void writeReplyBecomesATupleWithTheSentValue() throws Exception {
        KvReplies.Reply reply = KvReplies.parseWrite(
                "{\"key\":\"hot-1\",\"version\":3,\"writer_id\":\"n1\",\"operation_id\":\"op-9\",\"node_id\":\"n1\"}",
                "hot-1", "r42");
        assertEquals(new VersionedValue("hot-1", "r42", 3, "n1", "op-9"), reply.tuple());
        assertEquals("n1", reply.nodeId());
    }

    @Test
    void valueReplyKeepsTheReturnedValueAndNode() throws Exception {
        KvReplies.Reply reply = KvReplies.parseValue(
                "{\"key\":\"hot-2\",\"value\":\"\",\"version\":1,\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"n4\"}",
                "hot-2");
        assertEquals(new VersionedValue("hot-2", "", 1, "n1", "op"), reply.tuple());
        assertEquals("n4", reply.nodeId());
    }

    @Test
    void bodiesThatBreakTheContractAreRejected() {
        String[] badValueReplies = {
                "",
                "not json",
                "{\"key\":\"hot-1\",\"value\":\"v\",\"version\":1,\"writer_id\":\"n1\",\"operation_id\":\"op\"}",
                "{\"key\":\"hot-1\",\"value\":\"v\",\"version\":1,\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"\"}",
                "{\"key\":\"hot-1\",\"value\":\"v\",\"version\":0,\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"n1\"}",
                "{\"key\":\"hot-1\",\"value\":\"v\",\"version\":\"1\",\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"n1\"}",
                "{\"key\":\"hot-1\",\"version\":1,\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"n1\"}",
                "{\"key\":\"hot-1\",\"value\":\"v\",\"version\":1,\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"n1\",\"extra\":1}",
                "{\"key\":\"hot-9\",\"value\":\"v\",\"version\":1,\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"n1\"}",
        };
        for (String body : badValueReplies) {
            assertThrows(KvReplies.ProtocolException.class, () -> KvReplies.parseValue(body, "hot-1"), body);
        }
        assertThrows(KvReplies.ProtocolException.class, () -> KvReplies.parseWrite(
                "{\"key\":\"hot-1\",\"version\":2,\"writer_id\":\"\",\"operation_id\":\"op\",\"node_id\":\"n1\"}",
                "hot-1", "v"));
    }

    @Test
    void errorCodeIsReadFromErrorBodiesOnly() {
        assertEquals("NOT_LEADER", KvReplies.errorCode("{\"error\":\"NOT_LEADER\",\"message\":\"use n1\"}"));
        assertNull(KvReplies.errorCode(""));
        assertNull(KvReplies.errorCode("<html>Bad Gateway</html>"));
        assertNull(KvReplies.errorCode("{\"error\":5}"));
    }
}
