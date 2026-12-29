package com.maslonka.pipelinedesk;

import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPanelWithEmptyText;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;

import javax.swing.AbstractAction;
import javax.swing.KeyStroke;
import java.awt.BasicStroke;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** What ran after what: boxes from left to right, joined by lines to the ones they waited for. */
final class PipelineGraph extends JBPanelWithEmptyText {
    /** {@code after} has the ids of the nodes this one waited for. */
    record Node(String id, String name, CiStatus status, String time, Set<String> after) {}

    /**
     * The nodes by their index. A column has the nodes in it and, as {@code -1 - index}, the ones whose line only passes through it,
     * so that no line runs behind a box. {@code after} leaves out what another line already says.
     */
    record Layout(List<List<Integer>> columns, int[] column, List<Set<Integer>> after) {
        static Layout of(List<Node> nodes) {
            int size = nodes.size();
            Map<String, Integer> index = new HashMap<>();
            for (int i = 0; i < size; i++) index.put(nodes.get(i).id(), i);
            List<Set<Integer>> all = nodes.stream().<Set<Integer>>map(it -> it.after().stream().map(index::get).filter(Objects::nonNull)
                .collect(Collectors.toCollection(TreeSet::new))).toList();

            int[] column = new int[size];
            boolean moved = true;
            // The limit only matters for nodes that wait for each other.
            for (int round = 0; moved && round < size; round++) {
                moved = false;
                for (int i = 0; i < size; i++) {
                    for (int before : all.get(i)) {
                        if (column[i] > column[before]) continue;
                        column[i] = column[before] + 1;
                        moved = true;
                    }
                }
            }

            List<Set<Integer>> above = IntStream.range(0, size).<Set<Integer>>mapToObj(_ -> new HashSet<>()).toList();
            List<Set<Integer>> after = IntStream.range(0, size).<Set<Integer>>mapToObj(_ -> new TreeSet<>()).toList();
            for (int i : IntStream.range(0, size).boxed().sorted(Comparator.comparingInt(it -> column[it])).toList()) {
                for (int before : all.get(i)) above.get(i).addAll(above.get(before));
                for (int before : all.get(i)) if (column[before] < column[i] && !above.get(i).contains(before)) after.get(i).add(before);
                above.get(i).addAll(all.get(i));
            }

            List<List<Integer>> columns = new ArrayList<>();
            for (int i = 0; i <= IntStream.of(column).max().orElse(-1); i++) columns.add(new ArrayList<>());
            for (int i = 0; i < size; i++) columns.get(column[i]).add(i);
            for (int i = 0; i < size; i++) {
                int from = i;
                int last = IntStream.range(0, size).filter(it -> after.get(it).contains(from)).map(it -> column[it]).max().orElse(0);
                for (int passed = column[i] + 1; passed < last; passed++) columns.get(passed).add(-1 - i);
            }
            return new Layout(columns, column, after);
        }
    }

    private final Consumer<String> open;
    private final Map<String, Box> boxes = new HashMap<>();
    private List<Node> nodes = List.of();
    private Layout layout = Layout.of(nodes);

    /** {@code open} gets the id of a node after a double-click or Enter. */
    PipelineGraph(Consumer<String> open) {
        super(null);
        this.open = open;
        setBackground(UIUtil.getTableBackground());
        getAccessibleContext().setAccessibleName("Pipeline graph");
    }

    /** {@code empty} is the text when there are no nodes. */
    void show(List<Node> shown, String empty) {
        getEmptyText().setText(empty);
        if (shown.equals(nodes)) return;
        nodes = shown;
        layout = Layout.of(shown);
        // A box that stays keeps the focus.
        Set<String> ids = shown.stream().map(Node::id).collect(Collectors.toSet());
        boxes.entrySet().removeIf(it -> {
            if (ids.contains(it.getKey())) return false;
            remove(it.getValue());
            return true;
        });
        for (Node node : shown) {
            boxes.computeIfAbsent(node.id(), id -> {
                Box box = new Box(id);
                add(box);
                return box;
            }).show(node);
        }
        revalidate();
        repaint();
    }

    private static int gap() {
        return JBUI.scale(40);
    }

    private static int margin() {
        return JBUI.scale(16);
    }

    /** The height of a box with the space below it. */
    private static int step() {
        return JBUI.scale(66);
    }

    private Box box(int node) {
        return boxes.get(nodes.get(node).id());
    }

    private int width(int column) {
        int widest = layout.columns.get(column).stream().filter(it -> it >= 0).mapToInt(it -> box(it).getPreferredSize().width).max().orElse(0);
        return Math.clamp(widest, JBUI.scale(110), JBUI.scale(230));
    }

