package com.rebac.gateway.dto;

import java.time.Instant;
import lombok.*;

/**
 * DTO for session responses.
 */
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class SessionDTO {
    private String sessionId;
    private String userId;
    private Instant startedAt;
    private Instant endedAt;
    private String status;
}
