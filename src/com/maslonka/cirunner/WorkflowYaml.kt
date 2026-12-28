package com.maslonka.cirunner

import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.representer.Representer
import org.yaml.snakeyaml.resolver.Resolver

/** Keeps every scalar as written: YAML 1.1 would turn the key `on` into true and the default `1.10` into 1.1. */
private object TextResolver : Resolver() {
    override fun addImplicitResolvers() = Unit
}

/** Inputs of the `workflow_dispatch` trigger, or null when the workflow cannot be started by hand. */
fun dispatchInputs(yaml: String): List<CiInput>? {
    val options = LoaderOptions()
    val dumper = DumperOptions()
    val root = try {
        Yaml(SafeConstructor(options), Representer(dumper), dumper, options, TextResolver).load<Any?>(yaml)
    } catch (e: YAMLException) {
        throw CiException("The workflow file is not valid YAML: ${e.message}", e)
    }
    val triggers = (root as? Map<*, *>)?.get("on")
    val dispatch = when (triggers) {
        is Map<*, *> -> if ("workflow_dispatch" in triggers) triggers["workflow_dispatch"] else return null
        is List<*> -> if ("workflow_dispatch" in triggers) null else return null
        else -> if (triggers == "workflow_dispatch") null else return null
    }
    val inputs = (dispatch as? Map<*, *>)?.get("inputs") as? Map<*, *> ?: return emptyList()
    return inputs.map { (name, value) ->
        val input = value as? Map<*, *> ?: emptyMap<Any, Any>()
        CiInput(
            name = name.toString(),
            type = when (input["type"]) {
                "boolean" -> InputType.BOOLEAN
                "number" -> InputType.NUMBER
                "choice", "environment" -> InputType.CHOICE
                else -> InputType.STRING
            },
            description = input["description"]?.toString().orEmpty(),
            default = input["default"]?.toString(),
            required = input["required"] == "true",
            options = (input["options"] as? List<*>).orEmpty().map { it.toString() },
        )
    }
}

/** Names of the `environment` inputs, whose options live in the repository settings and not in the file. */
fun environmentInputs(inputs: List<CiInput>) =
    inputs.filter { it.type == InputType.CHOICE && it.options.isEmpty() }.map { it.name }.toSet()
