package com.vietspecialty.repository;

import com.vietspecialty.domain.entity.Address;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AddressRepository extends JpaRepository<Address, Long> {

    @EntityGraph(attributePaths = {"province"})
    List<Address> findByUserIdOrderByIsDefaultDescCreatedAtDesc(Long userId);

    @EntityGraph(attributePaths = {"province"})
    Optional<Address> findByIdAndUserId(Long id, Long userId);

    @EntityGraph(attributePaths = {"province"})
    Optional<Address> findByUserIdAndIsDefaultTrue(Long userId);

    long countByUserId(Long userId);

    @Modifying
    @Query("UPDATE Address a SET a.isDefault = false WHERE a.user.id = :userId")
    void resetDefaultAddressForUser(@Param("userId") Long userId);
}

