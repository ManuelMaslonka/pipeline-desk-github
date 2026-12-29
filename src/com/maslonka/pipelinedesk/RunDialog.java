package com.maslonka.pipelinedesk;

import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import java.awt.BorderLayout;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** The branch and the parameters of a workflow that is started by hand. */
final class RunDialog extends DialogWrapper {
    private record Field(CiInput input, JComponent component, Supplier<String> value) {}

    private static final Pattern VARIABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final CiClient client;
    private final CiWorkflow workflow;
    private final Loader loader;
    private final ComboBox<String> branch;
    private final BorderLayoutPanel content = new BorderLayoutPanel();
    private final JBTextArea variables = new JBTextArea(3, 40);
    private List<Field> fields = List.of();
    private String loadedBranch;
    private long lastKnownRun;
    private boolean sending;

    RunDialog(Project project, CiRepository repository, CiWorkflow workflow) {
        super(project);
        client = repository.client;
        this.workflow = workflow;
        loader = new Loader(project, ModalityState.any());
        branch = new ComboBox<>(repository.branches().toArray(String[]::new));
        branch.setEditable(true);
        branch.setSelectedItem(repository.preferredBranch());
        content.setPreferredSize(JBUI.size(520, 380));
        setTitle("Run " + workflow.name());
        setOKButtonText("Run");
        init();
        branch.addActionListener(_ -> {
            if (!branchName().equals(loadedBranch)) loadForm();
        });
        loadForm();
    }

    /** The newest run of the workflow right before this start. */
    long lastKnownRun() {
        return lastKnownRun;
    }

    /** Reads {@code KEY=value} lines; an invalid line is reported instead of being dropped. */
    static Map<CiInput, String> parseVariables(String text) throws CiException {
        Map<CiInput, String> result = new LinkedHashMap<>();
        for (String line : text.lines().filter(it -> !it.isBlank()).toList()) {
            int split = line.indexOf('=');
            String key = split < 0 ? "" : line.substring(0, split).trim();
            if (!VARIABLE.matcher(key).matches()) throw new CiException("Write each variable as KEY=value: " + line);
            result.put(CiInput.variable(key), line.substring(split + 1).trim());
        }
        return result;
    }

    /** What is wrong with the value, null when it can be sent. */
    static String problem(CiInput input, String value) {
        if (value.isEmpty()) return input.required() ? "Enter a value for " + input.name() : null;
        try {
            if (input.type() == InputType.NUMBER) new BigDecimal(value);
        } catch (NumberFormatException _) {
            return "Enter a number";
        }
        return input.type() != InputType.ARRAY || isArray(value) ? null : "Enter a JSON array, for example [\"a\", \"b\"]";
    }

    private static boolean isArray(String value) {
        try {
            return JsonParser.parseString(value).isJsonArray();
        } catch (JsonParseException _) {
            return false;
        }
    }

    @Override
    protected String getDimensionServiceKey() {
        return "PipelineDesk.RunDialog";
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return branch;
    }

    @Override
    protected JComponent createCenterPanel() {
        return content;
    }

    private String branchName() {
        Object item = branch.getEditor().getItem();
        return item == null ? "" : item.toString().trim();
    }

    private void loadForm() {
        String ref = branchName();
        Map<CiInput, String> previous = new LinkedHashMap<>();
        for (Field field : fields) {
            String value = field.value().get();
            if (!value.equals(initialValue(field.input()))) previous.put(field.input(), value);
        }
        loadedBranch = ref;
        loader.cancel();
        setOKActionEnabled(false);
        setErrorText(null);
        if (ref.isEmpty()) {
            showForm("Select a branch to see the parameters.", List.of());
            return;
        }
        showForm("Loading parameters…", List.of());
        loader.load(() -> client.form(workflow, ref), form -> {
            // Values typed for another branch survive when the parameter is still the same.
            fields = form.inputs().stream().map(it -> field(it, previous.getOrDefault(it, initialValue(it)))).toList();
            showForm(form.note() != null ? form.note() : fields.isEmpty() ? "This workflow has no parameters." : null, fields);
            setOKActionEnabled(true);
        }, e -> {
            fields = List.of();
            showForm(null, fields);
            setErrorText(e.getMessage());
            // Selecting the same branch again retries.
            loadedBranch = null;
        });
    }

