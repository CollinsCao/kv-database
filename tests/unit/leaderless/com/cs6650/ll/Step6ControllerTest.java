package com.cs6650.ll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.cs6650.kv.ProtocolJson;

/**
 * Step 6: the HTTP layer. MockMvc sends fake HTTP requests straight into the controller
 * (no server, no port). Behind the controller is a real LeaderlessService from TestCluster,
 * so a PUT here really replicates to the other four in-memory nodes.
 *
 * <p>The JSON converter uses ProtocolJson.mapper(), the same strict mapper the real app
 * registers as its ObjectMapper bean, so unknown fields and wrong types are rejected here too.
 */
class Step6ControllerTest {
    private final TestCluster cluster = new TestCluster();
    private final LlConfiguration n1Config = new LlConfiguration("n1",
        TestCluster.IDS.stream().filter(id -> !id.equals("n1")).map(TestCluster::url).toList(), 200, 50);
    private final MockMvc mvc = MockMvcBuilders
        .standaloneSetup(new LeaderlessController(cluster.node("n1"), n1Config))
        .setMessageConverters(new MappingJackson2HttpMessageConverter(ProtocolJson.mapper()))
        .build();

    // ------------------------------------------------------------ helpers

    private ResultActions putKv(String json) throws Exception {
        return mvc.perform(put("/kv").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions getKv(String key) throws Exception {
        return mvc.perform(get("/kv").param("key", key));
    }

    // ------------------------------------------------------------ PUT /kv

    @Test
    void putReturns201WithAllWriteReplyFields() throws Exception {
        putKv("{\"key\":\"k\",\"value\":\"v\"}")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.key").value("k"))
            .andExpect(jsonPath("$.version").value(1))
            .andExpect(jsonPath("$.writer_id").value("n1"))
            .andExpect(jsonPath("$.operation_id").isNotEmpty())
            .andExpect(jsonPath("$.node_id").value("n1"));
    }

    @Test
    void putAcceptsEmptyStringValue() throws Exception {
        putKv("{\"key\":\"k\",\"value\":\"\"}").andExpect(status().isCreated());
    }

    @Test
    void putRejectsEmptyKey() throws Exception {
        putKv("{\"key\":\"\",\"value\":\"v\"}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void putRejectsMissingValue() throws Exception {
        putKv("{\"key\":\"test-key\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void putRejectsNonStringValue() throws Exception {
        putKv("{\"key\":\"test-key\",\"value\":42}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void putRejectsUnknownField() throws Exception {
        putKv("{\"key\":\"k\",\"value\":\"v\",\"extra\":1}").andExpect(status().isBadRequest());
    }

    @Test
    void putReturns503WhenAPeerIsDown() throws Exception {
        cluster.failingPeers.add("n4");
        putKv("{\"key\":\"test-key\",\"value\":\"v\"}")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("DEPENDENCY_FAILURE"));
    }

    // ------------------------------------------------------------ GET /kv and /local_read

    @Test
    void getMissingKeyReturns404() throws Exception {
        getKv("nope")
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void getAfterPutReturns200WithAllValueReplyFields() throws Exception {
        putKv("{\"key\":\"k\",\"value\":\"v\"}")
                .andExpect(status().isCreated());
        getKv("k")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("k"))
                .andExpect(jsonPath("$.value").value("v"))
                .andExpect(jsonPath(".version").value(1))
                .andExpect(jsonPath("$.writer_id").value("n1"))
                .andExpect(jsonPath("$.operation_id").isNotEmpty())
                .andExpect(jsonPath("$.node_id").value("n1"));
    }

    @Test
    void getWithEmptyOrMissingKeyReturns400() throws Exception {
        getKv("").andExpect(status().isBadRequest());
        mvc.perform(get("/kv")).andExpect(status().isBadRequest());
    }

    @Test
    void localReadReturnsThisNodesValue() throws Exception {
        putKv("{\"key\":\"k\",\"value\":\"v\"}");
        mvc.perform(get("/local_read").param("key", "k"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.value").value("v"));
    }

    // ------------------------------------------------------------ PUT /internal/replicate

    @Test
    void replicateReturns204AndStoresTheTupleAsIs() throws Exception {
        mvc.perform(put("/internal/replicate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"k\",\"value\":\"v\",\"version\":7,\"writer_id\":\"n3\",\"operation_id\":\"op-x\"}"))
            .andExpect(status().isNoContent());
        getKv("k")
            .andExpect(jsonPath("$.version").value(7))
            .andExpect(jsonPath("$.writer_id").value("n3"));
    }

    @Test
    void replicateDoesNotFanOut() throws Exception {
        mvc.perform(put("/internal/replicate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"k\",\"value\":\"v\",\"version\":1,\"writer_id\":\"n3\",\"operation_id\":\"op-x\"}"))
            .andExpect(status().isNoContent());
        org.junit.jupiter.api.Assertions.assertTrue(cluster.replicateCalls.isEmpty());
    }

    @Test
    void replicateRejectsMissingVersion() throws Exception {
        mvc.perform(put("/internal/replicate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"k\",\"value\":\"v\",\"writer_id\":\"n3\",\"operation_id\":\"op-x\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void healthReportsNodeId() throws Exception {
        mvc.perform(get("/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"))
            .andExpect(jsonPath("$.node_id").value("n1"));
    }
}
