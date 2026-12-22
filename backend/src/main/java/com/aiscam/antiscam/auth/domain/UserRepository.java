package com.aiscam.antiscam.auth.domain;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsernameKey(String usernameKey);
    boolean existsByUsernameKey(String usernameKey);
    @Query("select case when count(u) = 0 then true else false end from User u "
            + "where u.id = :id and u.role = com.aiscam.antiscam.auth.domain.UserRole.USER and u.deletedAt is null and u.authVersion = :version")
    boolean isSessionRevoked(@Param("id") long id, @Param("version") long version);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> lockById(@Param("id") long id);
}
