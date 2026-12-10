package com.promanage.chat;

import java.util.UUID;

public interface RoomSequenceGenerator {

    long nextSeq(UUID roomId);
}
