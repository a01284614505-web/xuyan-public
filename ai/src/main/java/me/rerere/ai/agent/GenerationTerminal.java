package me.rerere.ai.agent;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Per provider attempt. EOF never substitutes for the terminal event. */
final class GenerationTerminal {
    private final Set<String> pending = new HashSet<>();
    private boolean finished;

    void start(String id) {
        if (!pending.add(id)) throw new IllegalStateException("Repeated tool start");
    }

    void delta(String id) {
        if (!pending.contains(id)) throw new IllegalStateException("Tool delta outside call");
    }

    void end(String id) {
        if (!pending.remove(id)) throw new IllegalStateException("Tool end outside call");
    }

    void beforeChunk() {
        if (finished) throw new IllegalStateException("Unexpected data after generation ended");
    }

    void finish(String reason, boolean hasTool) {
        beforeChunk();
        if (!pending.isEmpty()) throw new IllegalStateException("Interrupted tool call");
        String value = reason == null ? "" : reason.trim().toLowerCase(Locale.ROOT);
        switch (value) {
            case "tool_calls":
            case "tool_use":
            case "function_call":
            case "requires_action":
                if (!hasTool) throw new IllegalStateException("Missing tool call");
                break;
            case "stop":
            case "end_turn":
            case "stop_sequence":
            case "completed":
                break;
            default:
                throw new IllegalStateException("Generation incomplete or interrupted");
        }
        finished = true;
    }

    void requireFinished() {
        if (!finished) throw new IllegalStateException("Stream closed before completion");
    }
}
