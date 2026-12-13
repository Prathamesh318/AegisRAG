package com.rebac.gateway.model;

import java.time.Instant;

import jakarta.persistence.*;
import lombok.*;

/**
 * Join table entity for User ↔ Group many-to-many relationship.
 * Includes role within the group and optional expiry.
 */
@Entity
@Table(name = "user_group_memberships", indexes = {
    @Index(name = "idx_ugm_user", columnList = "user_id"),
    @Index(name = "idx_ugm_group", columnList = "group_id")
})
@IdClass(UserGroupMembershipId.class)
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class UserGroupMembership {

    @Id
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Id
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "group_id", nullable = false)
    private Group group;

    @Column(nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    private MembershipRole role;

    @Column(name = "granted_at", nullable = false, updatable = false)
    private Instant grantedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @PrePersist
    protected void onCreate() {
        if (grantedAt == null) {
            grantedAt = Instant.now();
        }
    }

    public enum MembershipRole {
        MEMBER, ADMIN, OWNER
    }
}
