# ReBAC-Secured Enterprise RAG System — Detailed Design Document

> **Version:** 1.0  
> **Date:** September 2026  
> **Status:** Design Phase

---

## Table of Contents

1. [Executive Summary](#1-executive-summary)
2. [Problem Statement & Motivation](#2-problem-statement--motivation)
3. [Design Principles](#3-design-principles)
4. [System Architecture Overview](#4-system-architecture-overview)
5. [Core Entities & Data Model](#5-core-entities--data-model)
6. [Component Deep Dive](#6-component-deep-dive)
7. [Flow Diagrams](#7-flow-diagrams)
8. [ReBAC Authorization Model](#8-rebac-authorization-model)
9. [Data Pipelines](#9-data-pipelines)
10. [Security Architecture](#10-security-architecture)
11. [Observability & Evaluation](#11-observability--evaluation)
12. [Technology Stack](#12-technology-stack)
13. [Deployment Architecture](#13-deployment-architecture)
14. [Appendix](#14-appendix)

---

## 1. Executive Summary

This document describes the architecture of a **production-grade Enterprise RAG (Retrieval-Augmented Generation) system** that enforces **Relationship-Based Access Control (ReBAC)** at every stage of document retrieval and generation. Unlike traditional RAG systems that bolt on simple role-based filters, this system treats authorization as a **first-class, graph-traversable concern** — inspired by Google's Zanzibar — ensuring that an LLM **never sees a single token** the requesting user is not authorized to access.

The system combines:
- **Hybrid Retrieval** (vector semantic search + BM25 lexical search + optional Knowledge Graph traversal)
- **Pre-Retrieval Authorization Filtering** via a dedicated ReBAC engine (OpenFGA / SpiceDB)
- **Agentic Orchestration** for multi-step query planning, decomposition, and tool use
- **Enterprise Guardrails** for input sanitization, output validation, PII filtering, and policy compliance
- **Continuous Evaluation** using RAGAS metrics with full observability

---

## 2. Problem Statement & Motivation

### 2.1 The Gap in Traditional RAG

Most RAG architectures treat access control as an afterthought — appending `allowed_roles[]` metadata arrays to document chunks. This fails in enterprise environments because:

| Problem | Impact |
|:---|:---|
| **Static role lists** cannot express hierarchical or cascading permissions | A user added to a team must trigger re-indexing of millions of chunks |
| **Post-retrieval filtering** leaks data into the LLM context window before filtering | Sensitive information may influence generation even if later filtered from output |
| **No relationship awareness** | Cannot express "Alice can see docs owned by teams she belongs to, except private ones" |
| **Permission staleness** | Source system permission changes (SharePoint, Confluence) are not propagated in real time |

### 2.2 Why ReBAC?

ReBAC (Relationship-Based Access Control), modeled after Google's Zanzibar, resolves these issues by:

- Representing permissions as a **directed graph** of relationships (`user:alice#member@team:engineering`)
- Supporting **hierarchical inheritance** (folder → sub-folder → document)
- Enabling **real-time permission evaluation** without re-indexing document metadata
- Allowing **complex policies** via computed relations (e.g., `can_view = owner OR editor OR (viewer AND NOT blocked)`)

---

## 3. Design Principles

| # | Principle | Rationale |
|:--|:---|:---|
| 1 | **Authorize Before Retrieve** | The LLM must never receive unauthorized context — filter *before* vector search |
| 2 | **Externalized Authorization** | Authorization logic lives in a dedicated ReBAC engine, not in application code |
| 3 | **Modular Architecture** | Every component (embedder, retriever, re-ranker, LLM) is independently swappable |
| 4 | **Hybrid Retrieval** | Combine vector, lexical, and graph-based retrieval for maximum recall and precision |
| 5 | **Zero Trust Data Pipeline** | Every document ingested carries provenance metadata; permissions are synced from source |
| 6 | **Observable by Default** | Every query, retrieval, authorization decision, and generation is traced and metered |
| 7 | **Defense in Depth** | Input guardrails + pre-retrieval auth + output guardrails + audit logging |

---

## 4. System Architecture Overview

### 4.1 High-Level Architecture Diagram

```mermaid
graph TB
    subgraph "Client Layer"
        U["👤 Enterprise User"]
        UI["Web App / Chat UI / API Client"]
    end

    subgraph "API Gateway & Auth"
        AG["API Gateway<br/>(Kong / Envoy)"]
        IdP["Identity Provider<br/>(Okta / Azure AD / Keycloak)"]
    end

    subgraph "Orchestration Layer"
        ORC["Agentic Orchestrator<br/>(LangGraph / Semantic Kernel)"]
        QP["Query Planner"]
        QR["Query Rewriter / Decomposer"]
        IG["Input Guardrails<br/>(PII Filter, Prompt Injection Detector)"]
        OG["Output Guardrails<br/>(Faithfulness Check, Policy Compliance)"]
    end

    subgraph "Authorization Layer"
        REBAC["ReBAC Engine<br/>(OpenFGA / SpiceDB)"]
        CACHE["Auth Decision Cache<br/>(Redis)"]
        SYNC["Permission Sync Service"]
    end

    subgraph "Retrieval Layer"
        HR["Hybrid Retriever"]
        VS["Vector Store<br/>(Milvus / Pinecone / pgvector)"]
        LS["Lexical Index<br/>(Elasticsearch / OpenSearch)"]
        KG["Knowledge Graph<br/>(Neo4j / Memgraph)"]
        RR["Cross-Encoder Re-Ranker"]
    end

    subgraph "Generation Layer"
        LLM["LLM Gateway<br/>(GPT-4 / Claude / Gemini / Llama)"]
        CTX["Context Assembler"]
        CIT["Citation Generator"]
    end

    subgraph "Data Ingestion Pipeline"
        DS["Data Sources<br/>(SharePoint, Confluence,<br/>S3, Google Drive, DBs)"]
        EXT["Document Extractor<br/>(Unstructured.io / Docling)"]
        CHK["Chunking Engine<br/>(Recursive / Semantic)"]
        EMB["Embedding Service<br/>(OpenAI / Cohere / BGE)"]
        META["Metadata Enricher"]
    end

    subgraph "Observability & Evaluation"
        OBS["Tracing & Metrics<br/>(OpenTelemetry / Prometheus)"]
        EVAL["Evaluation Engine<br/>(RAGAS / Custom)"]
        AUDIT["Audit Log Store<br/>(Immutable Append-Only)"]
        DASH["Monitoring Dashboard<br/>(Grafana)"]
    end

    U --> UI --> AG
    AG --> IdP
    AG --> ORC
    IdP -.->|JWT + Claims| AG
    ORC --> IG
    IG --> QP
    QP --> QR
    QR --> REBAC
    REBAC --> CACHE
    REBAC <-->|Sync Tuples| SYNC
    SYNC <-->|Webhooks / Polling| DS
    QR -->|Authorized IDs| HR
    HR --> VS
    HR --> LS
    HR --> KG
    HR --> RR
    RR --> CTX
    CTX --> LLM
    LLM --> OG
    OG --> CIT
    CIT --> UI

    DS --> EXT --> CHK --> EMB --> VS
    CHK --> META --> LS
    CHK --> META --> KG
    META -->|Register Resource| REBAC

    ORC -.-> OBS
    HR -.-> OBS
    REBAC -.-> AUDIT
    LLM -.-> OBS
    OBS --> EVAL
    OBS --> DASH
```

---

## 5. Core Entities & Data Model

### 5.1 Entity Relationship Diagram

```mermaid
erDiagram
    USER ||--o{ USER_GROUP_MEMBERSHIP : "belongs to"
    USER {
        string user_id PK
        string email
        string display_name
        string idp_subject
        string department
        datetime created_at
        datetime last_login
    }

    GROUP ||--o{ USER_GROUP_MEMBERSHIP : "has members"
    GROUP ||--o{ GROUP_HIERARCHY : "parent of"
    GROUP {
        string group_id PK
        string name
        string type "team | department | project"
        string description
        datetime created_at
    }

    USER_GROUP_MEMBERSHIP {
        string user_id FK
        string group_id FK
        string role "member | admin | owner"
        datetime granted_at
        datetime expires_at
    }

    GROUP_HIERARCHY {
        string parent_group_id FK
        string child_group_id FK
        string relation_type "contains | manages"
    }

    DATASOURCE ||--o{ DOCUMENT : "contains"
    DATASOURCE {
        string source_id PK
        string name
        string type "sharepoint | confluence | s3 | gdrive | database"
        string connection_config
        string sync_schedule
        datetime last_synced
        string status "active | paused | error"
    }

    DOCUMENT ||--o{ CHUNK : "split into"
    DOCUMENT ||--o{ DOCUMENT_PERMISSION : "governed by"
    DOCUMENT {
        string document_id PK
        string source_id FK
        string source_document_id
        string title
        string mime_type
        string file_path
        int version
        string content_hash
        datetime source_created_at
        datetime source_modified_at
        datetime ingested_at
        string ingestion_status "pending | processing | indexed | error"
    }

    CHUNK ||--o{ EMBEDDING : "encoded as"
    CHUNK {
        string chunk_id PK
        string document_id FK
        int chunk_index
        string content
        int token_count
        string chunk_strategy "recursive | semantic | sliding_window"
        json metadata
    }

    EMBEDDING {
        string embedding_id PK
        string chunk_id FK
        string model_name
        int dimensions
        vector embedding_vector
        datetime created_at
    }

    DOCUMENT_PERMISSION {
        string permission_id PK
        string document_id FK
        string subject_type "user | group | service_account"
        string subject_id
        string relation "owner | editor | viewer | commenter"
        string source "synced | manual | inherited"
        datetime synced_at
    }

    RELATIONSHIP_TUPLE {
        string tuple_id PK
        string object_type "document | folder | project | datasource"
        string object_id
        string relation "owner | editor | viewer | parent | member"
        string subject_type "user | group | document | folder"
        string subject_id
        string subject_relation "optional - for userset relations"
        datetime created_at
        string source "sync | manual | computed"
    }

    QUERY_SESSION ||--o{ QUERY_TRACE : "contains"
    QUERY_SESSION {
        string session_id PK
        string user_id FK
        datetime started_at
        datetime ended_at
        string status "active | completed | error"
    }

    QUERY_TRACE {
        string trace_id PK
        string session_id FK
        string original_query
        string rewritten_query
        json authorized_doc_ids
        json retrieved_chunk_ids
        json reranked_chunk_ids
        string llm_response
        json citations
        float latency_ms
        json eval_scores
        datetime created_at
    }

    AUDIT_EVENT {
        string event_id PK
        string event_type "auth_check | query | retrieval | generation | admin_action"
        string actor_id
        string actor_type "user | service | system"
        string resource_type
        string resource_id
        string action
        string decision "allow | deny"
        string reason
        json context
        datetime timestamp
    }

    KNOWLEDGE_ENTITY ||--o{ KNOWLEDGE_RELATION : "connected by"
    KNOWLEDGE_ENTITY {
        string entity_id PK
        string entity_type "person | project | concept | policy | product"
        string name
        json properties
        string source_chunk_id FK
    }

    KNOWLEDGE_RELATION {
        string relation_id PK
        string source_entity_id FK
        string target_entity_id FK
        string relation_type "works_on | reports_to | related_to | depends_on"
        float confidence
        string source_chunk_id FK
    }
```

---

## 6. Component Deep Dive

### 6.1 API Gateway & Identity Resolution

| Aspect | Detail |
|:---|:---|
| **Component** | Kong / Envoy API Gateway + OAuth2/OIDC |
| **Responsibility** | Rate limiting, TLS termination, JWT validation, request routing |
| **Identity Provider** | Okta / Azure AD / Keycloak — provides JWT with user claims (sub, email, groups, roles) |
| **Output** | Authenticated request with resolved `user_id`, group memberships, and session context |

### 6.2 Agentic Orchestrator

The orchestration layer is the "brain" of the system, responsible for multi-step query planning.

| Sub-Component | Responsibility |
|:---|:---|
| **Query Planner** | Analyzes query complexity, decides retrieval strategy (single-hop vs. multi-hop, vector-only vs. hybrid) |
| **Query Rewriter** | Reformulates user queries for better retrieval (HyDE, query decomposition, expansion) |
| **Tool Router** | Routes sub-queries to appropriate tools (vector search, graph traversal, API calls, calculators) |
| **State Manager** | Manages conversation context across multi-turn interactions |
| **Input Guardrails** | PII detection/redaction, prompt injection detection, topic boundary enforcement |
| **Output Guardrails** | Faithfulness verification, hallucination detection, policy compliance, PII leak prevention |

### 6.3 ReBAC Authorization Engine

The authorization engine is the **Policy Decision Point (PDP)** — a standalone service that answers one question: *"Can this subject perform this action on this resource?"*

| Aspect | Detail |
|:---|:---|
| **Engine** | OpenFGA or SpiceDB (both implement Google Zanzibar model) |
| **Schema** | Defines object types, relations, and computed permissions (see §8) |
| **Tuples** | Stored relationship facts: `document:doc123#viewer@user:alice` |
| **Check API** | `Check(user:alice, viewer, document:doc123)` → `allowed` / `denied` |
| **ListObjects API** | `ListObjects(user:alice, viewer, document)` → `[doc123, doc456, ...]` |
| **Expand API** | Traces the relationship graph to explain *why* access was granted |
| **Auth Decision Cache** | Redis-backed, short-TTL cache for frequently checked permission sets |
| **Permission Sync** | Webhook-driven sync from source systems (SharePoint, Confluence, etc.) |

### 6.4 Hybrid Retriever

| Sub-Component | Responsibility |
|:---|:---|
| **Vector Search** | Semantic similarity search over embeddings, pre-filtered by authorized document IDs |
| **Lexical Search (BM25)** | Keyword/term-based search via Elasticsearch, essential for proper nouns, codes, and abbreviations |
| **Knowledge Graph Traversal** | Multi-hop entity-relationship queries for complex reasoning (e.g., "Find all policies related to projects Alice manages") |
| **Result Merger** | Reciprocal Rank Fusion (RRF) to merge results from vector + lexical + graph |
| **Cross-Encoder Re-Ranker** | Fine-grained relevance scoring of top-K candidates using a cross-encoder model |

### 6.5 Generation Layer

| Sub-Component | Responsibility |
|:---|:---|
| **Context Assembler** | Constructs the final prompt: system instructions + re-ranked chunks + user query |
| **LLM Gateway** | Routes to the appropriate LLM (GPT-4, Claude, Gemini, Llama 3) with fallback |
| **Citation Generator** | Maps generated claims back to source chunks, producing inline citations |
| **Response Formatter** | Structures the final response with answer + citations + confidence signals |

### 6.6 Data Ingestion Pipeline

| Stage | Responsibility |
|:---|:---|
| **Connector Framework** | Pluggable connectors for each data source (SharePoint, Confluence, S3, Google Drive, databases) |
| **Document Extractor** | Extracts text, tables, images from PDFs, DOCX, HTML, Markdown (via Unstructured.io / Docling) |
| **Chunking Engine** | Recursive / semantic chunking with overlap, preserving document structure |
| **Metadata Enricher** | Attaches source metadata (author, dates, path, source_id) and extracts entities for KG |
| **Embedding Service** | Generates vector embeddings; supports model versioning and re-embedding |
| **Permission Extractor** | Reads ACLs from source system and writes corresponding tuples to the ReBAC engine |
| **Index Writer** | Writes embeddings + metadata to Vector Store and Lexical Index atomically |

### 6.7 Observability & Evaluation

| Sub-Component | Responsibility |
|:---|:---|
| **Distributed Tracing** | OpenTelemetry traces across all components; every query gets a trace ID |
| **Metrics Collection** | Prometheus metrics: latency, throughput, token usage, cache hit rates, auth decisions |
| **Audit Logging** | Immutable append-only log of all auth decisions, queries, and admin actions |
| **Evaluation Engine** | Automated RAGAS scoring: faithfulness, answer relevance, context precision, context recall |
| **Alerting & Dashboards** | Grafana dashboards with alerts for anomalies, latency spikes, and auth failures |

---

## 7. Flow Diagrams

### 7.1 End-to-End Query Flow (Primary)

```mermaid
sequenceDiagram
    actor User
    participant UI as Web App / Chat UI
    participant GW as API Gateway
    participant IdP as Identity Provider
    participant ORC as Orchestrator
    participant IG as Input Guardrails
    participant QP as Query Planner
    participant QR as Query Rewriter
    participant ReBAC as ReBAC Engine
    participant Cache as Auth Cache
    participant VS as Vector Store
    participant LS as Lexical Index
    participant KG as Knowledge Graph
    participant RR as Re-Ranker
    participant CTX as Context Assembler
    participant LLM as LLM Gateway
    participant OG as Output Guardrails
    participant CIT as Citation Generator
    participant OBS as Observability

    User->>UI: Submit query
    UI->>GW: POST /api/query (Bearer JWT)
    GW->>IdP: Validate JWT
    IdP-->>GW: ✅ Valid (user_id, groups, claims)
    GW->>ORC: Forward authenticated request

    Note over ORC: Start trace (trace_id)
    ORC->>OBS: Emit trace_start event

    ORC->>IG: Sanitize & validate input
    IG->>IG: PII detection & redaction
    IG->>IG: Prompt injection detection
    IG-->>ORC: ✅ Clean query (or ❌ reject)

    ORC->>QP: Analyze query complexity
    QP-->>ORC: Strategy: hybrid_search + rewrite

    ORC->>QR: Rewrite & decompose query
    QR-->>ORC: Optimized sub-queries

    ORC->>Cache: Check cached authorized IDs for user
    alt Cache Hit
        Cache-->>ORC: Authorized document ID set
    else Cache Miss
        ORC->>ReBAC: ListObjects(user_id, "viewer", "document")
        ReBAC->>ReBAC: Traverse relationship graph
        ReBAC-->>ORC: Authorized document ID set
        ORC->>Cache: Store with TTL
    end
    ORC->>OBS: Emit auth_decision event

    par Vector Search
        ORC->>VS: Semantic search (query_embedding, filter=authorized_ids)
        VS-->>ORC: Top-K vector results
    and Lexical Search
        ORC->>LS: BM25 search (query_terms, filter=authorized_ids)
        LS-->>ORC: Top-K lexical results
    and Graph Search (if complex query)
        ORC->>KG: Cypher/Gremlin traversal (entity-aware)
        KG-->>ORC: Graph context results
    end

    ORC->>ORC: Reciprocal Rank Fusion (merge results)
    ORC->>RR: Re-rank merged candidates
    RR-->>ORC: Re-ranked top-N chunks
    ORC->>OBS: Emit retrieval_complete event

    ORC->>CTX: Assemble prompt (system + chunks + query)
    CTX-->>ORC: Formatted prompt

    ORC->>LLM: Generate response
    LLM-->>ORC: Raw LLM output
    ORC->>OBS: Emit generation_complete event

    ORC->>OG: Validate output
    OG->>OG: Faithfulness check (claims vs. sources)
    OG->>OG: PII leak detection
    OG->>OG: Policy compliance check
    OG-->>ORC: ✅ Validated output (or ❌ filtered)

    ORC->>CIT: Generate citations
    CIT-->>ORC: Response + inline citations

    ORC->>OBS: Emit trace_complete (latency, eval scores)
    ORC-->>GW: Final response
    GW-->>UI: JSON response
    UI-->>User: Display answer with citations
```

### 7.2 Document Ingestion & Permission Sync Flow

```mermaid
sequenceDiagram
    participant DS as Data Source<br/>(SharePoint/Confluence)
    participant CON as Source Connector
    participant EXT as Document Extractor
    participant CHK as Chunking Engine
    participant META as Metadata Enricher
    participant EMB as Embedding Service
    participant VS as Vector Store
    participant LS as Lexical Index
    participant KG as Knowledge Graph
    participant PERM as Permission Extractor
    participant ReBAC as ReBAC Engine
    participant AUDIT as Audit Log
    participant OBS as Observability

    Note over DS,OBS: === Scheduled / Webhook-Triggered Ingestion ===

    DS->>CON: New/Updated document detected
    CON->>CON: Fetch document + ACL metadata
    CON->>EXT: Raw document bytes + metadata

    EXT->>EXT: Extract text, tables, images
    EXT->>EXT: Detect MIME type, language
    EXT-->>CHK: Extracted content + structure

    CHK->>CHK: Apply chunking strategy<br/>(recursive/semantic)
    CHK->>CHK: Add overlap, preserve headers
    CHK-->>META: Chunk list with positions

    META->>META: Attach source metadata<br/>(author, dates, path, source_id)
    META->>META: Extract named entities<br/>(people, projects, concepts)
    META-->>EMB: Enriched chunks
    META-->>KG: Entities + relationships

    EMB->>EMB: Generate embeddings<br/>(batch processing)
    EMB->>VS: Upsert embeddings + metadata
    VS-->>EMB: ✅ Indexed

    META->>LS: Upsert chunk text + metadata
    LS-->>META: ✅ Indexed

    KG->>KG: Merge entities (deduplicate)
    KG->>KG: Create/update relationships
    KG-->>META: ✅ Graph updated

    Note over DS,OBS: === Permission Synchronization ===

    CON->>PERM: Document ACL from source
    PERM->>PERM: Map source permissions<br/>to ReBAC tuples
    PERM->>ReBAC: Write relationship tuples
    Note right of ReBAC: document:doc123#viewer@user:alice<br/>document:doc123#editor@group:eng-team<br/>document:doc123#owner@user:bob
    ReBAC-->>PERM: ✅ Tuples stored
    PERM->>AUDIT: Log permission sync event
    PERM->>OBS: Emit ingestion_complete metrics
```

### 7.3 ReBAC Authorization Decision Flow

```mermaid
sequenceDiagram
    participant ORC as Orchestrator
    participant Cache as Auth Decision Cache
    participant ReBAC as ReBAC Engine
    participant TupleStore as Tuple Store<br/>(PostgreSQL)
    participant AUDIT as Audit Log

    ORC->>Cache: GET authorized_ids(user:alice, viewer, document)
    alt Cache Hit (TTL valid)
        Cache-->>ORC: {doc1, doc2, doc3, ...}
        ORC->>AUDIT: Log cache_hit decision
    else Cache Miss
        ORC->>ReBAC: ListObjects(user:alice, viewer, document)
        
        ReBAC->>TupleStore: Find direct tuples<br/>WHERE subject=user:alice AND relation=viewer
        TupleStore-->>ReBAC: Direct: {doc1}

        ReBAC->>TupleStore: Find group memberships<br/>WHERE subject=user:alice AND object_type=group
        TupleStore-->>ReBAC: Groups: {eng-team, platform-team}

        ReBAC->>TupleStore: Find group-granted access<br/>WHERE subject IN groups AND relation IN (viewer, editor, owner)
        TupleStore-->>ReBAC: Via groups: {doc2, doc3, doc5}

        ReBAC->>TupleStore: Find inherited access<br/>(folder→document hierarchy)
        TupleStore-->>ReBAC: Via inheritance: {doc6, doc7}

        ReBAC->>ReBAC: Compute final set<br/>(union - exclusions)
        ReBAC-->>ORC: Authorized: {doc1, doc2, doc3, doc5, doc6, doc7}

        ORC->>Cache: SET with TTL=300s
        ORC->>AUDIT: Log auth_decision (allow, reason=graph_traversal)
    end
```

### 7.4 Agentic Multi-Step Query Planning Flow

```mermaid
flowchart TD
    A["🔍 User Query Received"] --> B{"Query Complexity<br/>Analysis"}
    
    B -->|Simple / Factual| C["Single-Step Retrieval"]
    B -->|Complex / Multi-Hop| D["Multi-Step Decomposition"]
    B -->|Analytical / Aggregation| E["Agentic Planning"]

    C --> C1["Rewrite Query (HyDE)"]
    C1 --> C2["Authorize → Retrieve → Re-rank"]
    C2 --> C3["Generate Response"]

    D --> D1["Decompose into Sub-Questions"]
    D1 --> D2["Sub-Q1: Authorize → Retrieve"]
    D1 --> D3["Sub-Q2: Authorize → Retrieve"]
    D1 --> D4["Sub-Q3: Authorize → Retrieve"]
    D2 --> D5["Merge & Synthesize Contexts"]
    D3 --> D5
    D4 --> D5
    D5 --> D6["Generate Composite Response"]

    E --> E1["Create Execution Plan"]
    E1 --> E2{"Select Tool"}
    E2 -->|Vector Search| E3["Semantic Retrieval"]
    E2 -->|Graph Query| E4["Knowledge Graph Traversal"]
    E2 -->|API Call| E5["External Tool / Calculator"]
    E2 -->|SQL Query| E6["Structured Data Lookup"]
    E3 --> E7{"Plan Complete?"}
    E4 --> E7
    E5 --> E7
    E6 --> E7
    E7 -->|No| E2
    E7 -->|Yes| E8["Synthesize Final Answer"]

    C3 --> F["Output Guardrails"]
    D6 --> F
    E8 --> F
    F --> G["📤 Return Response + Citations"]
```

### 7.5 Complete System Component Interaction Flow

```mermaid
flowchart LR
    subgraph "External Systems"
        SP["📁 SharePoint"]
        CF["📝 Confluence"]
        S3["☁️ AWS S3"]
        GD["📂 Google Drive"]
        DB["🗄️ Databases"]
    end

    subgraph "Identity & Access"
        IDP["🔐 Identity Provider<br/>(Okta / Azure AD)"]
        GW["🚪 API Gateway"]
    end

    subgraph "Ingestion Pipeline"
        direction TB
        CON["🔌 Connectors"]
        EXT["📄 Document Extractor"]
        CHK["✂️ Chunking Engine"]
        META["🏷️ Metadata Enricher"]
        EMB["🧬 Embedding Service"]
        PERM["🔑 Permission Extractor"]
    end

    subgraph "Storage Layer"
        direction TB
        VS["🔮 Vector Store<br/>(Milvus)"]
        LS["📑 Lexical Index<br/>(Elasticsearch)"]
        KG["🕸️ Knowledge Graph<br/>(Neo4j)"]
        TS["💾 Tuple Store<br/>(PostgreSQL)"]
    end

    subgraph "Authorization"
        direction TB
        REBAC["⚖️ ReBAC Engine<br/>(OpenFGA)"]
        ACACHE["⚡ Auth Cache<br/>(Redis)"]
    end

    subgraph "Query Pipeline"
        direction TB
        ORC["🧠 Orchestrator"]
        IG["🛡️ Input Guards"]
        QP["📋 Query Planner"]
        QR["✏️ Query Rewriter"]
        HR["🔎 Hybrid Retriever"]
        RR["📊 Re-Ranker"]
    end

    subgraph "Generation"
        direction TB
        CTX["📦 Context Assembler"]
        LLM["🤖 LLM Gateway"]
        OG["🛡️ Output Guards"]
        CIT["📎 Citation Engine"]
    end

    subgraph "Observability"
        direction TB
        TRACE["📡 OpenTelemetry"]
        METRICS["📈 Prometheus"]
        AUDIT["📜 Audit Log"]
        DASH["📊 Grafana"]
        EVAL["🎯 RAGAS Evaluator"]
    end

    SP & CF & S3 & GD & DB --> CON
    CON --> EXT --> CHK --> META --> EMB
    META --> PERM
    EMB --> VS
    META --> LS
    META --> KG
    PERM --> REBAC
    REBAC <--> TS

    IDP --> GW --> ORC
    ORC --> IG --> QP --> QR
    QR --> REBAC
    REBAC <--> ACACHE
    QR --> HR
    HR --> VS & LS & KG
    HR --> RR --> CTX --> LLM --> OG --> CIT

    ORC -.-> TRACE & METRICS
    REBAC -.-> AUDIT
    LLM -.-> TRACE
    TRACE --> DASH
    METRICS --> DASH
    TRACE --> EVAL
```

### 7.6 Permission Change Propagation Flow

```mermaid
sequenceDiagram
    participant SRC as Source System<br/>(SharePoint)
    participant WH as Webhook Handler
    participant SYNC as Permission Sync Service
    participant ReBAC as ReBAC Engine
    participant Cache as Auth Decision Cache
    participant AUDIT as Audit Log
    participant ALERT as Alert Service

    Note over SRC, ALERT: === Real-Time Permission Change ===

    SRC->>WH: Permission changed event<br/>(user removed from team)
    WH->>WH: Validate webhook signature
    WH->>SYNC: Process permission change

    SYNC->>SYNC: Map source event to<br/>ReBAC tuple operations

    alt Permission Granted
        SYNC->>ReBAC: WriteTuple<br/>(document:X#viewer@user:bob)
        ReBAC-->>SYNC: ✅ Tuple created
    else Permission Revoked
        SYNC->>ReBAC: DeleteTuple<br/>(document:X#viewer@user:alice)
        ReBAC-->>SYNC: ✅ Tuple deleted
    else Group Membership Changed
        SYNC->>ReBAC: DeleteTuple<br/>(group:eng#member@user:alice)
        ReBAC-->>SYNC: ✅ Group membership revoked
        Note right of ReBAC: All documents accessible<br/>via this group are now<br/>inaccessible to alice
    end

    SYNC->>Cache: Invalidate affected user caches
    Cache-->>SYNC: ✅ Cache entries evicted

    SYNC->>AUDIT: Log permission_change event
    
    alt Sensitive Resource
        SYNC->>ALERT: Notify security team
    end
```

### 7.7 Guardrails & Safety Flow

```mermaid
flowchart TD
    subgraph "Input Guardrails"
        A["📥 Raw User Input"] --> B{"PII Detection"}
        B -->|PII Found| C["Redact PII<br/>(SSN, emails, phone)"]
        B -->|Clean| D{"Prompt Injection<br/>Detection"}
        C --> D
        D -->|Injection Detected| E["❌ Reject with<br/>safe error message"]
        D -->|Safe| F{"Topic Boundary<br/>Check"}
        F -->|Off-Topic| G["❌ Redirect to<br/>appropriate channel"]
        F -->|On-Topic| H["✅ Sanitized Query"]
    end

    subgraph "Authorization Gate"
        H --> I["🔐 ReBAC Authorization"]
        I --> J{"User Authorized?"}
        J -->|No Accessible Docs| K["❌ Respond: Insufficient<br/>access to answer"]
        J -->|Authorized| L["✅ Proceed to Retrieval"]
    end

    subgraph "Output Guardrails"
        M["📤 Raw LLM Output"] --> N{"Faithfulness<br/>Check"}
        N -->|Hallucination| O["Flag unfaithful claims<br/>or regenerate"]
        N -->|Faithful| P{"PII Leak<br/>Detection"}
        O --> P
        P -->|PII Leaked| Q["Redact leaked PII"]
        P -->|Clean| R{"Policy<br/>Compliance"}
        Q --> R
        R -->|Violation| S["Filter non-compliant<br/>content"]
        R -->|Compliant| T["✅ Safe Response"]
        S --> T
    end

    L --> M
    T --> U["📎 Add Citations &<br/>Confidence Indicators"]
    U --> V["📤 Final Response to User"]
```

---

## 8. ReBAC Authorization Model

### 8.1 Authorization Schema (OpenFGA DSL)

```
model
  schema 1.1

type user

type group
  relations
    define member: [user, group#member] 
    define admin: [user]
    define can_manage: admin

type folder
  relations
    define owner: [user, group#member]
    define editor: [user, group#member] or owner
    define viewer: [user, group#member] or editor
    define parent: [folder]
    define can_view: viewer or can_view from parent
    define can_edit: editor or can_edit from parent

type document
  relations
    define owner: [user, group#member]
    define editor: [user, group#member] or owner
    define viewer: [user, group#member] or editor
    define commenter: [user, group#member]
    define blocked: [user]
    define parent_folder: [folder]
    define can_view: viewer or can_view from parent_folder but not blocked
    define can_edit: editor or can_edit from parent_folder but not blocked
    define can_comment: commenter or can_edit

type datasource
  relations
    define admin: [user, group#member]
    define contributor: [user, group#member]
    define reader: [user, group#member] or contributor
```

### 8.2 Example Relationship Tuples

```
# Direct user permissions
document:quarterly-report#owner@user:alice
document:quarterly-report#viewer@user:bob

# Group-based permissions
group:engineering#member@user:alice
group:engineering#member@user:charlie
document:api-spec#editor@group:engineering#member

# Hierarchical folder inheritance
folder:finance-docs#owner@group:finance-team#member
folder:finance-docs#viewer@group:exec-team#member
document:budget-2026#parent_folder@folder:finance-docs
# → exec-team members can view budget-2026 via folder inheritance

# Nested group membership
group:platform-team#member@group:engineering#member
# → All engineering members are also platform-team members

# Access exclusion
document:hr-confidential#blocked@user:contractor-dave
```

### 8.3 Authorization Decision Tree

```mermaid
flowchart TD
    A["Check: Can user:alice view document:X?"] --> B{"Direct viewer<br/>tuple exists?"}
    B -->|Yes| C["✅ ALLOW"]
    B -->|No| D{"Is alice an editor<br/>or owner of X?"}
    D -->|Yes| C
    D -->|No| E{"Is alice a member<br/>of a group that<br/>has viewer/editor/owner?"}
    E -->|Yes| F{"Is alice in the<br/>blocked relation?"}
    E -->|No| G{"Does X have a<br/>parent_folder?"}
    F -->|Yes| H["❌ DENY"]
    F -->|No| C
    G -->|Yes| I["Recurse: Check<br/>can_view on parent_folder"]
    G -->|No| H
    I --> B
```

---

## 9. Data Pipelines

### 9.1 Ingestion Pipeline Architecture

```mermaid
flowchart LR
    subgraph "Source Connectors"
        C1["SharePoint<br/>Connector"]
        C2["Confluence<br/>Connector"]
        C3["S3<br/>Connector"]
        C4["Google Drive<br/>Connector"]
        C5["Database<br/>Connector"]
    end

    subgraph "Processing Pipeline"
        direction TB
        P1["Document<br/>Queue<br/>(Kafka/RabbitMQ)"]
        P2["Extraction<br/>Workers<br/>(Unstructured.io)"]
        P3["Chunking<br/>Workers"]
        P4["Embedding<br/>Workers"]
        P5["Entity<br/>Extraction<br/>(NER / LLM)"]
        P6["Permission<br/>Mapping<br/>Workers"]
    end

    subgraph "Storage Targets"
        T1["Vector Store"]
        T2["Lexical Index"]
        T3["Knowledge Graph"]
        T4["ReBAC Tuple Store"]
        T5["Document Registry<br/>(PostgreSQL)"]
    end

    C1 & C2 & C3 & C4 & C5 --> P1
    P1 --> P2 --> P3
    P3 --> P4 --> T1
    P3 --> T2
    P3 --> P5 --> T3
    P3 --> P6 --> T4
    P2 --> T5
```

### 9.2 Chunking Strategies

| Strategy | When to Use | Parameters |
|:---|:---|:---|
| **Recursive Character** | General-purpose text documents | `chunk_size=512`, `overlap=64` |
| **Semantic Chunking** | Long-form documents with clear topic shifts | Embedding similarity threshold = 0.75 |
| **Sliding Window** | Dense technical documentation | `window=256`, `stride=128` |
| **Document-Aware** | Structured docs (markdown, HTML) | Split on headers, preserve hierarchy |
| **Table-Aware** | Documents with complex tables | Extract tables as separate chunks with schema |

### 9.3 Re-Embedding & Version Management

```mermaid
flowchart TD
    A["New Embedding Model<br/>Available"] --> B["Create new<br/>embedding version"]
    B --> C["Re-embed all chunks<br/>(batch processing)"]
    C --> D["Write to new<br/>vector index"]
    D --> E{"Validation:<br/>Retrieval quality<br/>≥ baseline?"}
    E -->|Yes| F["Swap active index<br/>(blue-green)"]
    E -->|No| G["Rollback:<br/>keep current index"]
    F --> H["Deprecate old index<br/>(retain for 30 days)"]
```

---

## 10. Security Architecture

### 10.1 Defense in Depth Layers

```mermaid
flowchart TB
    subgraph "Layer 1: Network & Transport"
        L1A["TLS 1.3 Everywhere"]
        L1B["mTLS Between Services"]
        L1C["Network Segmentation<br/>(VPC / Service Mesh)"]
    end

    subgraph "Layer 2: Identity & Authentication"
        L2A["OAuth 2.0 / OIDC"]
        L2B["JWT Validation<br/>(short-lived tokens)"]
        L2C["Service-to-Service Auth<br/>(mTLS + SPIFFE)"]
    end

    subgraph "Layer 3: Authorization"
        L3A["ReBAC Pre-Retrieval Filter"]
        L3B["Document-Level Access Control"]
        L3C["Field-Level Redaction"]
    end

    subgraph "Layer 4: Data Protection"
        L4A["Encryption at Rest<br/>(AES-256)"]
        L4B["Encryption in Transit"]
        L4C["PII Detection & Masking"]
        L4D["Data Retention Policies"]
    end

    subgraph "Layer 5: Application Security"
        L5A["Input Sanitization"]
        L5B["Prompt Injection Defense"]
        L5C["Output Validation"]
        L5D["Rate Limiting"]
    end

    subgraph "Layer 6: Audit & Compliance"
        L6A["Immutable Audit Logs"]
        L6B["Access Decision Logging"]
        L6C["Compliance Reporting<br/>(SOC 2, GDPR, HIPAA)"]
    end

    L1A & L1B & L1C --> L2A & L2B & L2C
    L2A & L2B & L2C --> L3A & L3B & L3C
    L3A & L3B & L3C --> L4A & L4B & L4C & L4D
    L4A & L4B & L4C & L4D --> L5A & L5B & L5C & L5D
    L5A & L5B & L5C & L5D --> L6A & L6B & L6C
```

### 10.2 Threat Model Summary

| Threat | Mitigation |
|:---|:---|
| **Prompt Injection** | Input guardrails with ML-based detection; system prompt isolation |
| **Data Exfiltration via LLM** | Pre-retrieval authorization; output PII scanning |
| **Privilege Escalation** | ReBAC engine with explicit deny support; no implicit trust |
| **Stale Permissions** | Real-time webhook-driven permission sync; short cache TTLs |
| **Model Hallucination** | Faithfulness guardrail; citation-backed responses |
| **Insider Threat** | Immutable audit logs; least-privilege service accounts |
| **Supply Chain Attack** | Pinned dependencies; signed container images |
| **Denial of Service** | API Gateway rate limiting; circuit breakers; autoscaling |

---

## 11. Observability & Evaluation

### 11.1 Key Metrics

| Category | Metric | Target |
|:---|:---|:---|
| **Latency** | End-to-end query response time (P50 / P95 / P99) | P50 < 2s, P95 < 5s |
| **Latency** | ReBAC authorization check latency | P95 < 50ms |
| **Latency** | Vector search latency | P95 < 100ms |
| **Throughput** | Queries per second | > 100 QPS |
| **Retrieval** | Context Precision (RAGAS) | > 0.85 |
| **Retrieval** | Context Recall (RAGAS) | > 0.80 |
| **Generation** | Faithfulness (RAGAS) | > 0.90 |
| **Generation** | Answer Relevance (RAGAS) | > 0.85 |
| **Auth** | Auth cache hit rate | > 80% |
| **Auth** | Permission sync lag (source → ReBAC) | < 60s |
| **Ingestion** | Document processing throughput | > 1000 docs/hour |
| **Safety** | Prompt injection detection rate | > 99% |

### 11.2 Tracing Architecture

```mermaid
flowchart LR
    subgraph "Instrumented Services"
        A["API Gateway"]
        B["Orchestrator"]
        C["ReBAC Engine"]
        D["Vector Store"]
        E["LLM Gateway"]
    end

    subgraph "Collection"
        F["OpenTelemetry<br/>Collector"]
    end

    subgraph "Storage & Analysis"
        G["Jaeger / Tempo<br/>(Traces)"]
        H["Prometheus<br/>(Metrics)"]
        I["Loki<br/>(Logs)"]
    end

    subgraph "Visualization"
        J["Grafana<br/>Dashboards"]
        K["Alert Manager"]
    end

    A & B & C & D & E -->|OTLP| F
    F --> G & H & I
    G & H & I --> J
    H --> K
```

---

## 12. Technology Stack

| Layer | Component | Technology Options | Selection Rationale |
|:---|:---|:---|:---|
| **API Gateway** | Gateway + Load Balancer | Kong / Envoy / AWS ALB | Native JWT validation, rate limiting, observability plugins |
| **Identity** | IdP + SSO | Okta / Azure AD / Keycloak | Enterprise SSO, SCIM provisioning, group sync |
| **Orchestration** | Agent Framework | LangGraph / Semantic Kernel / LlamaIndex | Multi-step planning, tool routing, state management |
| **Authorization** | ReBAC Engine | OpenFGA / SpiceDB | Zanzibar-based, ListObjects API, tuple-based graph |
| **Vector Store** | Embedding Storage | Milvus / Pinecone / pgvector | Metadata filtering, horizontal scaling, hybrid search |
| **Lexical Index** | Full-Text Search | Elasticsearch / OpenSearch | BM25 scoring, faceted search, metadata filtering |
| **Knowledge Graph** | Graph Database | Neo4j / Memgraph | Cypher queries, entity resolution, relationship traversal |
| **Embedding** | Embedding Models | OpenAI ada-003 / Cohere embed-v4 / BGE-M3 | Multilingual, high-quality dense representations |
| **Re-Ranking** | Cross-Encoder | Cohere Rerank / BGE Reranker | High-precision relevance scoring |
| **LLM** | Generation Model | GPT-4o / Claude 3.5 / Gemini 2.0 / Llama 3.1 | Enterprise API, function calling, long context |
| **Doc Processing** | Extraction | Unstructured.io / Docling / LlamaParse | Multi-format extraction (PDF, DOCX, HTML, images) |
| **Message Queue** | Async Processing | Apache Kafka / RabbitMQ | Reliable ingestion pipeline, backpressure handling |
| **Cache** | Auth + Query Cache | Redis / Valkey | Sub-ms latency, TTL support, pub/sub for invalidation |
| **Metadata DB** | Relational Store | PostgreSQL | ACID, JSONB support, stores document registry + tuples |
| **Observability** | Tracing + Metrics | OpenTelemetry + Prometheus + Grafana | Vendor-neutral, correlated traces/metrics/logs |
| **Audit** | Compliance Logging | Immutable append-only store (S3 + Athena) | Tamper-proof, queryable, long retention |
| **Evaluation** | Quality Scoring | RAGAS / custom eval suite | Automated faithfulness, relevance, and precision scoring |

---

## 13. Deployment Architecture

### 13.1 Kubernetes Deployment

```mermaid
flowchart TB
    subgraph "Kubernetes Cluster"
        subgraph "Ingress"
            ING["Ingress Controller<br/>(NGINX / Istio)"]
        end

        subgraph "Application Pods"
            GW["API Gateway<br/>Deployment<br/>(3 replicas)"]
            ORC["Orchestrator<br/>Deployment<br/>(5 replicas, HPA)"]
            IG["Ingestion Workers<br/>Deployment<br/>(auto-scaled)"]
            SYNC["Permission Sync<br/>Deployment<br/>(2 replicas)"]
        end

        subgraph "Authorization"
            FGA["OpenFGA<br/>StatefulSet<br/>(3 replicas)"]
            REDIS["Redis Cluster<br/>(3 primary + 3 replica)"]
        end

        subgraph "Data Stores"
            PG["PostgreSQL<br/>(Primary + 2 Read Replicas)"]
            MV["Milvus Cluster<br/>(proxy + data + index nodes)"]
            ES["Elasticsearch<br/>(3 master + 3 data nodes)"]
            N4J["Neo4j Cluster<br/>(3 core members)"]
        end

        subgraph "Observability"
            OTEL["OTel Collector<br/>DaemonSet"]
            PROM["Prometheus<br/>StatefulSet"]
            GRAF["Grafana<br/>Deployment"]
        end
    end

    subgraph "External"
        LLM_API["LLM API<br/>(OpenAI / Anthropic / Google)"]
        IDP_EXT["Identity Provider"]
        SRC["Data Sources"]
    end

    ING --> GW --> ORC
    ORC --> FGA --> PG
    ORC --> REDIS
    ORC --> MV & ES & N4J
    ORC --> LLM_API
    GW --> IDP_EXT
    IG --> SRC
    IG --> MV & ES & N4J & FGA
    SYNC --> SRC
    SYNC --> FGA
    GW & ORC & FGA & IG -.-> OTEL --> PROM --> GRAF
```

### 13.2 Scaling Strategy

| Component | Scaling Approach | Trigger |
|:---|:---|:---|
| **Orchestrator** | Horizontal Pod Autoscaler (HPA) | CPU > 70% or request queue depth > 50 |
| **Ingestion Workers** | KEDA (event-driven) | Kafka consumer lag > 1000 messages |
| **Vector Store (Milvus)** | Add data nodes | Storage utilization > 75% |
| **Elasticsearch** | Add data nodes | Query latency P95 > 200ms |
| **OpenFGA** | Add replicas | Check latency P95 > 30ms |
| **Redis** | Scale read replicas | Cache hit rate < 70% |

---

## 14. Appendix

### 14.1 Glossary

| Term | Definition |
|:---|:---|
| **ReBAC** | Relationship-Based Access Control — permissions determined by evaluating relationships in a graph |
| **Zanzibar** | Google's global authorization system; the model behind OpenFGA and SpiceDB |
| **Tuple** | A stored relationship fact: `object#relation@subject` |
| **RAG** | Retrieval-Augmented Generation — grounding LLM responses in retrieved documents |
| **HyDE** | Hypothetical Document Embeddings — generating a hypothetical answer to improve retrieval |
| **RRF** | Reciprocal Rank Fusion — algorithm to merge results from multiple retrieval sources |
| **RAGAS** | Retrieval-Augmented Generation Assessment — evaluation framework for RAG quality |
| **Cross-Encoder** | A model that jointly encodes query + document for precise relevance scoring |
| **PDP** | Policy Decision Point — the service that evaluates authorization requests |
| **Chunk** | A segment of a document, typically 256–1024 tokens, used for embedding and retrieval |

### 14.2 API Contract Summary

| Endpoint | Method | Description |
|:---|:---|:---|
| `/api/v1/query` | POST | Submit a natural language query; returns answer + citations |
| `/api/v1/query/{id}` | GET | Retrieve a previous query result by trace ID |
| `/api/v1/sessions` | POST | Create a new conversation session |
| `/api/v1/sessions/{id}/history` | GET | Retrieve conversation history for a session |
| `/api/v1/documents` | POST | Trigger manual document ingestion |
| `/api/v1/documents/{id}/permissions` | GET | View effective permissions for a document |
| `/api/v1/admin/sources` | CRUD | Manage data source connections |
| `/api/v1/admin/sources/{id}/sync` | POST | Trigger manual permission sync |
| `/api/v1/admin/eval/run` | POST | Trigger an evaluation run against test dataset |
| `/api/v1/health` | GET | System health check across all components |

### 14.3 Non-Functional Requirements

| Requirement | Target |
|:---|:---|
| **Availability** | 99.9% uptime (excludes planned maintenance) |
| **Query Latency** | P95 < 5 seconds end-to-end |
| **Auth Latency** | P95 < 50ms for authorization checks |
| **Throughput** | 100+ concurrent queries |
| **Ingestion Rate** | 1,000+ documents/hour |
| **Data Freshness** | < 15 minutes from source change to searchable index |
| **Permission Sync** | < 60 seconds from source change to enforced in ReBAC |
| **Audit Retention** | 7 years (regulatory compliance) |
| **Recovery** | RPO < 1 hour, RTO < 4 hours |