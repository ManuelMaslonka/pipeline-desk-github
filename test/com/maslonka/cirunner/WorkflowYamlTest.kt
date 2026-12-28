package com.maslonka.cirunner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkflowYamlTest {
    @Test
    fun `reads every input type and keeps defaults as written`() {
        val inputs = dispatchInputs(
            """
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
            """.trimIndent(),
        )!!.associateBy { it.name }

        assertEquals(CiInput("version", description = "Version: next", default = "1.10", required = true), inputs["version"])
        assertEquals("true", inputs["dry"]!!.default)
        assertEquals(InputType.NUMBER, inputs["count"]!!.type)
        assertEquals(listOf("on", "off", "010"), inputs["level"]!!.options)
        assertEquals(setOf("target"), environmentInputs(inputs.values.toList()))
        assertEquals(CiInput("plain"), inputs["plain"])
    }

    @Test
    fun `accepts all three forms of the trigger`() {
        for (on in listOf("on: workflow_dispatch", "on: [push, workflow_dispatch]", "on:\n  workflow_dispatch:", "'on':\n  workflow_dispatch: {}")) {
            assertEquals(on, emptyList<CiInput>(), dispatchInputs(on))
        }
    }

    @Test
    fun `a workflow without the trigger cannot be started`() {
        assertNull(dispatchInputs("on: push"))
        assertNull(dispatchInputs("on: { workflow_call: { inputs: { a: { type: string } } } }"))
        assertNull(dispatchInputs(""))
        assertThrows(CiException::class.java) { dispatchInputs("on: [") }
    }
}
