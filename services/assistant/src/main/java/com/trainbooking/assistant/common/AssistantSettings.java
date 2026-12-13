package com.trainbooking.assistant.common;

import java.net.URI;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class AssistantSettings {
    private final Environment env;

    public AssistantSettings(Environment env) { this.env = env; }

    public String value(String name, String fallback) { return env.getProperty(name, fallback).strip(); }
    public int positive(String name, int fallback) { return Math.max(1, env.getProperty(name, Integer.class, fallback)); }
    public String model() { return value("ASSISTANT_MODEL", ""); }
    public String key() { return value("ASSISTANT_API_KEY", ""); }
    public String base() { return value("ASSISTANT_BASE_URL", "").replaceFirst("/+$", ""); }
    public boolean nvidia() { return base().equals("https://integrate.api.nvidia.com/v1"); }
    public boolean available() {
        return (nvidia() || base().equals("https://api.x.ai/v1")) && !model().isBlank()
                && !key().isBlank() && !key().equals("replace-me");
    }
    public URI gateway() { return URI.create(value("ASSISTANT_GATEWAY_URL", "http://localhost:8080")); }
}
