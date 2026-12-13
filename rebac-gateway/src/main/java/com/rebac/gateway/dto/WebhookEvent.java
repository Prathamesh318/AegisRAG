package com.rebac.gateway.dto;

import java.util.List;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.*;

/**
 * DTO for incoming permission change webhook events from external source systems.
 */
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class WebhookEvent {

    /** The source system that triggered this event (e.g., "sharepoint", "confluence"). */
    private String source;

    /** The action: "GRANT", "REVOKE", or "UPDATE". */
    @NotBlank
    private String action;

    /** The resource type (e.g., "document", "folder"). */
    @NotBlank
    private String resourceType;

    /** The resource ID in the source system. */
    @NotBlank
    private String resourceId;

    /** The relation being granted/revoked (e.g., "viewer", "editor", "owner"). */
    @NotBlank
    private String relation;

    /** The subjects affected by this permission change. */
    @NotEmpty
    private List<Subject> subjects;

    /** Optional webhook signature for verification. */
    private String signature;

    /** Optional timestamp from the source system. */
    private String timestamp;

    @Getter @Setter
    @NoArgsConstructor @AllArgsConstructor
    @Builder
    public static class Subject {
        /** Subject type: "user" or "group". */
        @NotBlank
        private String type;

        /** Subject ID (e.g., "alice", "engineering-team"). */
        @NotBlank
        private String id;
    }
}
