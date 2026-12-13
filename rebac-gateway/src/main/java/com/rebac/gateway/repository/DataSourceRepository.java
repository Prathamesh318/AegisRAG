package com.rebac.gateway.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import com.rebac.gateway.model.DataSource;

@Repository
public interface DataSourceRepository extends JpaRepository<DataSource, String> {
}
