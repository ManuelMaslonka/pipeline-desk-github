package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.JBColor;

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
            case SUCCESS -> new JBColor(0x5FB865, 0x57965C);
            case ACTION_REQUIRED -> new JBColor(0xE8A33D, 0xC29E4A);
            case FAILED -> new JBColor(0xE55765, 0xDB5C5C);
            case RUNNING -> new JBColor(0x4682FA, 0x548AF7);
            case QUEUED, CANCELLED, SKIPPED -> new JBColor(0xA8ADBD, 0x6F737A);
        };
    }

    Icon icon() {
        return switch (this) {
            case QUEUED -> AllIcons.RunConfigurations.TestNotRan;
            case RUNNING -> AnimatedIcon.Default.INSTANCE;
            case SUCCESS -> AllIcons.RunConfigurations.TestPassed;
            case FAILED -> AllIcons.RunConfigurations.TestError;
            case CANCELLED -> AllIcons.RunConfigurations.TestTerminated;
            case SKIPPED -> AllIcons.RunConfigurations.TestIgnored;
            case ACTION_REQUIRED -> AllIcons.General.Warning;
        };
    }
}
