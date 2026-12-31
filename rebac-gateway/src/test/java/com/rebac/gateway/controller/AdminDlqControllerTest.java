package com.rebac.gateway.controller;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rebac.gateway.client.OpenFgaClientWrapper;
import com.rebac.gateway.client.RagEngineClient;
import com.rebac.gateway.config.RabbitConfig;
import com.rebac.gateway.model.Document;
import com.rebac.gateway.repository.AuditEventRepository;
import com.rebac.gateway.repository.DocumentPermissionRepository;
import com.rebac.gateway.repository.DocumentRepository;
import com.rebac.gateway.repository.GroupRepository;
import com.rebac.gateway.repository.QueryTraceRepository;
import com.rebac.gateway.repository.UserRepository;
import com.rebac.gateway.service.AuditService;
import com.rebac.gateway.service.MinioStorageService;
import com.rebac.gateway.service.TupleManagerService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AdminController DLQ Tests")
class AdminDlqControllerTest {

    @Mock private DocumentRepository documentRepository;
    @Mock private DocumentPermissionRepository documentPermissionRepository;
    @Mock private AuditEventRepository auditEventRepository;
    @Mock private GroupRepository groupRepository;
    @Mock private UserRepository userRepository;
    @Mock private QueryTraceRepository queryTraceRepository;
    @Mock private OpenFgaClientWrapper openFgaClient;
    @Mock private RabbitTemplate rabbitTemplate;
    @Mock private AmqpAdmin amqpAdmin;
    @Mock private AuditService auditService;
    @Mock private RagEngineClient ragEngineClient;
    @Mock private TupleManagerService tupleManagerService;
    @Mock private MinioStorageService minioStorageService;

    private AdminController controller;
    private Jwt adminJwt;

    @BeforeEach
    void setUp() {
        controller = new AdminController(
                documentRepository,
                documentPermissionRepository,
                auditEventRepository,
                groupRepository,
                userRepository,
                queryTraceRepository,
                openFgaClient,
                rabbitTemplate,
                amqpAdmin,
                auditService,
                ragEngineClient,
                tupleManagerService,
                minioStorageService,
                new ObjectMapper()
        );
        adminJwt = Jwt.withTokenValue("tok")
                .header("alg", "none")
                .claim("sub", "alice")
                .build();
    }

    @Test
    @DisplayName("listFailedIngestions returns ERROR documents and DLQ depth")
    void shouldListFailedDocumentsAndDlqCount() {
        Document failed = Document.builder()
                .documentId("doc-err-1")
                .title("Broken File")
                .filePath("minio://rag-documents/doc-err-1/broken.pdf")
                .mimeType("application/pdf")
                .ingestionStatus(Document.IngestionStatus.ERROR)
                .lastError("ValueError: empty text")
                .retryCount(3)
                .createdAt(Instant.now())
                .build();

        when(documentRepository.findByIngestionStatus(Document.IngestionStatus.ERROR))
                .thenReturn(List.of(failed));
        when(amqpAdmin.getQueueInfo(RabbitConfig.INGESTION_DLQ))
                .thenReturn(new QueueInformation(RabbitConfig.INGESTION_DLQ, 2, 0));

        var resp = controller.listFailedIngestions();
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).containsEntry("dlqMessageCount", 2);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> docs = (List<Map<String, Object>>) resp.getBody().get("failedDocuments");
        assertThat(docs).hasSize(1);
        assertThat(docs.get(0)).containsEntry("lastError", "ValueError: empty text");
    }

    @Test
    @DisplayName("retryFailedDocument resets status, drains matching DLQ message, and republishes")
    void shouldRetryFailedDocumentFromDlq() {
        Document failed = Document.builder()
                .documentId("doc-err-2")
                .title("Retry Me")
                .filePath("minio://rag-documents/doc-err-2/retry.txt")
                .ingestionStatus(Document.IngestionStatus.ERROR)
                .lastError("Transient failure")
                .retryCount(3)
                .build();

        when(documentRepository.findById("doc-err-2")).thenReturn(Optional.of(failed));
        when(rabbitTemplate.receiveAndConvert(RabbitConfig.INGESTION_DLQ))
                .thenReturn(Map.of("document_id", "doc-err-2", "title", "Retry Me"))
                .thenReturn(null);

        var resp = controller.retryFailedDocument(adminJwt, "doc-err-2", null);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(resp.getBody()).containsEntry("replayedFromDlq", true);
        assertThat(failed.getIngestionStatus()).isEqualTo(Document.IngestionStatus.PENDING);
        assertThat(failed.getLastError()).isNull();
        assertThat(failed.getRetryCount()).isEqualTo(0);

        verify(rabbitTemplate).convertAndSend(
                eq(RabbitConfig.INGESTION_EXCHANGE),
                eq(RabbitConfig.INGESTION_ROUTING_KEY),
                any(Map.class),
                any(MessagePostProcessor.class)
        );
    }

    @Test
    @DisplayName("replayAllDlq drains all DLQ entries and resets matching documents")
    void shouldReplayAllDlqMessages() {
        when(rabbitTemplate.receiveAndConvert(RabbitConfig.INGESTION_DLQ))
                .thenReturn(Map.of("document_id", "doc-a"))
                .thenReturn(Map.of("document_id", "doc-b"))
                .thenReturn(null);
        when(documentRepository.findById(anyString())).thenReturn(Optional.empty());
        when(amqpAdmin.getQueueInfo(RabbitConfig.INGESTION_DLQ))
                .thenReturn(new QueueInformation(RabbitConfig.INGESTION_DLQ, 0, 0));

        var resp = controller.replayAllDlq(adminJwt);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).containsEntry("replayedCount", 2);
        assertThat(resp.getBody()).containsEntry("remainingDlqCount", 0);
    }
}
