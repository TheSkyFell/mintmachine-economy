package com.mintmachine.economy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Graph helpers for the price calculation (no game classes, so they're unit-tested). */
final class PriceGraph {
    private PriceGraph() {}

    private record Frame(String node, java.util.Iterator<String> next) {}

    /** Strongly connected components (Tarjan, without recursion), in a stable order. */
    static List<List<String>> components(List<String> nodes, Map<String, Set<String>> edges) {
        Map<String, Integer> index = new HashMap<>();
        Map<String, Integer> low = new HashMap<>();
        Set<String> onStack = new HashSet<>();
        java.util.ArrayDeque<String> stack = new java.util.ArrayDeque<>();
        List<List<String>> out = new ArrayList<>();
        int[] counter = {0};
        for (String root : nodes) {
            if (index.containsKey(root)) {
                continue;
            }
            java.util.ArrayDeque<Frame> work = new java.util.ArrayDeque<>();
            index.put(root, counter[0]);
            low.put(root, counter[0]++);
            stack.push(root);
            onStack.add(root);
            work.push(new Frame(root, edges.getOrDefault(root, Set.of()).iterator()));
            while (!work.isEmpty()) {
                Frame top = work.peek();
                String v = top.node();
                java.util.Iterator<String> it = top.next();
                boolean pushed = false;
                while (it.hasNext()) {
                    String w = it.next();
                    if (!index.containsKey(w)) {
                        index.put(w, counter[0]);
                        low.put(w, counter[0]++);
                        stack.push(w);
                        onStack.add(w);
                        work.push(new Frame(w, edges.getOrDefault(w, Set.of()).iterator()));
                        pushed = true;
                        break;
                    } else if (onStack.contains(w)) {
                        low.put(v, Math.min(low.get(v), index.get(w)));
                    }
                }
                if (pushed) {
                    continue;
                }
                work.pop();
                if (!work.isEmpty()) {
                    String parentNode = work.peek().node();
                    low.put(parentNode, Math.min(low.get(parentNode), low.get(v)));
                }
                if (low.get(v).equals(index.get(v))) {
                    List<String> comp = new ArrayList<>();
                    String w;
                    do {
                        w = stack.pop();
                        onStack.remove(w);
                        comp.add(w);
                    } while (!w.equals(v));
                    out.add(comp);
                }
            }
        }
        return out;
    }
}
