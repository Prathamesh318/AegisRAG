package com.rebac.gateway.dto;

import java.util.List;
import lombok.*;

/**
 * DTO for document permission responses.
 */
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class PermissionDTO {

    private String documentId;
    private String documentTitle;
    private List<PermissionEntry> permissions;

    @Getter @Setter
    @NoArgsConstructor @AllArgsConstructor
    @Builder
    public static class PermissionEntry {
        private String subjectType;
        private String subjectId;
        private String relation;
        private String source;
        private String syncedAt;
    }
}
