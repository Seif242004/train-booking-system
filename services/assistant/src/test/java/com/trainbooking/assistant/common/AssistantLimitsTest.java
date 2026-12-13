package com.trainbooking.assistant.common;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.assertThat;

class AssistantLimitsTest {
    @Test
    void appliesSubjectAndSharedBudgets() {
        var env = new MockEnvironment().withProperty("ASSISTANT_MESSAGES_PER_MINUTE", "1")
                .withProperty("ASSISTANT_TOKEN_BUDGET_PER_DAY", "100");
        var limits = new AssistantLimits(new AssistantSettings(env));
        assertThat(limits.start("one")).isTrue();
        assertThat(limits.start("one")).isFalse();
        limits.end("one");
        assertThat(limits.start("one")).isFalse();
        assertThat(limits.start("two")).isTrue();
        long day = limits.reserve(70);
        assertThat(day).isNotNegative();
        assertThat(limits.reserve(31)).isNegative();
        limits.reconcile(day, 70, 30);
        assertThat(limits.reserve(70)).isEqualTo(day);
    }

    @Test
    void countsOnlyOneActiveTurnAndReleasesCapacity() {
        var limits = new AssistantLimits(new AssistantSettings(new MockEnvironment()),
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        for (int i = 0; i < 4; i++) assertThat(limits.start("subject" + i)).isTrue();
        assertThat(limits.start("fifth")).isFalse();
        limits.end("subject0");
        assertThat(limits.start("fifth")).isTrue();
    }
}
