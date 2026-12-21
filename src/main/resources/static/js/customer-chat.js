(function () {
    const STORAGE_ROOM_KEY = 'ltw_support_room_id';
    const STORAGE_NAME_KEY = 'ltw_support_customer_name';

    let stompClient = null;
    let currentRoom = null;
    let customerName = '';
    let roomSub = null;
    let typingSub = null;
    let typingTimeout = null;
    let remoteTypingClearTimer = null;
    let selectedRating = 0;
    const renderedMessageIds = new Set();

    // Elements
    const wsStatusBadge = document.getElementById('wsStatusBadge');
    const wsStatusText = document.getElementById('wsStatusText');
    const setupSection = document.getElementById('setupSection');
    const chatSection = document.getElementById('chatSection');
    const createRoomForm = document.getElementById('createRoomForm');
    const customerNameInput = document.getElementById('customerName');
    const customerContactInput = document.getElementById('customerContact');
    const topicInput = document.getElementById('topicInput');
    const initialMessageInput = document.getElementById('initialMessage');
    const startChatBtn = document.getElementById('startChatBtn');

    const roomTitle = document.getElementById('roomTitle');
    const roomStatusPill = document.getElementById('roomStatusPill');
    const roomSubtitle = document.getElementById('roomSubtitle');
    const closeRoomBtn = document.getElementById('closeRoomBtn');
    const newRoomBtn = document.getElementById('newRoomBtn');
    const messagesContainer = document.getElementById('messagesContainer');
    const typingIndicator = document.getElementById('typingIndicator');
    const chatInputArea = document.getElementById('chatInputArea');
    const sendMessageForm = document.getElementById('sendMessageForm');
    const messageInput = document.getElementById('messageInput');

    const ratingBox = document.getElementById('ratingBox');
    const starContainer = document.getElementById('starContainer');
    const feedbackInput = document.getElementById('feedbackInput');
    const submitRatingBtn = document.getElementById('submitRatingBtn');
    const ratingResultMsg = document.getElementById('ratingResultMsg');

    // Topic chips
    document.querySelectorAll('#topicChips .chip').forEach(chip => {
        chip.addEventListener('click', () => {
            document.querySelectorAll('#topicChips .chip').forEach(c => c.classList.remove('active'));
            chip.classList.add('active');
            topicInput.value = chip.dataset.topic;
        });
    });

    // Quick messages
    document.querySelectorAll('.quick-msg').forEach(btn => {
        btn.addEventListener('click', () => {
            messageInput.value = btn.dataset.msg;
            messageInput.focus();
        });
    });

    // Star rating selection
    starContainer.querySelectorAll('.star-btn').forEach(btn => {
        btn.addEventListener('click', () => {
            selectedRating = parseInt(btn.dataset.star, 10);
            starContainer.querySelectorAll('.star-btn').forEach(b => {
                const val = parseInt(b.dataset.star, 10);
                b.classList.toggle('selected', val <= selectedRating);
            });
        });
    });

    function setConnectionStatus(state, text) {
        wsStatusBadge.classList.remove('connected', 'disconnected');
        if (state) {
            wsStatusBadge.classList.add(state);
        }
        wsStatusText.textContent = text;
    }

    function connectWebSocket() {
        setConnectionStatus(null, 'Đang kết nối...');
        const socket = new SockJS('/ws-support');
        stompClient = Stomp.over(socket);
        stompClient.debug = null;

        stompClient.connect({}, () => {
            setConnectionStatus('connected', 'Đã kết nối WebSocket');
            if (currentRoom) {
                subscribeToRoom(currentRoom.id);
            }
        }, () => {
            setConnectionStatus('disconnected', 'Mất kết nối - Đang thử lại...');
            setTimeout(connectWebSocket, 3000);
        });
    }

    function subscribeToRoom(roomId) {
        if (!stompClient || !stompClient.connected) return;

        if (roomSub) roomSub.unsubscribe();
        if (typingSub) typingSub.unsubscribe();

        roomSub = stompClient.subscribe('/topic/room.' + roomId, (frame) => {
            const msg = JSON.parse(frame.body);
            appendMessage(msg);

            if (msg.type === 'ACCEPT' || msg.type === 'CLOSE' ||
                (currentRoom && currentRoom.status === 'WAITING' && msg.senderRole === 'AGENT')) {
                refreshRoomState(roomId);
            }
        });

        typingSub = stompClient.subscribe('/topic/room.' + roomId + '.typing', (frame) => {
            const evt = JSON.parse(frame.body);
            if (evt.senderRole === 'AGENT' || evt.senderRole === 'AI') {
                if (evt.typing) {
                    const label = evt.senderName || 'Nhân viên CSKH';
                    typingIndicator.textContent = label.includes('đang') ? (label + '...') : (label + ' đang nhập...');
                    clearTimeout(remoteTypingClearTimer);
                    remoteTypingClearTimer = setTimeout(() => {
                        typingIndicator.textContent = '';
                    }, 3500);
                } else {
                    typingIndicator.textContent = '';
                }
            }
        });
    }

    async function refreshRoomState(roomId) {
        try {
            const res = await fetch('/api/support/rooms/' + roomId);
            if (!res.ok) return;
            const detail = await res.json();
            currentRoom = detail.room;
            updateRoomHeader(currentRoom);
        } catch (err) {
            console.error('Failed to refresh room state', err);
        }
    }

    function updateRoomHeader(room) {
        const shortId = room.id.substring(0, 8).toUpperCase();
        roomTitle.textContent = 'Phiên #' + shortId + ' — ' + room.topic;

        roomStatusPill.className = 'status-pill status-' + room.status;
        if (room.status === 'WAITING') {
            roomStatusPill.textContent = 'ĐANG CHỜ';
            roomSubtitle.textContent = 'Đang chờ nhân viên CSKH tiếp nhận...';
        } else if (room.status === 'ACTIVE') {
            roomStatusPill.textContent = 'ĐANG HỖ TRỢ';
            roomSubtitle.textContent = 'Nhân viên phụ trách: ' + (room.agentName || 'Nhân viên CSKH');
        } else {
            roomStatusPill.textContent = 'ĐÃ KẾT THÚC';
            roomSubtitle.textContent = 'Phiên hỗ trợ đã đóng.';
        }

        const isClosed = room.status === 'CLOSED';
        chatInputArea.classList.toggle('hidden', isClosed);
        closeRoomBtn.classList.toggle('hidden', isClosed);
        newRoomBtn.classList.toggle('hidden', !isClosed);
        ratingBox.classList.toggle('hidden', !isClosed);

        if (isClosed && room.rating) {
            ratingResultMsg.textContent = 'Bạn đã đánh giá ' + room.rating + '/5 sao. Cảm ơn bạn!';
            submitRatingBtn.disabled = true;
        }
    }

    function appendMessage(msg) {
        if (msg.id != null) {
            if (renderedMessageIds.has(msg.id)) return;
            renderedMessageIds.add(msg.id);
        }

        const row = document.createElement('div');
        if (msg.senderRole === 'SYSTEM') {
            row.className = 'msg-row system';
        } else if (msg.senderRole === 'CUSTOMER') {
            row.className = 'msg-row own';
        } else if (msg.senderRole === 'AI') {
            row.className = 'msg-row other ai';
        } else {
            row.className = 'msg-row other';
        }

        if (msg.senderRole !== 'SYSTEM') {
            const meta = document.createElement('div');
            meta.className = 'msg-meta';
            if (msg.senderRole === 'AI') {
                const tag = document.createElement('span');
                tag.className = 'ai-tag';
                tag.textContent = 'AI';
                meta.appendChild(tag);
            }
            meta.appendChild(document.createTextNode(msg.senderName + ' • ' + formatTime(msg.timestamp)));
            row.appendChild(meta);
        }

        const bubble = document.createElement('div');
        bubble.className = 'msg-bubble';
        bubble.textContent = msg.content;
        row.appendChild(bubble);

        messagesContainer.appendChild(row);
        messagesContainer.scrollTop = messagesContainer.scrollHeight;
    }

    function formatTime(isoString) {
        if (!isoString) return '';
        const date = new Date(isoString);
        return date.toLocaleTimeString('vi-VN', { hour: '2-digit', minute: '2-digit' });
    }

    function showChatSection(detail) {
        currentRoom = detail.room;
        setupSection.classList.add('hidden');
        chatSection.classList.remove('hidden');
        messagesContainer.innerHTML = '';
        renderedMessageIds.clear();
        detail.messages.forEach(appendMessage);
        updateRoomHeader(currentRoom);
        subscribeToRoom(currentRoom.id);
    }

    createRoomForm.addEventListener('submit', async (e) => {
        e.preventDefault();
        const name = customerNameInput.value.trim();
        const contact = customerContactInput.value.trim();
        const topic = topicInput.value.trim();
        const initialMessage = initialMessageInput.value.trim();

        if (!name || !topic) return;

        startChatBtn.disabled = true;
        try {
            const res = await fetch('/api/support/rooms', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    customerName: name,
                    customerContact: contact,
                    topic: topic,
                    initialMessage: initialMessage
                })
            });
            if (!res.ok) {
                alert('Không thể tạo phiên hỗ trợ. Vui lòng thử lại.');
                return;
            }
            const detail = await res.json();
            customerName = name;
            sessionStorage.setItem(STORAGE_ROOM_KEY, detail.room.id);
            sessionStorage.setItem(STORAGE_NAME_KEY, name);
            showChatSection(detail);
        } catch (err) {
            console.error(err);
            alert('Lỗi kết nối máy chủ.');
        } finally {
            startChatBtn.disabled = false;
        }
    });

    sendMessageForm.addEventListener('submit', (e) => {
        e.preventDefault();
        const content = messageInput.value.trim();
        if (!content || !currentRoom || !stompClient || !stompClient.connected) return;

        stompClient.send('/app/chat.send/' + currentRoom.id, {}, JSON.stringify({
            senderName: customerName,
            senderRole: 'CUSTOMER',
            content: content
        }));

        sendTyping(false);
        messageInput.value = '';
        messageInput.focus();
    });

    messageInput.addEventListener('input', () => {
        sendTyping(true);
        clearTimeout(typingTimeout);
        typingTimeout = setTimeout(() => sendTyping(false), 1500);
    });

    function sendTyping(isTyping) {
        if (!currentRoom || !stompClient || !stompClient.connected) return;
        stompClient.send('/app/chat.typing/' + currentRoom.id, {}, JSON.stringify({
            roomId: currentRoom.id,
            senderName: customerName,
            senderRole: 'CUSTOMER',
            typing: isTyping
        }));
    }

    closeRoomBtn.addEventListener('click', () => {
        if (!currentRoom || !stompClient || !stompClient.connected) return;
        if (!confirm('Bạn có chắc muốn kết thúc phiên hỗ trợ này?')) return;
        stompClient.send('/app/chat.close/' + currentRoom.id, {}, JSON.stringify({
            closedBy: customerName
        }));
    });

    newRoomBtn.addEventListener('click', () => {
        sessionStorage.removeItem(STORAGE_ROOM_KEY);
        currentRoom = null;
        if (roomSub) roomSub.unsubscribe();
        if (typingSub) typingSub.unsubscribe();
        selectedRating = 0;
        starContainer.querySelectorAll('.star-btn').forEach(b => b.classList.remove('selected'));
        feedbackInput.value = '';
        ratingResultMsg.textContent = '';
        submitRatingBtn.disabled = false;
        chatSection.classList.add('hidden');
        setupSection.classList.remove('hidden');
    });

    submitRatingBtn.addEventListener('click', async () => {
        if (!currentRoom) return;
        if (selectedRating < 1 || selectedRating > 5) {
            alert('Vui lòng chọn từ 1 đến 5 sao.');
            return;
        }
        try {
            const res = await fetch('/api/support/rooms/' + currentRoom.id + '/rating', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    rating: selectedRating,
                    feedback: feedbackInput.value.trim()
                })
            });
            if (res.ok) {
                ratingResultMsg.textContent = 'Cảm ơn bạn đã đánh giá ' + selectedRating + '/5 sao!';
                submitRatingBtn.disabled = true;
            }
        } catch (err) {
            console.error(err);
        }
    });

    async function restoreSessionIfExists() {
        const savedRoomId = sessionStorage.getItem(STORAGE_ROOM_KEY);
        const savedName = sessionStorage.getItem(STORAGE_NAME_KEY);
        if (!savedRoomId) return;

        try {
            const res = await fetch('/api/support/rooms/' + savedRoomId);
            if (!res.ok) {
                sessionStorage.removeItem(STORAGE_ROOM_KEY);
                return;
            }
            const detail = await res.json();
            customerName = savedName || detail.room.customerName;
            showChatSection(detail);
        } catch (err) {
            console.error('Failed to restore room', err);
        }
    }

    connectWebSocket();
    restoreSessionIfExists();
})();
