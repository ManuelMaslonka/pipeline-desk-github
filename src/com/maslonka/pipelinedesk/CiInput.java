package com.maslonka.pipelinedesk;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** {@code variable} marks a GitLab CI/CD variable, as opposed to a typed pipeline input. {@code defaultValue} may be null. */
record CiInput(String name, InputType type, String description, String defaultValue, boolean required, List<String> options, boolean variable) {
    static CiInput variable(String name) {
        return new CiInput(name, InputType.STRING, "", null, false, List.of(), true);
    }

    CiInput with(InputType type, List<String> options) {
        return new CiInput(name, type, description, defaultValue, required, options, variable);
    }

    /** Values worth sending: blanks without a default and untouched GitLab variables are left to the server. */
    static Map<CiInput, String> toSend(Map<CiInput, String> values) {
        Map<CiInput, String> result = new LinkedHashMap<>(values);
        result.entrySet().removeIf(it -> {
            CiInput input = it.getKey();
            return it.getValue().isEmpty() && input.defaultValue == null || input.variable && it.getValue().equals(input.defaultValue);
        });
        return result;
    }
}
