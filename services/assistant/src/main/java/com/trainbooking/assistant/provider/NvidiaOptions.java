package com.trainbooking.assistant.provider;

import com.trainbooking.assistant.common.AssistantSettings;
import tools.jackson.databind.node.ObjectNode;

final class NvidiaOptions {
    private NvidiaOptions() {}

    // The SDK's extra_body fields are top-level properties on the HTTP request.
    static void apply(ObjectNode body, AssistantSettings settings) {
        body.putObject("chat_template_kwargs").put("enable_thinking",
                Boolean.parseBoolean(settings.value("ASSISTANT_NVIDIA_THINKING", "false")));
        body.put("reasoning_budget", Math.min(512, settings.positive("ASSISTANT_NVIDIA_REASONING_BUDGET", 256)));
        body.put("temperature", decimal(settings, "ASSISTANT_NVIDIA_TEMPERATURE", 1, 0));
        body.put("top_p", decimal(settings, "ASSISTANT_NVIDIA_TOP_P", 0.95, 0.01));
        body.put("max_tokens", 768);
        // The last chunk then carries the real token counts, which replace the worst-case reservation in the daily budget.
        body.putObject("stream_options").put("include_usage", true);
    }

    private static double decimal(AssistantSettings settings, String field, double fallback, double min) {
        double value = Double.parseDouble(settings.value(field, Double.toString(fallback)));
        return Double.isFinite(value) ? Math.max(min, Math.min(1, value)) : fallback;
    }
}
