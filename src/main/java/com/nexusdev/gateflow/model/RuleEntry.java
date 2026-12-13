package com.nexusdev.gateflow.model;

public record RuleEntry(
        String id,
        String title,
        String body
) {
    public RuleEntry {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("RuleEntry id cannot be blank.");
        }
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("RuleEntry title cannot be blank for rule: " + id);
        }
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("RuleEntry body cannot be blank for rule: " + id);
        }
    }
}