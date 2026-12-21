package vn.ute.ltw.supportchat.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import vn.ute.ltw.supportchat.model.ChatMessage;

import java.util.List;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {

    List<ChatMessage> findByRoomIdOrderByTimestampAsc(String roomId);
}
