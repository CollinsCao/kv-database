package com.cs6650.lf;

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

/** LF HTTP API implementation. */
@RestController
public class ScaffoldController {
    private final LeaderFollowerService service;
    private final LfConfiguration configuration;

    public ScaffoldController(LeaderFollowerService service, LfConfiguration configuration) {
        this.service = service;
        this.configuration = configuration;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP", "implementation", "leader-follower", "database", "leader-follower");
    }

    @PutMapping("/kv")
    public ResponseEntity<?> put(@RequestBody WriteRequest request) {
        if (request.key() == null || request.key().isEmpty()) throw new LfExceptions.InvalidRequestException("key must be nonempty");
        VersionedValue value = service.write(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
            "key", value.key(),
            "version", value.version(),
            "writer_id", value.writer_id(),
            "operation_id", value.operation_id(),
            "node_id", configuration.getNodeId()));
    }

    @GetMapping("/kv")
    public ResponseEntity<?> read(@RequestParam(required = false) String key) {
        validateKey(key);
        Optional<VersionedValue> value = service.read(key);
        if (value.isEmpty()) throw new LfExceptions.MissingKeyException();
        return ResponseEntity.ok(valueReply(value.get()));
    }

    @GetMapping("/local_read")
    public ResponseEntity<?> localRead(@RequestParam(required = false) String key) {
        validateKey(key);
        Optional<VersionedValue> value = service.localRead(key);
        if (value.isEmpty()) throw new LfExceptions.MissingKeyException();
        return ResponseEntity.ok(valueReply(value.get()));
    }

    @PutMapping("/internal/replicate")
    public ResponseEntity<?> replicate(@RequestBody VersionedValue value) {
        service.applyReplica(value);
        return ResponseEntity.noContent().build();
    }

    private Map<String, Object> valueReply(VersionedValue value) {
        return Map.of(
            "key", value.key(),
            "value", value.value(),
            "version", value.version(),
            "writer_id", value.writer_id(),
            "operation_id", value.operation_id(),
            "node_id", configuration.getNodeId());
    }

    private static void validateKey(String key) {
        if (key == null || key.isEmpty()) throw new LfExceptions.InvalidRequestException("key must be nonempty");
    }

    @ExceptionHandler(LfExceptions.NotLeaderException.class)
    public ResponseEntity<Map<String, String>> notLeader(LfExceptions.NotLeaderException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(error("NOT_LEADER", e.getMessage()));
    }

    @ExceptionHandler(LfExceptions.DependencyException.class)
    public ResponseEntity<Map<String, String>> dependency(LfExceptions.DependencyException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(error("DEPENDENCY_FAILURE", e.getMessage()));
    }

    @ExceptionHandler(LfExceptions.InvalidRequestException.class)
    public ResponseEntity<Map<String, String>> invalid(LfExceptions.InvalidRequestException e) {
        return ResponseEntity.badRequest().body(error("INVALID_REQUEST", e.getMessage()));
    }

    @ExceptionHandler(LfExceptions.MissingKeyException.class)
    public ResponseEntity<Map<String, String>> missing(LfExceptions.MissingKeyException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(error("NOT_FOUND", "Key not found"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(error("INVALID_REQUEST", "Malformed or invalid JSON request"));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Map<String, String>> missingParameter(MissingServletRequestParameterException e) {
        return ResponseEntity.badRequest().body(error("INVALID_REQUEST", "Missing required parameter: key"));
    }

    private static Map<String, String> error(String code, String message) {
        return Map.of("error", code, "message", message);
    }
}
