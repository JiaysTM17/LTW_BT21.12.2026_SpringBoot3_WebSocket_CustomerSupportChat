package vn.ute.ltw.supportchat.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import vn.ute.ltw.supportchat.model.RoomStatus;
import vn.ute.ltw.supportchat.model.SupportRoom;

import java.util.List;

public interface SupportRoomRepository extends JpaRepository<SupportRoom, String> {

    List<SupportRoom> findAllByOrderByUpdatedAtDesc();

    List<SupportRoom> findByStatusOrderByUpdatedAtDesc(RoomStatus status);
}
