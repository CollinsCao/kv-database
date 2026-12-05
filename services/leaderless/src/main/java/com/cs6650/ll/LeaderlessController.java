package com.cs6650.ll;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.cs6650.kv.VersionedValue;
import com.cs6650.kv.WriteRequest;

/**
 * HTTP layer only: parse, call {@link LeaderlessService}, translate results to status codes.
 * All replication logic lives in the service so it can be unit tested without HTTP.
 */
@RestController
public class LeaderlessController {
    private final LeaderlessService service;
    private final LlConfiguration config;

    public LeaderlessController(LeaderlessService service, LlConfiguration config) {
        this.service = service;
        this.config = config;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP", "implementation", "leaderless", "database", "leaderless",
            "node_id", config.nodeId());
    }

    /** Public write: this node becomes the Write Coordinator. */
    @PutMapping("/kv")
    public ResponseEntity<Map<String, Object>> write(@RequestBody WriteRequest request) {
        VersionedValue written = service.write(request);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("key", written.key());
        body.put("version", written.version());
        body.put("writer_id", written.writer_id());
        body.put("operation_id", written.operation_id());
        body.put("node_id", config.nodeId());
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    /** Public read: R=1, so this is local-only. */
    @GetMapping("/kv")
    public ResponseEntity<Map<String, Object>> read(@RequestParam String key) {
        return valueResponse(key, service.read(requireKey(key)));
    }

    /** Test hook from the PDF: this node's own value, never forwarded. */
    @GetMapping("/local_read")
    public ResponseEntity<Map<String, Object>> localRead(@RequestParam String key) {
        return valueResponse(key, service.localRead(requireKey(key)));
    }

    /** Peer-to-peer only. Must never trigger another round of replication. */
    @PutMapping("/internal/replicate")
    public ResponseEntity<Void> replicate(@RequestBody VersionedValue value) {
        service.applyReplica(value);
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<Map<String, Object>> valueResponse(String key, Optional<VersionedValue> found) {
        if (found.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(error("NOT_FOUND", "key not found: " + key));
        }
        VersionedValue v = found.get();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("key", v.key());
        body.put("value", v.value());
        body.put("version", v.version());
        body.put("writer_id", v.writer_id());
        body.put("operation_id", v.operation_id());
        body.put("node_id", config.nodeId());
        return ResponseEntity.ok(body);
    }

    private static String requireKey(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("key must be nonempty");
        return key;
    }

    @ExceptionHandler(LlExceptions.DependencyException.class)
    public ResponseEntity<Map<String, Object>> dependency(LlExceptions.DependencyException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(error("DEPENDENCY_FAILURE", e.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class,
        MissingServletRequestParameterException.class})
    public ResponseEntity<Map<String, Object>> invalid(Exception e) {
        String message = e instanceof HttpMessageNotReadableException ? "malformed or invalid JSON body" : e.getMessage();
        return ResponseEntity.badRequest().body(error("INVALID_REQUEST", message));
    }

    private static Map<String, Object> error(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        body.put("message", message);
        return body;
    }
}
