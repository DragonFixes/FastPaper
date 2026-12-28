package io.papermc.paper.fastpaper.plugins;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Works out which plugins must be enabled before which. */
final class PluginEnableGraph {

    private PluginEnableGraph() {
    }

    /**
     * For each plugin of {@code enabling}, the plugins of {@code enabling} it has to wait for, as positions in that list.
     * <p>
     * A plugin waits for what it depends on (hard, soft or load-after) and for plugins that want to load before it. Only
     * plugins at a lower position count, so plugins that depend on each other never wait for each other. Dependencies are
     * followed through installed plugins that are not in {@code enabling}, such as those enabled before the worlds load.
     *
     * @param installed every installed plugin
     * @param enabling  positions in {@code installed} of the plugins to enable, in the order they are enabled one by one
     */
    static int[][] build(final List<? extends PluginMeta> installed, final List<Integer> enabling) {
        final Map<String, List<Integer>> byName = new HashMap<>();
        for (int i = 0; i < installed.size(); i++) {
            final PluginMeta meta = installed.get(i);
            byName.computeIfAbsent(key(meta.getName()), name -> new ArrayList<>()).add(i);
            for (final String provided : meta.getProvidedPlugins()) {
                byName.computeIfAbsent(key(provided), name -> new ArrayList<>()).add(i);
            }
        }

        final List<BitSet> after = new ArrayList<>();
        for (int i = 0; i < installed.size(); i++) {
            after.add(new BitSet());
        }
        for (int i = 0; i < installed.size(); i++) {
            final PluginMeta meta = installed.get(i);
            final BitSet dependencies = after.get(i);
            find(byName, meta.getPluginDependencies()).forEach(dependencies::set);
            find(byName, meta.getPluginSoftDependencies()).forEach(dependencies::set);
            if (meta instanceof final PaperPluginMeta paperMeta) {
                find(byName, paperMeta.getLoadAfterPlugins()).forEach(dependencies::set);
            }
            for (final int target : find(byName, meta.getLoadBeforePlugins())) {
                after.get(target).set(i);
            }
        }

        final Map<Integer, Integer> positions = new HashMap<>();
        for (int i = 0; i < enabling.size(); i++) {
            positions.put(enabling.get(i), i);
        }
        final int[][] waitsFor = new int[enabling.size()][];
        for (int i = 0; i < waitsFor.length; i++) {
            final BitSet result = new BitSet();
            final BitSet seen = new BitSet();
            final Deque<Integer> open = new ArrayDeque<>();
            open.add(enabling.get(i));
            while (!open.isEmpty()) {
                final BitSet dependencies = after.get(open.remove());
                for (int next = dependencies.nextSetBit(0); next >= 0; next = dependencies.nextSetBit(next + 1)) {
                    if (seen.get(next)) {
                        continue;
                    }
                    seen.set(next);
                    final Integer position = positions.get(next);
                    if (position == null) {
                        open.add(next);
                    } else if (position < i) {
                        result.set(position);
                    }
                }
            }
            waitsFor[i] = result.stream().toArray();
        }
        return waitsFor;
    }

    private static List<Integer> find(final Map<String, List<Integer>> byName, final Collection<String> names) {
        final List<Integer> found = new ArrayList<>();
        for (final String name : names) {
            found.addAll(byName.getOrDefault(key(name), List.of()));
        }
        return found;
    }

    private static String key(final String name) {
        return name.replace(' ', '_').toLowerCase(Locale.ROOT);
    }
}
