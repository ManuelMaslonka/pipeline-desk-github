package com.maslonka.pipelinedesk;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class WorkflowYaml {
    /** Keeps every scalar as written: YAML 1.1 would turn the key {@code on} into true and the default {@code 1.10} into 1.1. */
    private static final class TextResolver extends Resolver {
        @Override
        protected void addImplicitResolvers() {}
    }

    private WorkflowYaml() {}

    /** Inputs of the {@code workflow_dispatch} trigger, or null when the workflow cannot be started by hand. */
    static List<CiInput> dispatchInputs(String yaml) throws CiException {
        LoaderOptions options = new LoaderOptions();
        DumperOptions dumper = new DumperOptions();
        Object root;
        try {
            root = new Yaml(new SafeConstructor(options), new Representer(dumper), dumper, options, new TextResolver()).load(yaml);
        } catch (YAMLException e) {
            throw new CiException("The workflow file is not valid YAML: " + e.getMessage(), e);
        }
        String name = "workflow_dispatch";
        Object triggers = map(root).get("on");
        boolean found = triggers instanceof List<?> list ? list.contains(name) : name.equals(triggers) || map(triggers).containsKey(name);
        if (!found) return null;
        return map(map(map(triggers).get(name)).get("inputs")).entrySet().stream()
            .map(it -> input(String.valueOf(it.getKey()), map(it.getValue())))
            .toList();
    }

    private static CiInput input(String name, Map<?, ?> input) {
        InputType type = switch (text(input.get("type"), "")) {
            case "boolean" -> InputType.BOOLEAN;
            case "number" -> InputType.NUMBER;
            case "choice", "environment" -> InputType.CHOICE;
            default -> InputType.STRING;
        };
        List<String> options = input.get("options") instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
        return new CiInput(
            name, type, text(input.get("description"), ""), text(input.get("default"), null), "true".equals(input.get("required")), options, false);
    }

    /** Names of the {@code environment} inputs, whose options live in the repository settings and not in the file. */
    static Set<String> environmentInputs(List<CiInput> inputs) {
        return inputs.stream().filter(it -> it.type() == InputType.CHOICE && it.options().isEmpty()).map(CiInput::name).collect(Collectors.toSet());
    }

    private static Map<?, ?> map(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static String text(Object value, String missing) {
        return value == null ? missing : value.toString();
    }
}
