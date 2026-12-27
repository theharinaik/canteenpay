package com.canteenpay.repository;

import com.canteenpay.entity.AdminAction;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AdminActionRepository extends JpaRepository<AdminAction, Long> {

    @EntityGraph(attributePaths = "adminUser")
    List<AdminAction> findByOrderPublicIdOrderByCreatedAtDescIdDesc(UUID orderPublicId);
}
