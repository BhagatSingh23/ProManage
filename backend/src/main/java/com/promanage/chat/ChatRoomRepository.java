package com.promanage.chat;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChatRoomRepository extends JpaRepository<ChatRoomEntity, UUID> {

    Optional<ChatRoomEntity> findByTeamId(UUID teamId);

    Optional<ChatRoomEntity> findByProjectIdAndRoomType(UUID projectId, ChatRoomType roomType);

    List<ChatRoomEntity> findAllByProjectIdOrderByCreatedAtAsc(UUID projectId);
}
