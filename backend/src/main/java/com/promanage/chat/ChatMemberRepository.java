package com.promanage.chat;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChatMemberRepository extends JpaRepository<ChatMemberEntity, UUID> {

    List<ChatMemberEntity> findAllByRoomId(UUID roomId);

    List<ChatMemberEntity> findAllByUserId(UUID userId);

    boolean existsByRoomIdAndUserId(UUID roomId, UUID userId);
}
