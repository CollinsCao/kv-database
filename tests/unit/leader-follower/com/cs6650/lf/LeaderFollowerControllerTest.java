package com.cs6650.lf;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.cs6650.kv.ProtocolJson;

class LeaderFollowerControllerTest {
    private MockMvc mvc;
    private LeaderFollowerService service;

    @BeforeEach
    void setUp() {
        LfConfiguration c = new LfConfiguration();
        c.setNodeId("n1"); c.setRole("leader"); c.setNodeCount(5);
        c.setLeaderUrl("http://lf1:8080");
        c.setFollowerUrls(List.of("http://lf2:8080","http://lf3:8080","http://lf4:8080","http://lf5:8080"));
        c.setWriteQuorumSize(5); c.setReadQuorumSize(1); c.validate();
        service = mock(LeaderFollowerService.class);
        ScaffoldController controller = new ScaffoldController(service, c);
        mvc = MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice()
            .setMessageConverters(new MappingJackson2HttpMessageConverter(ProtocolJson.mapper()))
            .build();
    }

    @Test
    void unknownFieldIsRejected() throws Exception {
        mvc.perform(put("/kv").contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"k\",\"value\":\"v\",\"extra\":1}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void missingValueIsRejected() throws Exception {
        mvc.perform(put("/kv").contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"k\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void malformedJsonIsRejected() throws Exception {
        mvc.perform(put("/kv").contentType(MediaType.APPLICATION_JSON).content("{"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void emptyValueIsAcceptedByServiceBoundary() throws Exception {
        com.cs6650.kv.VersionedValue value =
            new com.cs6650.kv.VersionedValue("k", "", 1, "n1", "op-1");
        when(service.write(any(com.cs6650.kv.WriteRequest.class))).thenReturn(value);
        mvc.perform(put("/kv").contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"k\",\"value\":\"\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.version").value(1))
            .andExpect(jsonPath("$.node_id").value("n1"));
    }

    @Test
    void missingKeyParameterIsBadRequest() throws Exception {
        mvc.perform(get("/kv")).andExpect(status().isBadRequest());
    }

    @Test
    void healthIsLive() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk());
    }

    @Test
    void followerWriteReturnsNotLeader() throws Exception {
        when(service.write(any(com.cs6650.kv.WriteRequest.class)))
            .thenThrow(new LfExceptions.NotLeaderException());
        mvc.perform(put("/kv").contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"k\",\"value\":\"v\"}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value("NOT_LEADER"));
    }

    @Test
    void trailingTokenIsRejected() throws Exception {
        mvc.perform(put("/kv").contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"k\",\"value\":\"v\"} {}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void coercedNonStringValueIsRejected() throws Exception {
        mvc.perform(put("/kv").contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"k\",\"value\":123}"))
            .andExpect(status().isBadRequest());
    }
}
