package com.trainbooking.assistant.common;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class AssistantLimits {
    private static final long DAY_MS = 86_400_000;
    private static final int SUBJECT_CAP = 2_000;
    private final Clock clock;
    private final AssistantSettings settings;
    private final Map<String, Usage> users = new HashMap<>();
    private final Usage shared = new Usage();
    private int active;

    private static class Usage {
        final ArrayDeque<Long> minute = new ArrayDeque<>();
        long day = -1;
        int count;
        int tokens;
        boolean active;

        void expire(long now) {
            while (!minute.isEmpty() && minute.peek() <= now - 60_000) minute.remove();
            if (day != now / DAY_MS) {
                day = now / DAY_MS;
                count = 0;
                tokens = 0;
            }
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AssistantLimits(AssistantSettings settings) { this(settings, Clock.systemUTC()); }

    AssistantLimits(AssistantSettings settings, Clock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    public synchronized boolean start(String subject) {
        long now = clock.millis();
        if (active >= 4) return false;
        if (!users.containsKey(subject) && users.size() >= SUBJECT_CAP) {
            users.values().removeIf(u -> {
                u.expire(now);
                return !u.active && u.count == 0 && u.minute.isEmpty();
            });
            if (users.size() >= SUBJECT_CAP) return false;
        }
        Usage u = users.computeIfAbsent(subject, ignored -> new Usage());
        u.expire(now);
        if (u.active || u.minute.size() >= settings.positive("ASSISTANT_MESSAGES_PER_MINUTE", 6)
                || u.count >= settings.positive("ASSISTANT_MESSAGES_PER_DAY", 60)) return false;
        u.active = true;
        u.minute.add(now);
        u.count++;
        active++;
        return true;
    }

    public synchronized void end(String subject) {
        Usage u = users.get(subject);
        if (u != null && u.active) {
            u.active = false;
            active--;
        }
    }

    public synchronized long reserve(int tokens) {
        long now = clock.millis();
        shared.expire(now);
        if (shared.minute.size() >= settings.positive("ASSISTANT_PROVIDER_CALLS_PER_MINUTE", 12)
                || shared.count >= settings.positive("ASSISTANT_PROVIDER_CALLS_PER_DAY", 300)
                || shared.tokens + (long) tokens > settings.positive("ASSISTANT_TOKEN_BUDGET_PER_DAY", 250_000)) return -1;
        shared.minute.add(now);
        shared.count++;
        shared.tokens += tokens;
        return shared.day;
    }

    public synchronized void reconcile(long day, int reserved, int actual) {
        if (day == shared.day && actual > 0) {
            shared.tokens = (int) Math.min(Integer.MAX_VALUE, shared.tokens + (long) actual - reserved);
        }
    }
}
