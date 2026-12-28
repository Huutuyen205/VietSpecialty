package com.vietspecialty.repository;

import com.vietspecialty.domain.entity.ChatConversation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ChatConversationRepository extends JpaRepository<ChatConversation, Long> {

    @EntityGraph(attributePaths = {"messages"})
    Optional<ChatConversation> findByChatKey(String chatKey);

    @Query("SELECT c FROM ChatConversation c LEFT JOIN FETCH c.user WHERE c.chatKey = :chatKey")
    Optional<ChatConversation> findBasicByChatKey(@Param("chatKey") String chatKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM ChatConversation c WHERE c.chatKey = :chatKey")
    Optional<ChatConversation> findByChatKeyForUpdate(@Param("chatKey") String chatKey);

    Optional<ChatConversation> findTopByUserIdOrderByLastMessageAtDesc(Long userId);
}

