package com.rebac.gateway.model;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

import jakarta.persistence.*;
import lombok.*;

/**
 * Represents a user group (team, department, or project).
 * Groups define collective access via ReBAC relationships.
 */
@Entity
@Table(name = "groups", indexes = {
    @Index(name = "idx_groups_name", columnList = "name")
})
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class Group {

    @Id
    @Column(name = "group_id", length = 64)
    private String groupId;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "group_type", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    private GroupType groupType;

    @Column(length = 512)
    private String description;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @OneToMany(mappedBy = "group", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private Set<UserGroupMembership> members = new HashSet<>();

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public enum GroupType {
        TEAM, DEPARTMENT, PROJECT
    }
}
