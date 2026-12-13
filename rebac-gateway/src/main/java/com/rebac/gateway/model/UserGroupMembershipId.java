package com.rebac.gateway.model;

import java.io.Serializable;
import java.util.Objects;

/**
 * Composite primary key for {@link UserGroupMembership}.
 */
public class UserGroupMembershipId implements Serializable {

    private String user;
    private String group;

    public UserGroupMembershipId() {}

    public UserGroupMembershipId(String user, String group) {
        this.user = user;
        this.group = group;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        UserGroupMembershipId that = (UserGroupMembershipId) o;
        return Objects.equals(user, that.user) && Objects.equals(group, that.group);
    }

    @Override
    public int hashCode() {
        return Objects.hash(user, group);
    }
}
