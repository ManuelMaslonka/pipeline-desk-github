package com.maslonka.pipelinedesk;

import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;

public class PipelineGraphTest {
    private static PipelineGraph.Node node(String id, String... after) {
        return new PipelineGraph.Node(id, id, CiStatus.SUCCESS, "", Set.of(after));
    }

    private static PipelineGraph.Layout layout(PipelineGraph.Node... nodes) {
        return PipelineGraph.Layout.of(List.of(nodes));
    }

    @Test
    public void putsWhatRanTogetherInOneColumn() {
        PipelineGraph.Layout found = layout(node("prepare"), node("verify", "prepare"), node("images", "prepare"),
            node("release", "prepare", "verify", "images"), node("deploy", "release", "prepare"));
        assertEquals(List.of(List.of(0), List.of(1, 2), List.of(3), List.of(4)), found.columns());
        assertEquals("no line that the others already say", List.of(Set.of(), Set.of(0), Set.of(0), Set.of(1, 2), Set.of(3)), found.after());
    }

    @Test
    public void aLineThatPassesAColumnGetsItsOwnPlace() {
        PipelineGraph.Layout found = layout(node("lint"), node("build"), node("test", "build"), node("deploy", "lint", "test"));
        assertEquals(List.of(List.of(0, 1), List.of(2, -1), List.of(3)), found.columns());
    }

    @Test
    public void survivesWhatCannotBeDrawn() {
        assertEquals(List.of(), layout().columns());
        assertEquals("an unknown one is left out", List.of(Set.of()), layout(node("a", "gone")).after());
        layout(node("a", "b"), node("b", "a"), node("c", "c"));
    }
}
