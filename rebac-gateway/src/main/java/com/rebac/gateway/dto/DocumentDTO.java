package com.rebac.gateway.dto;

import lombok.*;

/**
 * DTO for document responses.
 */
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class DocumentDTO {

    private String documentId;
    private String title;
    private String mimeType;
    private String filePath;
    private String sourceId;
    private String ingestionStatus;
    private Integer chunkCount;
    private String ingestedAt;
    private String createdAt;
}
