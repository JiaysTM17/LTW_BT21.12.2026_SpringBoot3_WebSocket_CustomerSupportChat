(function () {
    let stompClient = null;
    let roomsMap = new Map();
    let currentFilter = 'ALL';
    let selectedRoomId = null;
    let roomSub = null;
    let typingSub = null;
    let typingTimeout = null;
    let remoteTypingClearTimer = null;
    const renderedMessageIds = new Set();

    // Elements
    const agentNameInput = document.getElementById('agentNameInput');
    const wsStatusBadge = document.getElementById('wsStatusBadge');
    const wsStatusText = document.getElementById('wsStatusText');
    const activeConnectionsCount = document.getElementById('activeConnectionsCount');

    const statTotal = document.getElementById('statTotal');
    const statWaiting = document.getElementById('statWaiting');
    const statActive = document.getElementById('statActive');
    const statClosed = document.getElementById('statClosed');

    const roomsList = document.getElementById('roomsList');
    const noRoomSelected = document.getElementById('noRoomSelected');
    const activeRoomPanel = document.getElementById('activeRoomPanel');
    const activeCustomerName = document.getElementById('activeCustomerName');
    const activeRoomStatus = document.getElementById('activeRoomStatus');
    const activeRoomMeta = document.getElementById('activeRoomMeta');
    const acceptRoomBtn = document.getElementById('acceptRoomBtn');
    const agentCloseRoomBtn = document.getElementById('agentCloseRoomBtn');
    const agentMessagesContainer = document.getElementById('agentMessagesContainer');
    const agentTypingIndicator = document.getElementById('agentTypingIndicator');
    const agentInputArea = document.getElementById('agentInputArea');
    const agentSendForm = document.getElementById('agentSendForm');
    const agentMessageInput = document.getElementById('agentMessageInput');
    const aiSuggestBtn = document.getElementById('aiSuggestBtn');

    // Filter tabs
    document.querySelectorAll('#filterTabs .filter-tab').forEach(tab => {
        tab.addEventListener('click', () => {
            document.querySelectorAll('#filterTabs .filter-tab').forEach(t => t.classList.remove('active'));
            tab.classList.add('active');
            currentFilter = tab.dataset.filter;
            renderRooms();
        });
    });

    // Canned replies
    document.querySelectorAll('.canned-reply').forEach(btn => {
        btn.addEventListener('click', () => {
            agentMessageInput.value = btn.dataset.msg;
            agentMessageInput.focus();
        });
    });

    function getAgentName() {
        return agentNameInput.value.trim() || 'Nhân viên CSKH';
    }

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

            stompClient.subscribe('/topic/agent/rooms', (frame) => {
                const room = JSON.parse(frame.body);
                roomsMap.set(room.id, room);
                renderRooms();
                updateStats();

                if (selectedRoomId === room.id) {
                    updateActiveRoomHeader(room);
                }
            });

            stompClient.subscribe('/topic/stats', (frame) => {
                const stats = JSON.parse(frame.body);
                activeConnectionsCount.textContent = stats.activeConnections ?? 0;
            });

            if (selectedRoomId) {
                subscribeToSelectedRoom(selectedRoomId);
            }
        }, () => {
            setConnectionStatus('disconnected', 'Mất kết nối - Đang thử lại...');
            setTimeout(connectWebSocket, 3000);
        });
    }

    async function loadInitialData() {
        try {
            const [roomsRes, statsRes] = await Promise.all([
                fetch('/api/support/rooms'),
                fetch('/api/support/stats')
            ]);
            if (roomsRes.ok) {
                const rooms = await roomsRes.json();
                roomsMap.clear();
                rooms.forEach(r => roomsMap.set(r.id, r));
                renderRooms();
                updateStats();
            }
            if (statsRes.ok) {
                const stats = await statsRes.json();
                activeConnectionsCount.textContent = stats.activeConnections ?? 0;
            }
        } catch (err) {
            console.error('Failed to load initial data', err);
        }
    }

    function updateStats() {
        const all = Array.from(roomsMap.values());
        statTotal.textContent = all.length;
        statWaiting.textContent = all.filter(r => r.status === 'WAITING').length;
        statActive.textContent = all.filter(r => r.status === 'ACTIVE').length;
        statClosed.textContent = all.filter(r => r.status === 'CLOSED').length;
    }

    function renderRooms() {
        const sorted = Array.from(roomsMap.values())
            .sort((a, b) => new Date(b.updatedAt) - new Date(a.updatedAt))
            .filter(r => currentFilter === 'ALL' || r.status === currentFilter);

        if (sorted.length === 0) {
            roomsList.innerHTML = '<div class="empty-state"><p>Không có phiên hỗ trợ nào.</p></div>';
            return;
        }

        roomsList.innerHTML = '';
        sorted.forEach(room => {
            const item = document.createElement('div');
            item.className = 'room-item' + (room.id === selectedRoomId ? ' selected' : '');
            item.addEventListener('click', () => selectRoom(room.id));

            const top = document.createElement('div');
            top.className = 'room-item-top';

            const nameEl = document.createElement('span');
            nameEl.className = 'room-customer';
            nameEl.textContent = room.customerName;

            const rightBadges = document.createElement('div');
            rightBadges.style.display = 'flex';
            rightBadges.style.alignItems = 'center';
            rightBadges.style.gap = '6px';

            if (room.unreadForAgent > 0 && room.id !== selectedRoomId) {
                const unread = document.createElement('span');
                unread.className = 'unread-badge';
                unread.textContent = room.unreadForAgent;
                rightBadges.appendChild(unread);
            }

            const status = document.createElement('span');
            status.className = 'status-pill status-' + room.status;
            status.textContent = room.status === 'WAITING' ? 'CHỜ' : (room.status === 'ACTIVE' ? 'ACTIVE' : 'ĐÓNG');
            rightBadges.appendChild(status);

            top.appendChild(nameEl);
            top.appendChild(rightBadges);

            const topicEl = document.createElement('div');
            topicEl.className = 'room-topic';
            topicEl.textContent = room.topic;

            const previewEl = document.createElement('div');
            previewEl.className = 'room-preview';
            previewEl.textContent = room.lastMessagePreview || '';

            item.appendChild(top);
            item.appendChild(topicEl);
            item.appendChild(previewEl);
            roomsList.appendChild(item);
        });
    }

    async function selectRoom(roomId) {
        selectedRoomId = roomId;
        renderRooms();

        try {
            const res = await fetch('/api/support/rooms/' + roomId);
            if (!res.ok) return;
            const detail = await res.json();

            noRoomSelected.classList.add('hidden');
            activeRoomPanel.classList.remove('hidden');

            agentMessagesContainer.innerHTML = '';
            renderedMessageIds.clear();
            detail.messages.forEach(appendMessage);
            agentTypingIndicator.textContent = '';
            updateActiveRoomHeader(detail.room);
            subscribeToSelectedRoom(roomId);

            if (detail.room.unreadForAgent > 0) {
                fetch('/api/support/rooms/' + roomId + '/read', { method: 'POST' });
            }
        } catch (err) {
            console.error('Failed to select room', err);
        }
    }

    function subscribeToSelectedRoom(roomId) {
        if (!stompClient || !stompClient.connected) return;

        if (roomSub) roomSub.unsubscribe();
        if (typingSub) typingSub.unsubscribe();

        roomSub = stompClient.subscribe('/topic/room.' + roomId, (frame) => {
            const msg = JSON.parse(frame.body);
            appendMessage(msg);
            if (msg.senderRole === 'CUSTOMER') {
                fetch('/api/support/rooms/' + roomId + '/read', { method: 'POST' });
            }
        });

        typingSub = stompClient.subscribe('/topic/room.' + roomId + '.typing', (frame) => {
            const evt = JSON.parse(frame.body);
            if (evt.senderRole === 'CUSTOMER') {
                if (evt.typing) {
                    agentTypingIndicator.textContent = (evt.senderName || 'Khách hàng') + ' đang nhập...';
                    clearTimeout(remoteTypingClearTimer);
                    remoteTypingClearTimer = setTimeout(() => {
                        agentTypingIndicator.textContent = '';
                    }, 2500);
                } else {
                    agentTypingIndicator.textContent = '';
                }
            }
        });
    }

    function updateActiveRoomHeader(room) {
        activeCustomerName.textContent = room.customerName + (room.customerContact ? ' (' + room.customerContact + ')' : '');
        activeRoomStatus.className = 'status-pill status-' + room.status;
        activeRoomStatus.textContent = room.status;

        let metaText = 'Mã: #' + room.id.substring(0, 8).toUpperCase() + ' • Chủ đề: ' + room.topic;
        if (room.agentName) {
            metaText += ' • Phụ trách: ' + room.agentName;
        }
        if (room.rating) {
            metaText += ' • Đánh giá: ' + room.rating + '/5 ★';
        }
        activeRoomMeta.textContent = metaText;

        const isWaiting = room.status === 'WAITING';
        const isClosed = room.status === 'CLOSED';
        acceptRoomBtn.classList.toggle('hidden', !isWaiting);
        agentCloseRoomBtn.classList.toggle('hidden', isClosed);
        agentInputArea.classList.toggle('hidden', isClosed);
    }

    function appendMessage(msg) {
        if (msg.id != null) {
            if (renderedMessageIds.has(msg.id)) return;
            renderedMessageIds.add(msg.id);
        }

        const row = document.createElement('div');
        if (msg.senderRole === 'SYSTEM') {
            row.className = 'msg-row system';
        } else if (msg.senderRole === 'AGENT') {
            row.className = 'msg-row own agent-own';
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

        agentMessagesContainer.appendChild(row);
        agentMessagesContainer.scrollTop = agentMessagesContainer.scrollHeight;
    }

    function formatTime(isoString) {
        if (!isoString) return '';
        const date = new Date(isoString);
        return date.toLocaleTimeString('vi-VN', { hour: '2-digit', minute: '2-digit' });
    }

    acceptRoomBtn.addEventListener('click', () => {
        if (!selectedRoomId || !stompClient || !stompClient.connected) return;
        stompClient.send('/app/agent.accept/' + selectedRoomId, {}, JSON.stringify({
            agentName: getAgentName()
        }));
    });

    agentCloseRoomBtn.addEventListener('click', () => {
        if (!selectedRoomId || !stompClient || !stompClient.connected) return;
        if (!confirm('Xác nhận kết thúc phiên hỗ trợ này?')) return;
        stompClient.send('/app/chat.close/' + selectedRoomId, {}, JSON.stringify({
            closedBy: getAgentName()
        }));
    });

    aiSuggestBtn.addEventListener('click', async () => {
        if (!selectedRoomId) return;
        aiSuggestBtn.disabled = true;
        const originalText = aiSuggestBtn.textContent;
        aiSuggestBtn.textContent = 'Đang tạo...';
        try {
            const res = await fetch('/api/support/rooms/' + selectedRoomId + '/ai-suggest', {
                method: 'POST'
            });
            if (res.ok) {
                const data = await res.json();
                if (data.suggestion) {
                    agentMessageInput.value = data.suggestion;
                    agentMessageInput.focus();
                }
            }
        } catch (err) {
            console.error('Failed to get AI suggestion', err);
        } finally {
            aiSuggestBtn.textContent = originalText;
            aiSuggestBtn.disabled = false;
        }
    });

    agentSendForm.addEventListener('submit', (e) => {
        e.preventDefault();
        const content = agentMessageInput.value.trim();
        if (!content || !selectedRoomId || !stompClient || !stompClient.connected) return;

        stompClient.send('/app/chat.send/' + selectedRoomId, {}, JSON.stringify({
            senderName: getAgentName(),
            senderRole: 'AGENT',
            content: content
        }));

        sendTyping(false);
        agentMessageInput.value = '';
        agentMessageInput.focus();
    });

    agentMessageInput.addEventListener('input', () => {
        sendTyping(true);
        clearTimeout(typingTimeout);
        typingTimeout = setTimeout(() => sendTyping(false), 1500);
    });

    function sendTyping(isTyping) {
        if (!selectedRoomId || !stompClient || !stompClient.connected) return;
        stompClient.send('/app/chat.typing/' + selectedRoomId, {}, JSON.stringify({
            roomId: selectedRoomId,
            senderName: getAgentName(),
            senderRole: 'AGENT',
            typing: isTyping
        }));
    }

    loadInitialData();
    connectWebSocket();
})();
