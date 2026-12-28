package com.maslonka.cirunner

import com.google.gson.JsonParser
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

private val VARIABLE = Regex("[A-Za-z_][A-Za-z0-9_]*")

/** Reads `KEY=value` lines; an invalid line is reported instead of being dropped. */
internal fun parseVariables(text: String): Map<CiInput, String> = text.lines().filter { it.isNotBlank() }.associate {
    val key = it.substringBefore('=').trim()
    if ('=' !in it || !VARIABLE.matches(key)) throw CiException("Write each variable as KEY=value: $it")
    CiInput(key, variable = true) to it.substringAfter('=').trim()
}

internal fun validate(input: CiInput, value: String): String? = when {
    value.isEmpty() -> if (input.required) "Enter a value for ${input.name}" else null
    input.type == InputType.NUMBER && value.toBigDecimalOrNull() == null -> "Enter a number"
    input.type == InputType.ARRAY && runCatching { JsonParser.parseString(value).isJsonArray }.getOrDefault(false).not() ->
        "Enter a JSON array, for example [\"a\", \"b\"]"
    else -> null
}

class RunDialog(
    project: Project,
    private val scope: CoroutineScope,
    repository: CiRepository,
    private val workflow: CiWorkflow,
) : DialogWrapper(project) {
    private class Field(val input: CiInput, val component: JComponent, val value: () -> String)

    private val client = repository.client!!
    private val branch = ComboBox(repository.branches().toTypedArray()).apply {
        isEditable = true
        selectedItem = repository.preferredBranch()
    }
    private val content = JPanel(BorderLayout()).apply { preferredSize = JBUI.size(520, 380) }
    private val variables = JBTextArea(3, 40)
    private var fields = emptyList<Field>()
    private var loadedBranch: String? = null
    private var job: Job? = null

    /** Newest run of the workflow right before this start. */
    var lastKnownRun = 0L
        private set
    private val ui = Dispatchers.EDT + ModalityState.any().asContextElement()

    init {
        title = "Run ${workflow.name}"
        setOKButtonText("Run")
        init()
        branch.addActionListener { if (branchName() != loadedBranch) loadForm() }
        loadForm()
    }

    override fun getDimensionServiceKey() = "CiRunner.RunDialog"

    override fun getPreferredFocusedComponent() = branch

    override fun createCenterPanel(): JComponent = content

    private fun branchName() = branch.editor.item?.toString()?.trim().orEmpty()

    private fun loadForm() {
        val ref = branchName()
        val previous = fields.associate { it.input to it.value() }.filter { (input, value) -> value != initialValue(input) }
        loadedBranch = ref
        job?.cancel()
        isOKActionEnabled = false
        setErrorText(null)
        if (ref.isEmpty()) return showMessage("Select a branch to see the parameters.")
        showMessage("Loading parameters…")
        job = scope.launch(ui) {
            try {
                val form = client.form(workflow, ref)
                showForm(form, previous)
                isOKActionEnabled = true
            } catch (e: CiException) {
                fields = emptyList()
                showMessage("")
                setErrorText(e.message)
                // Selecting the same branch again retries.
                loadedBranch = null
            }
        }
    }

    private fun showMessage(text: String) = show { row("") { comment(text) } }

    private fun showForm(form: CiForm, previous: Map<CiInput, String>) {
        fields = form.inputs.map { input ->
            // Values typed for another branch survive when the parameter is still the same.
            field(input, previous[input] ?: initialValue(input))
        }
        show {
            form.note?.let { row("") { comment(it) } }
            if (fields.isEmpty() && form.note == null) row("") { comment("This workflow has no parameters.") }
            fields.forEach { field ->
                val input = field.input
                val label = if (field.component is JBCheckBox) "" else input.name + if (input.required) " *:" else ":"
                row(label) {
                    val cell = cell(field.component).align(AlignX.FILL)
                    if (input.description.isNotEmpty()) cell.comment(StringUtil.escapeXmlEntities(input.description))
                }
            }
        }
    }

    /** Everything shares one grid, so the fields line up; the branch and the variables survive the rebuild. */
    private fun show(parameters: Panel.() -> Unit) {
        val branchFocused = branch.editor.editorComponent.isFocusOwner
        val form = panel {
            row("Branch or tag:") {
                cell(branch).align(AlignX.FILL).comment("The workflow file and the code are taken from this branch.")
            }
            parameters()
            if (client.acceptsVariables) {
                row("More variables:") {
                    cell(JBScrollPane(variables)).align(AlignX.FILL).comment("One per line: KEY=value")
                }
            }
        }
        content.removeAll()
        content.add(JBScrollPane(form).apply { border = JBUI.Borders.empty() })
        content.revalidate()
        content.repaint()
        if (branchFocused) branch.requestFocusInWindow()
    }

    private fun initialValue(input: CiInput) = input.default ?: when (input.type) {
        InputType.BOOLEAN -> "false"
        InputType.CHOICE -> input.options.first()
        else -> ""
    }

    private fun field(input: CiInput, value: String): Field = when (input.type) {
        InputType.BOOLEAN -> JBCheckBox(input.name, value.toBoolean()).let { Field(input, it) { it.isSelected.toString() } }
        InputType.CHOICE -> ComboBox(input.options.toTypedArray()).let {
            it.selectedItem = value
            Field(input, it) { it.selectedItem?.toString().orEmpty() }
        }
        else -> JBTextField(value).let { Field(input, it) { it.text.trim() } }
    }

    override fun doValidateAll(): List<ValidationInfo> {
        val problems = fields.mapNotNull { field -> validate(field.input, field.value())?.let { ValidationInfo(it, field.component) } }
        val variableProblem = try {
            parseVariables(variables.text)
            null
        } catch (e: CiException) {
            ValidationInfo(e.message!!, variables)
        }
        return problems + listOfNotNull(variableProblem)
    }

    /** Closes only after the server accepted the run, so a refused one keeps everything that was filled in. */
    override fun doOKAction() {
        if (branchName() != loadedBranch) return loadForm()
        val ref = branchName()
        val values = fields.associate { it.input to it.value() } + parseVariables(variables.text)
        isOKActionEnabled = false
        job = scope.launch(ui) {
            try {
                lastKnownRun = client.runs(RunFilter(workflow), 1).maxOfOrNull { it.id } ?: 0
                client.trigger(workflow, ref, values)
                close(OK_EXIT_CODE)
            } catch (e: CiException) {
                setErrorText(e.message)
                isOKActionEnabled = true
            }
        }
    }

    override fun dispose() {
        job?.cancel()
        super.dispose()
    }
}
