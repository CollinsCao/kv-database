package com.cs6650.lf;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
/** Replace with the real protocol endpoints described in docs/agreements.md. */
@RestController
public class ScaffoldController {
    @GetMapping("/health") public Map<String,String> health() {
        return Map.of("status", "UP", "implementation", "scaffold", "database", "leader-follower");
    }
    @RequestMapping(value={"/kv", "/local_read", "/internal/replicate"}, method={RequestMethod.GET, RequestMethod.PUT})
    public ResponseEntity<Map<String,String>> pending() {
        return ResponseEntity.status(501).body(Map.of("error", "NOT_IMPLEMENTED", "message", "Implement this database using docs/agreements.md"));
    }
}
