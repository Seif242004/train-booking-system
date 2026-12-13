package com.trainbooking.assistant.proposal.model;

import java.util.Set;

public enum PassengerAction {
    PICK_SEAT("propose_pick", Set.of("tripId", "fromStop", "toStop", "seatId")),
    PICK_STANDING("propose_standing", Set.of("tripId", "fromStop", "toStop", "coachId", "qty")),
    RELEASE_ALL("propose_release", Set.of("bookingId")),
    RELEASE_SEAT("propose_release_seat", Set.of("bookingId", "seatId")),
    RELEASE_STANDING("propose_release_standing", Set.of("bookingId", "coachId", "qty")),
    CANCEL("propose_cancel", Set.of("bookingId")),
    EMAIL("propose_email_ticket", Set.of("bookingId"));

    private final String tool;
    private final Set<String> fields;
    PassengerAction(String tool, Set<String> fields) { this.tool = tool; this.fields = fields; }
    public String tool() { return tool; }
    public Set<String> fields() { return fields; }
    public boolean pick() { return this == PICK_SEAT || this == PICK_STANDING; }
    public static PassengerAction of(String tool) {
        for (var action : values()) if (action.tool.equals(tool)) return action;
        throw new IllegalArgumentException("unknown_action");
    }
}
