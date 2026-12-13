package com.rebac.gateway.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import com.rebac.gateway.model.Group;

@Repository
public interface GroupRepository extends JpaRepository<Group, String> {
    List<Group> findByGroupType(Group.GroupType groupType);
    boolean existsByName(String name);
}
