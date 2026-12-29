package com.maslonka.pipelinedesk;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.List;
import java.util.stream.StreamSupport;

/** Reads answers in which a value can be missing. */
final class Json {
    private Json() {}

    static String text(JsonElement value) {
        return value.isJsonPrimitive() ? value.getAsString() : value.toString();
    }

    /** Null when it is missing. */
    static String string(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value == null || value.isJsonNull() ? null : text(value);
    }

    static String string(JsonObject object, String name, String missing) {
        String value = string(object, name);
        return value == null ? missing : value;
    }

    /** Null when it is missing. */
    static Instant instant(JsonObject object, String name) {
        String value = string(object, name);
        return value == null ? null : Instant.parse(value);
    }

    static List<JsonObject> objects(JsonElement array) {
        return elements(array).stream().map(JsonElement::getAsJsonObject).toList();
    }

    /** Empty when it is missing. */
    static List<JsonElement> elements(JsonElement array) {
        return array == null || array.isJsonNull() ? List.of() : StreamSupport.stream(array.getAsJsonArray().spliterator(), false).toList();
    }
}
