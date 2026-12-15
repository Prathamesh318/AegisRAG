package com.rebac.gateway.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.openfga.sdk.api.client.OpenFgaClient;
import dev.openfga.sdk.api.client.model.*;
import dev.openfga.sdk.api.model.*;
import dev.openfga.sdk.errors.ApiException;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Wrapper around the OpenFGA Java SDK, providing a clean interface
 * for all ReBAC operations: store setup, model management, tuple CRUD,
 * and authorization checks.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OpenFgaClientWrapper {

    private final OpenFgaClient openFgaClient;
    private final ObjectMapper objectMapper;

    @Value("${openfga.api-url}")
    private String apiUrl;

    @Value("${openfga.store-id:}")
    private String configuredStoreId;

    @Value("${openfga.authorization-model-id:}")
    private String configuredModelId;

    private String storeId;
    private String authorizationModelId;
    private WebClient httpClient;

    // ═══════════════════════════════════════════════════════════
    // STORE & MODEL SETUP
    // ═══════════════════════════════════════════════════════════

    /**
     * Initialize the OpenFGA store and authorization model on startup.
     * Creates a new store if none exists, and writes the model from
     * openfga-model.json if not already loaded.
     */
    @PostConstruct
    public void initialize() {
        this.httpClient = WebClient.builder().baseUrl(apiUrl).build();
        try {
            ensureStoreExists();
            ensureModelLoaded();
            log.info("OpenFGA initialized — storeId={}, modelId={}", storeId, authorizationModelId);
        } catch (Exception e) {
            log.warn("OpenFGA initialization deferred (service may not be ready): {}", e.getMessage());
        }
    }

    private void ensureStoreExists() throws Exception {
        // Check if store ID is already configured
        if (configuredStoreId != null && !configuredStoreId.isBlank()) {
            this.storeId = configuredStoreId;
            openFgaClient.setStoreId(storeId);
            return;
        }

        // List existing stores
        var stores = openFgaClient.listStores().get();
        var existing = stores.getStores().stream()
                .filter(s -> "rebac-rag".equals(s.getName()))
                .findFirst();

        if (existing.isPresent()) {
            this.storeId = existing.get().getId();
        } else {
            // Create new store
            var request = new CreateStoreRequest().name("rebac-rag");
            var response = openFgaClient.createStore(request).get();
            this.storeId = response.getId();
            log.info("Created OpenFGA store: {}", storeId);
        }

        openFgaClient.setStoreId(storeId);
    }

    private void ensureModelLoaded() throws Exception {
        // Check if model ID is already configured
        if (configuredModelId != null && !configuredModelId.isBlank()) {
            this.authorizationModelId = configuredModelId;
            openFgaClient.setAuthorizationModelId(authorizationModelId);
            return;
        }

        // Check if model is already loaded
        var models = openFgaClient.readAuthorizationModels().get();
        if (!models.getAuthorizationModels().isEmpty()) {
            this.authorizationModelId = models.getAuthorizationModels().get(0).getId();
            openFgaClient.setAuthorizationModelId(authorizationModelId);
            return;
        }

        // Load model from classpath resource
        var resource = new ClassPathResource("openfga-model.json");
        @SuppressWarnings("unchecked")
        Map<String, Object> modelJson = objectMapper.readValue(resource.getInputStream(), Map.class);

        var request = new WriteAuthorizationModelRequest();
        request.setSchemaVersion((String) modelJson.get("schema_version"));

        // Parse type definitions from JSON
        @SuppressWarnings("unchecked")
        var typeDefs = (List<Map<String, Object>>) modelJson.get("type_definitions");
        var typeDefinitions = typeDefs.stream()
                .map(td -> {
                    try {
                        String json = objectMapper.writeValueAsString(td);
                        return objectMapper.readValue(json, TypeDefinition.class);
                    } catch (Exception e) {
                        throw new RuntimeException("Failed to parse type definition", e);
                    }
                })
                .collect(Collectors.toList());
        request.setTypeDefinitions(typeDefinitions);

        var response = openFgaClient.writeAuthorizationModel(request).get();
        this.authorizationModelId = response.getAuthorizationModelId();
        openFgaClient.setAuthorizationModelId(authorizationModelId);
        log.info("Loaded OpenFGA authorization model: {}", authorizationModelId);
    }

    // ═══════════════════════════════════════════════════════════
    // AUTHORIZATION CHECKS
    // ═══════════════════════════════════════════════════════════

    /**
     * Check if a user has a specific relation to an object.
     *
     * @param user     e.g. "user:alice"
     * @param relation e.g. "can_view"
     * @param object   e.g. "document:doc123"
     * @return true if the relation holds
     */
    public boolean check(String user, String relation, String object) {
        try {
            var request = new ClientCheckRequest()
                    .user(user)
                    .relation(relation)
                    ._object(object);
            var response = openFgaClient.check(request).get();
            return Boolean.TRUE.equals(response.getAllowed());
        } catch (Exception e) {
            log.error("OpenFGA check failed: user={}, relation={}, object={}", user, relation, object, e);
            return false;
        }
    }

    /**
     * List all objects of a given type that a user has a specific relation to.
     *
     * @param user       e.g. "user:alice"
     * @param relation   e.g. "can_view"
     * @param objectType e.g. "document"
     * @return list of object IDs (e.g. ["document:doc1", "document:doc2"])
     */
    public List<String> listObjects(String user, String relation, String objectType) {
        try {
            var request = new ClientListObjectsRequest()
                    .user(user)
                    .relation(relation)
                    .type(objectType);
            var response = openFgaClient.listObjects(request).get();
            return response.getObjects();
        } catch (Exception e) {
            log.error("OpenFGA listObjects failed: user={}, relation={}, type={}",
                    user, relation, objectType, e);
            return Collections.emptyList();
        }
    }

    // ═══════════════════════════════════════════════════════════
    // TUPLE MANAGEMENT
    // ═══════════════════════════════════════════════════════════

    /**
     * Write one or more relationship tuples.
     *
     * @param tuples list of tuples to write
     */
    public void writeTuples(List<ClientTupleKey> tuples) {
        if (tuples == null || tuples.isEmpty()) return;
        try {
            var request = new ClientWriteRequest().writes(tuples);
            openFgaClient.write(request).get();
            log.debug("Wrote {} tuples to OpenFGA", tuples.size());
        } catch (Exception e) {
            if (isFgaErrorMatching(e, "already exists")) {
                log.debug("Ignored duplicate tuple write ({} tuple(s))", tuples.size());
                return;
            }
            log.error("OpenFGA writeTuples failed for {} tuples", tuples.size(), e);
            throw new RuntimeException("Failed to write tuples to OpenFGA", e);
        }
    }

    /**
     * Delete one or more relationship tuples.
     *
     * @param tuples list of tuples to delete
     */
    public void deleteTuples(List<ClientTupleKeyWithoutCondition> tuples) {
        if (tuples == null || tuples.isEmpty()) return;
        try {
            var request = new ClientWriteRequest().deletes(tuples);
            openFgaClient.write(request).get();
            log.debug("Deleted {} tuples from OpenFGA", tuples.size());
        } catch (Exception e) {
            if (isFgaErrorMatching(e, "does not exist", "cannot delete a tuple which does not exist")) {
                log.debug("Ignored missing tuple delete ({} tuple(s))", tuples.size());
                return;
            }
            log.error("OpenFGA deleteTuples failed for {} tuples", tuples.size(), e);
            throw new RuntimeException("Failed to delete tuples from OpenFGA", e);
        }
    }

    private boolean isFgaErrorMatching(Throwable root, String... patterns) {
        Throwable cur = root;
        while (cur != null) {
            String msg = cur.getMessage() != null ? cur.getMessage().toLowerCase() : "";
            String body = (cur instanceof ApiException apiEx && apiEx.getResponseData() != null)
                    ? apiEx.getResponseData().toLowerCase()
                    : "";
            for (String pattern : patterns) {
                if (msg.contains(pattern) || body.contains(pattern)) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    /**
     * Call OpenFGA's Expand API to inspect how a relation is derived for an object.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> expand(String relation, String object) {
        if (storeId == null || storeId.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            Map<String, Object> body = Map.of(
                    "tuple_key", Map.of("relation", relation, "object", object)
            );
            Map<String, Object> response = httpClient.post()
                    .uri("/stores/{storeId}/expand", storeId)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(Map.class)
                    .block();
            if (response != null && response.get("tree") instanceof Map<?, ?> tree) {
                return (Map<String, Object>) tree;
            }
            return Collections.emptyMap();
        } catch (Exception e) {
            log.error("OpenFGA expand failed: relation={}, object={}: {}", relation, object, e.getMessage());
            return Collections.emptyMap();
        }
    }

    /**
     * Read all relationship tuples targeting a given OpenFGA object (e.g. "document:doc1" or "group:finance").
     */
    @SuppressWarnings("unchecked")
    public List<OpenFgaTuple> readTuplesForObject(String object) {
        if (storeId == null || storeId.isBlank()) {
            return Collections.emptyList();
        }
        try {
            List<OpenFgaTuple> result = new ArrayList<>();
            String continuationToken = "";

            do {
                Map<String, Object> body = continuationToken.isBlank()
                        ? Map.of("tuple_key", Map.of("object", object))
                        : Map.of("tuple_key", Map.of("object", object), "continuation_token", continuationToken);

                Map<String, Object> response = httpClient.post()
                        .uri("/stores/{storeId}/read", storeId)
                        .bodyValue(body)
                        .retrieve()
                        .bodyToMono(Map.class)
                        .block();

                if (response == null) break;
                Object tuplesObj = response.get("tuples");
                if (tuplesObj instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> entry) {
                            Map<?, ?> key = (Map<?, ?>) entry.get("key");
                            if (key != null) {
                                result.add(new OpenFgaTuple(
                                        String.valueOf(key.get("user")),
                                        String.valueOf(key.get("relation")),
                                        String.valueOf(key.get("object")),
                                        entry.get("timestamp") != null ? String.valueOf(entry.get("timestamp")) : ""
                                ));
                            }
                        }
                    }
                }
                Object tokenObj = response.get("continuation_token");
                continuationToken = tokenObj != null ? String.valueOf(tokenObj) : "";
            } while (!continuationToken.isBlank());

            return result;
        } catch (Exception e) {
            log.error("OpenFGA readTuplesForObject failed for object={}: {}", object, e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * Delete every relationship tuple referencing the given OpenFGA object.
     */
    public int deleteAllTuplesForObject(String object) {
        List<OpenFgaTuple> existing = readTuplesForObject(object);
        if (existing.isEmpty()) {
            return 0;
        }
        List<ClientTupleKeyWithoutCondition> deletes = existing.stream()
                .map(t -> new ClientTupleKeyWithoutCondition()
                        .user(t.user())
                        .relation(t.relation())
                        ._object(t.object()))
                .toList();
        deleteTuples(deletes);
        return deletes.size();
    }

    public record OpenFgaTuple(String user, String relation, String object, String timestamp) {}

    /**
     * Write a single relationship tuple.
     */
    public void writeTuple(String user, String relation, String object) {
        var tuple = new ClientTupleKey()
                .user(user)
                .relation(relation)
                ._object(object);
        writeTuples(List.of(tuple));
    }

    /**
     * Delete a single relationship tuple.
     */
    public void deleteTuple(String user, String relation, String object) {
        var tuple = new ClientTupleKeyWithoutCondition()
                .user(user)
                .relation(relation)
                ._object(object);
        deleteTuples(List.of(tuple));
    }

    // ═══════════════════════════════════════════════════════════
    // ACCESSORS
    // ═══════════════════════════════════════════════════════════

    public String getStoreId() {
        return storeId;
    }

    public String getAuthorizationModelId() {
        return authorizationModelId;
    }

    public boolean isInitialized() {
        return storeId != null && authorizationModelId != null;
    }
}
