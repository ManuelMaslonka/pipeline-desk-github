package com.maslonka.pipelinedesk;

import com.intellij.openapi.util.IconLoader;

import javax.swing.Icon;
import java.awt.Color;

enum CiStatus {
    QUEUED("Queued"),
    RUNNING("Running"),
    SUCCESS("Success"),
    FAILED("Failed"),
    CANCELLED("Cancelled"),
    SKIPPED("Skipped"),
    ACTION_REQUIRED("Action required");

    final String text;

    CiStatus(String text) {
        this.text = text;
    }

    boolean active() {
        return this == QUEUED || this == RUNNING;
    }

    Color color() {
        return switch (this) {
            case SUCCESS -> Look.GREEN;
            case QUEUED, ACTION_REQUIRED -> Look.AMBER;
            case FAILED -> Look.RED;
            case RUNNING -> Look.ACCENT;
            case CANCELLED, SKIPPED -> Look.GRAY;
        };
    }

    Icon icon() {
        return switch (this) {
            case QUEUED -> icon("queued");
            case RUNNING -> Look.RUNNING;
            case SUCCESS -> icon("success");
            case FAILED -> icon("failed");
            case CANCELLED -> icon("aborted");
            case SKIPPED -> icon("skipped");
            case ACTION_REQUIRED -> icon("waiting");
        };
    }

    /** The same pictures as in Pipeline Desk for Jenkins. */
    private static Icon icon(String name) {
        return IconLoader.getIcon("/icons/status/" + name + ".svg", CiStatus.class);
    }
}
