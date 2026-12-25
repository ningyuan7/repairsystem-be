package com.gaofeng.repair.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 管理浏览器 SSE 连接、单调递增事件 ID、最近 200 条断线回放缓冲，以及会话撤销/关闭即时断流。
 */
@Component
@RequiredArgsConstructor
public class AgentSseHub {

    private static final int MAX_BUFFER = 200;
    private static final long SSE_TIMEOUT_MS = 10 * 60 * 1000L;
    private static final Duration BUFFER_TTL = Duration.ofHours(2);

    private final ObjectMapper json;
    private final StringRedisTemplate redis;

    private final Map<String, CopyOnWriteArrayList<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> seqMap = new ConcurrentHashMap<>();
    private final Map<String, Deque<BufferedEvent>> localBuffer = new ConcurrentHashMap<>();

    public record BufferedEvent(long id, String event, String dataJson) {}

    public SseEmitter subscribe(String sessionId, String lastEventId) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        emitters.computeIfAbsent(sessionId, k -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable cleanup = () -> {
            List<SseEmitter> list = emitters.get(sessionId);
            if (list != null) {
                list.remove(emitter);
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        long afterId = parseEventId(lastEventId);
        if (afterId > 0) {
            for (BufferedEvent ev : loadBufferedEvents(sessionId)) {
                if (ev.id() > afterId) {
                    sendToEmitter(emitter, ev);
                }
            }
        }
        return emitter;
    }

    public long publish(String sessionId, String eventType, Object payload) {
        long id = seqMap.computeIfAbsent(sessionId, k -> new AtomicLong(0)).incrementAndGet();
        String dataJson;
        try {
            dataJson = (payload instanceof String s) ? s : json.writeValueAsString(payload);
        } catch (Exception ex) {
            dataJson = "{}";
        }
        BufferedEvent ev = new BufferedEvent(id, eventType, dataJson);
        appendBuffer(sessionId, ev);

        List<SseEmitter> list = emitters.get(sessionId);
        if (list != null) {
            for (SseEmitter emitter : list) {
                if (!sendToEmitter(emitter, ev)) {
                    list.remove(emitter);
                }
            }
        }
        return id;
    }

    public void disconnectSession(String sessionId) {
        List<SseEmitter> list = emitters.remove(sessionId);
        if (list != null) {
            for (SseEmitter emitter : list) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private boolean sendToEmitter(SseEmitter emitter, BufferedEvent ev) {
        try {
            emitter.send(SseEmitter.event()
                    .id(Long.toString(ev.id()))
                    .name(ev.event())
                    .data(ev.dataJson()));
            return true;
        } catch (IOException | IllegalStateException ex) {
            try {
                emitter.complete();
            } catch (Exception ignored) {
            }
            return false;
        }
    }

    private void appendBuffer(String sessionId, BufferedEvent ev) {
        Deque<BufferedEvent> dq = localBuffer.computeIfAbsent(sessionId, k -> new ArrayDeque<>());
        synchronized (dq) {
            dq.addLast(ev);
            while (dq.size() > MAX_BUFFER) {
                dq.removeFirst();
            }
        }
        try {
            String key = redisKey(sessionId);
            redis.opsForList().rightPush(key, json.writeValueAsString(ev));
            redis.opsForList().trim(key, -MAX_BUFFER, -1);
            redis.expire(key, BUFFER_TTL);
        } catch (Exception ignored) {
            // Redis 不可用时降级使用进程内缓冲，不阻塞主流程
        }
    }

    private List<BufferedEvent> loadBufferedEvents(String sessionId) {
        try {
            List<String> raw = redis.opsForList().range(redisKey(sessionId), 0, -1);
            if (raw != null && !raw.isEmpty()) {
                List<BufferedEvent> out = new ArrayList<>(raw.size());
                for (String item : raw) {
                    out.add(json.readValue(item, BufferedEvent.class));
                }
                return out;
            }
        } catch (Exception ignored) {
        }
        Deque<BufferedEvent> dq = localBuffer.get(sessionId);
        if (dq == null) {
            return List.of();
        }
        synchronized (dq) {
            return new ArrayList<>(dq);
        }
    }

    private static String redisKey(String sessionId) {
        return "repair:agent:sse:" + sessionId;
    }

    private static long parseEventId(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }
}
