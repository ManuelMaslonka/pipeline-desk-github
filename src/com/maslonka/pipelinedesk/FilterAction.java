package com.maslonka.pipelinedesk;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.ex.ComboBoxAction;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbAwareAction;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import javax.swing.JComponent;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** A drop-down such as "Branch: main", the way the Git log filters commits. */
final class FilterAction<T> extends ComboBoxAction implements DumbAware {
    private final String name;
    private final Supplier<List<T>> values;
    private final Function<T, String> text;
    private final Function<T, Icon> icon;
    private final Runnable changed;
    /** Null shows everything. */
    T value;

    FilterAction(String name, Supplier<List<T>> values, Function<T, String> text, Function<T, Icon> icon, Runnable changed) {
        this.name = name;
        this.values = values;
        this.text = text;
        this.icon = icon;
        this.changed = changed;
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.EDT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setText(value == null ? name : name + ": " + text.apply(value), false);
    }

    @Override
    protected @NotNull DefaultActionGroup createPopupActionGroup(@NotNull JComponent button, @NotNull DataContext context) {
        DefaultActionGroup group = new DefaultActionGroup(choice("All", null, null));
        for (T each : values.get()) group.add(choice(text.apply(each), icon.apply(each), each));
        return group;
    }

    private AnAction choice(String label, Icon icon, T choice) {
        AnAction action = new DumbAwareAction() {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                value = choice;
                changed.run();
            }
        };
        // Branch names may contain underscores, which are mnemonics in action texts.
        action.getTemplatePresentation().setText(label, false);
        action.getTemplatePresentation().setIcon(icon);
        return action;
    }
}