    /** {@code note} may be null. Everything shares one grid, so the fields line up; the branch and the variables survive the rebuild. */
    private void showForm(String note, List<Field> shown) {
        boolean branchFocused = branch.getEditor().getEditorComponent().isFocusOwner();
        FormBuilder form = FormBuilder.createFormBuilder().addLabeledComponent("Branch or tag:", branch);
        comment(form, "The workflow file and the code are taken from this branch.");
        if (note != null) comment(form, note);
        for (Field field : shown) {
            CiInput input = field.input();
            if (field.component() instanceof JBCheckBox) form.addComponentToRightColumn(field.component());
            else form.addLabeledComponent(input.name() + (input.required() ? " *:" : ":"), field.component());
            if (!input.description().isEmpty()) comment(form, input.description());
        }
        if (client.acceptsVariables()) {
            form.addLabeledComponent("More variables:", new JBScrollPane(variables));
            comment(form, "One per line: KEY=value");
        }
        JBScrollPane scroll = new JBScrollPane(new BorderLayoutPanel().addToTop(form.getPanel()));
        scroll.setBorder(JBUI.Borders.empty());
        content.removeAll();
        content.add(scroll, BorderLayout.CENTER);
        content.revalidate();
        content.repaint();
        if (branchFocused) branch.requestFocusInWindow();
    }

    private static void comment(FormBuilder form, String text) {
        form.addComponentToRightColumn(new JBLabel(Ui.html(text), UIUtil.ComponentStyle.SMALL, UIUtil.FontColor.BRIGHTER), 1);
    }

    private static String initialValue(CiInput input) {
        if (input.defaultValue() != null) return input.defaultValue();
        return switch (input.type()) {
            case BOOLEAN -> "false";
            case CHOICE -> input.options().isEmpty() ? "" : input.options().getFirst();
            default -> "";
        };
    }

    private static Field field(CiInput input, String value) {
        return switch (input.type()) {
            case BOOLEAN -> {
                JBCheckBox box = new JBCheckBox(input.name(), Boolean.parseBoolean(value));
                yield new Field(input, box, () -> String.valueOf(box.isSelected()));
            }
            case CHOICE -> {
                ComboBox<String> box = new ComboBox<>(input.options().toArray(String[]::new));
                box.setSelectedItem(value);
                yield new Field(input, box, () -> box.getSelectedItem() instanceof String selected ? selected : "");
            }
            default -> {
                JBTextField text = new JBTextField(value);
                yield new Field(input, text, () -> text.getText().trim());
            }
        };
    }

    @Override
    protected @NotNull List<ValidationInfo> doValidateAll() {
        List<ValidationInfo> problems = new ArrayList<>();
        for (Field field : fields) {
            String problem = problem(field.input(), field.value().get());
            if (problem != null) problems.add(new ValidationInfo(problem, field.component()));
        }
        try {
            parseVariables(variables.getText());
        } catch (CiException e) {
            problems.add(new ValidationInfo(e.getMessage(), variables));
        }
        return problems;
    }

    /** Closes only after the server accepted the run, so a refused one keeps everything that was filled in. */
    @Override
    protected void doOKAction() {
        String ref = branchName();
        if (!ref.equals(loadedBranch)) {
            loadForm();
            return;
        }
        Map<CiInput, String> values = new LinkedHashMap<>();
        for (Field field : fields) values.put(field.input(), field.value().get());
        try {
            values.putAll(parseVariables(variables.getText()));
        } catch (CiException e) {
            setErrorText(e.getMessage(), variables);
            return;
        }
        setOKActionEnabled(false);
        setErrorText(null);
        sending = true;
        loader.load(() -> {
            long newest = client.runs(new RunFilter(workflow, null, null), 1).stream().mapToLong(CiRun::id).max().orElse(0);
            client.trigger(workflow, ref, values);
            return newest;
        }, newest -> {
            sending = false;
            lastKnownRun = newest;
            close(OK_EXIT_CODE);
        }, e -> {
            sending = false;
            setErrorText(e.getMessage());
            setOKActionEnabled(true);
        });
    }

    /** The request may already be on its way, so the dialog waits for its answer. */
    @Override
    public void doCancelAction() {
        if (!sending) super.doCancelAction();
    }

    @Override
    protected void dispose() {
        loader.cancel();
        super.dispose();
    }
}
