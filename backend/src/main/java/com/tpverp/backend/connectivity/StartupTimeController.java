package com.tpverp.backend.connectivity;

import java.time.Clock;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public clock reference for the desktop check before login; no session or business data. */
@RestController
public class StartupTimeController {
    private final Clock clock;

    public StartupTimeController(Clock clock) {
        this.clock = clock;
    }

    @GetMapping("/api/v1/startup/time")
    public ResponseEntity<ServerTime> time() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ServerTime(clock.millis()));
    }

    public record ServerTime(long serverEpochMillis) { }
}
