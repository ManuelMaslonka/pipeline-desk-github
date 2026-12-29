package com.maslonka.pipelinedesk;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class WorkflowYamlTest {
    @Test
    public void readsEveryInputTypeAndKeepsDefaultsAsWritten() throws CiException {
        List<CiInput> all = WorkflowYaml.dispatchInputs("""
            on:
              push:
              workflow_dispatch:
                inputs:
                  version: { description: "Version: next", required: true, default: 1.10 }
                  tests: { type: boolean, default: yes }
                  dry: { type: boolean, default: true }
                  count: { type: number }
                  level: { type: choice, options: [on, off, 010] }
                  target: { type: environment }
                  plain:
            """);
        Map<String, CiInput> inputs = all.stream().collect(Collectors.toMap(CiInput::name, Function.identity()));

        assertEquals(new CiInput("version", InputType.STRING, "Version: next", "1.10", true, List.of(), false), inputs.get("version"));
        assertEquals("true", inputs.get("dry").defaultValue());
        assertEquals(InputType.NUMBER, inputs.get("count").type());
        assertEquals(List.of("on", "off", "010"), inputs.get("level").options());
        assertEquals(Set.of("target"), WorkflowYaml.environmentInputs(all));
        assertEquals(new CiInput("plain", InputType.STRING, "", null, false, List.of(), false), inputs.get("plain"));
    }

    @Test
    public void acceptsAllThreeFormsOfTheTrigger() throws CiException {
        for (String on : List.of("on: workflow_dispatch", "on: [push, workflow_dispatch]", "on:\n  workflow_dispatch:", "'on':\n  workflow_dispatch: {}")) {
            assertEquals(on, List.of(), WorkflowYaml.dispatchInputs(on));
        }
    }

    @Test
    public void aWorkflowWithoutTheTriggerCannotBeStarted() throws CiException {
        assertNull(WorkflowYaml.dispatchInputs("on: push"));
        assertNull(WorkflowYaml.dispatchInputs("on: { workflow_call: { inputs: { a: { type: string } } } }"));
        assertNull(WorkflowYaml.dispatchInputs(""));
        assertThrows(CiException.class, () -> WorkflowYaml.dispatchInputs("on: ["));
    }
}
