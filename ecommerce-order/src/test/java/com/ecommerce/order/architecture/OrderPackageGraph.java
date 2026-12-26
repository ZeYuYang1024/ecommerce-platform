package com.ecommerce.order.architecture;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

final class OrderPackageGraph {
    private final Map<String, Map<String, Set<String>>> edges = new TreeMap<>();

    OrderPackageGraph(Map<String, Set<String>> classDependencies) {
        classDependencies.forEach(
                (source, references) -> {
                    String from = packageName(source);
                    edges.computeIfAbsent(from, ignored -> new TreeMap<>());
                    for (String reference : references) {
                        String to = packageName(reference);
                        if (!from.equals(to)) {
                            edges.get(from)
                                    .computeIfAbsent(to, ignored -> new TreeSet<>())
                                    .add(source.replace('/', '.'));
                        }
                    }
                });
    }

    List<String> dependencyEdges() {
        return describe(false);
    }

    List<String> cyclicEdges() {
        // An edge lies in a strongly connected component when its target can reach its source.
        return describe(true);
    }

    private List<String> describe(boolean cyclesOnly) {
        List<String> lines = new ArrayList<>();
        edges.forEach(
                (from, targets) ->
                        targets.forEach(
                                (to, classes) -> {
                                    if (!cyclesOnly || reaches(to, from)) {
                                        lines.add(from + " -> " + to + " via " + classes);
                                    }
                                }));
        return lines;
    }

    private boolean reaches(String start, String target) {
        var queue = new ArrayDeque<String>();
        var visited = new HashSet<String>();
        queue.add(start);
        while (!queue.isEmpty()) {
            String node = queue.remove();
            if (node.equals(target)) return true;
            if (visited.add(node)) queue.addAll(edges.getOrDefault(node, Map.of()).keySet());
        }
        return false;
    }

    private static String packageName(String type) {
        return type.substring(0, type.lastIndexOf('/') + 1)
                .replace('/', '.')
                .replaceFirst("\\.$", "");
    }
}