    private int left(int column) {
        return margin() + IntStream.range(0, column).map(it -> width(it) + gap()).sum();
    }

    private int rows() {
        return layout.columns.stream().mapToInt(List::size).max().orElse(0);
    }

    /** The middle of a place, see {@link Layout}. Short columns are centred. */
    private int middle(int column, int place) {
        List<Integer> places = layout.columns.get(column);
        return margin() + (rows() - places.size()) * step() / 2 + places.indexOf(place) * step() + step() / 2;
    }

    @Override
    public Dimension getPreferredSize() {
        int columns = layout.columns.size();
        return columns == 0 ? super.getPreferredSize() : new Dimension(left(columns) - gap() + margin(), rows() * step() + 2 * margin());
    }

    @Override
    public void doLayout() {
        int height = step() - JBUI.scale(14);
        for (int i = 0; i < nodes.size(); i++) {
            int column = layout.column[i];
            box(i).setBounds(left(column), middle(column, i) - height / 2, width(column), height);
        }
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D paint = (Graphics2D) g.create();
        try {
            GraphicsUtil.setupAAPainting(paint);
            paint.setColor(JBColor.namedColor("Component.borderColor", JBColor.border()));
            paint.setStroke(new BasicStroke(JBUIScale.scale(1.5f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (int i = 0; i < nodes.size(); i++) for (int before : layout.after.get(i)) paint.draw(line(before, i));
        } finally {
            paint.dispose();
        }
    }

    private Path2D line(int from, int to) {
        Path2D line = new Path2D.Float();
        int y = middle(layout.column[from], from);
        line.moveTo(left(layout.column[from]) + width(layout.column[from]), y);
        for (int column = layout.column[from] + 1; column <= layout.column[to]; column++) {
            boolean end = column == layout.column[to];
            int left = left(column);
            line.lineTo(left - gap() / 2f, y);
            y = middle(column, end ? to : -1 - from);
            line.lineTo(left - gap() / 2f, y);
            line.lineTo(end ? left : left + width(column), y);
        }
        return line;
    }

    /** The state and the name above the time, in a frame of the colour of the state. */
    private final class Box extends BorderLayoutPanel {
        private final JBLabel name = new JBLabel();
        private final JBLabel time = new JBLabel();
        private Node node;

        Box(String id) {
            setOpaque(false);
            setFocusable(true);
            setBorder(JBUI.Borders.empty(7, 10));
            time.setFont(JBUI.Fonts.smallFont());
            time.setForeground(UIUtil.getContextHelpForeground());
            time.setBorder(JBUI.Borders.emptyLeft(20));
            addToTop(name);
            addToBottom(time);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();
                }
            });
            addFocusListener(new FocusListener() {
                @Override
                public void focusGained(FocusEvent e) {
                    scrollRectToVisible(new Rectangle(getSize()));
                    repaint();
                }

                @Override
                public void focusLost(FocusEvent e) {
                    repaint();
                }
            });
            Ui.onDoubleClick(this, () -> open.accept(id));
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open");
            getActionMap().put("open", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    open.accept(id);
                }
            });
        }

        void show(Node shown) {
            if (shown.equals(node)) return;
            node = shown;
            name.setIcon(shown.status().icon());
            // Text from the server must not be read as HTML.
            name.putClientProperty("html.disable", true);
            name.setText(shown.name());
            time.setText(shown.time().isEmpty() ? shown.status().text : shown.time());
            String text = shown.name() + ": " + shown.status().text + (shown.time().isEmpty() ? "" : ", " + shown.time());
            setToolTipText(StringUtil.escapeXmlEntities(text) + ". Double-click opens the log.");
            getAccessibleContext().setAccessibleName(text);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D paint = (Graphics2D) g.create();
            try {
                GraphicsUtil.setupAAPainting(paint);
                int arc = JBUI.scale(8);
                int line = JBUI.scale(isFocusOwner() ? 2 : 1);
                paint.setColor(UIUtil.getPanelBackground());
                paint.fillRoundRect(line / 2, line / 2, getWidth() - line, getHeight() - line, arc, arc);
                paint.setColor(isFocusOwner() ? JBUI.CurrentTheme.Focus.focusColor() : node.status().color());
                paint.setStroke(new BasicStroke(line));
                paint.drawRoundRect(line / 2, line / 2, getWidth() - line, getHeight() - line, arc, arc);
            } finally {
                paint.dispose();
            }
        }
    }
}
