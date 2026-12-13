package com.trainbooking.assistant.security;

import com.trainbooking.assistant.knowledge.service.KnowledgeIndex;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ProviderInputTest {
    private final ProviderInput input = new ProviderInput(new KnowledgeIndex());

    ProviderInputTest() throws Exception {}

    @Test
    void blocksCredentialsAndLuhnNumbers() {
        assertThat(input.blocked("Password: example")).isTrue();
        assertThat(input.blocked("\u0643\u0644\u0645\u0629 \u0627\u0644\u0645\u0631\u0648\u0631 example")).isTrue();
        assertThat(input.blocked("4242 4242 4242 4242")).isTrue();
        assertThat(input.blocked("abcdefghijklmnopqrstuvwxyz012345")).isTrue();
        assertThat(input.blocked("Trip on 2027-01-01")).isFalse();
    }

    @Test
    void stripsIdentityBeforeEgress() {
        assertThat(input.clean("I am Jane Doe jane@example.invalid +20 112 345 6789. Find train on 2027-01-01", "Jane Doe"))
                .containsIgnoringCase("find train").contains("2027-01-01").doesNotContain("jane", "doe", "example", "6789");
    }

    @Test
    void preservesUnfamiliarConversationalWords() {
        assertThat(input.clean("Could you suggest a scenic overnight journey?", ""))
                .contains("scenic overnight journey");
    }

    @Test
    void checksWholeNumericValuesAndRejectsLinks() {
        assertThat(input.grounded("The hold lasts 300 seconds.", "300 seconds")).isTrue();
        assertThat(input.grounded("The hold lasts 30 seconds.", "300 seconds")).isFalse();
        assertThat(input.grounded("Departure at 10:00.", "10:01")).isFalse();
        assertThat(input.grounded("Fare: 20.00 EGP.", "200.00")).isFalse();
        assertThat(input.grounded("The fare is 300 EGP.", "The hold lasts 300 seconds.")).isFalse();
        assertThat(input.grounded("Click https://example.invalid.", "https://example.invalid")).isFalse();
    }
}
