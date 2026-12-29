package com.maslonka.pipelinedesk;

import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.PopupMenuListenerAdapter;
import org.jetbrains.annotations.NotNull;

import javax.swing.JList;
import javax.swing.event.PopupMenuEvent;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** A drop-down that shows the chosen value, or {@code name} when it does not filter. */
final class FilterBox<T> extends ComboBox<T> {
    private final Supplier<List<T>> values;
    private boolean updating;

    /** {@code values} is asked every time the list opens. */
    FilterBox(String name, Supplier<List<T>> values, Function<T, String> text, Runnable changed) {
        this.values = values;
        setRenderer(new ColoredListCellRenderer<>() {
            @Override
            protected void customizeCellRenderer(@NotNull JList<? extends T> list, T value, int index, boolean selected, boolean hasFocus) {
                append(value == null ? name : text.apply(value));
            }
        });
        getAccessibleContext().setAccessibleName(name);
        fill(null);
        addPopupMenuListener(new PopupMenuListenerAdapter() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                fill(value());
            }
        });
        addActionListener(_ -> {
            if (!updating) changed.run();
        });
    }

    /** Null shows everything. */
    T value() {
        return getItem();
    }

    /** Does not tell that it changed. */
    void value(T value) {
        fill(value);
    }

    private void fill(T value) {
        updating = true;
        removeAllItems();
        addItem(null);
        List<T> found = values.get();
        found.forEach(this::addItem);
        if (value != null && !found.contains(value)) addItem(value);
        setSelectedItem(value);
        updating = false;
    }
}
