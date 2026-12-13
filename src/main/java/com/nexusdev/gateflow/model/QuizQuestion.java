package com.nexusdev.gateflow.model;

import java.util.List;

public record QuizQuestion(
        String id,
        String prompt,
        List<String> options,
        int correctIndex
) {
    public QuizQuestion {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("QuizQuestion id cannot be blank.");
        }
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("QuizQuestion prompt cannot be blank for question: " + id);
        }
        if (options == null || options.size() < 2) {
            throw new IllegalArgumentException("QuizQuestion must have at least 2 options: " + id);
        }
        options = List.copyOf(options);
        if (correctIndex < 0 || correctIndex >= options.size()) {
            throw new IllegalArgumentException("QuizQuestion correctIndex out of range for question: " + id);
        }
    }
}