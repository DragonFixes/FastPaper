package io.papermc.paper.plugin;

import io.papermc.paper.fastpaper.plugins.PluginPrepare;
import java.io.IOException;
import java.util.List;
import java.util.stream.IntStream;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Normal
public class PluginPrepareTest {

    @Test
    public void outcomesKeepInputOrder() throws Exception {
        final List<Integer> inputs = IntStream.range(0, 50).boxed().toList();
        final List<PluginPrepare.Outcome<Integer>> outcomes = PluginPrepare.inOrder(inputs, input -> {
            Thread.sleep((50 - input) % 7);
            return input * 2;
        });

        Assertions.assertEquals(inputs.size(), outcomes.size());
        for (int i = 0; i < inputs.size(); i++) {
            Assertions.assertEquals(i * 2, outcomes.get(i).get());
        }
    }

    @Test
    public void failureStaysWithItsInput() throws Exception {
        final IOException failure = new IOException("broken jar");
        final List<PluginPrepare.Outcome<String>> outcomes = PluginPrepare.inOrder(List.of("a", "b", "c"), input -> {
            if (input.equals("b")) {
                throw failure;
            }
            return input;
        });

        Assertions.assertEquals("a", outcomes.get(0).get());
        Assertions.assertSame(failure, Assertions.assertThrows(IOException.class, () -> outcomes.get(1).get()));
        Assertions.assertEquals("c", outcomes.get(2).get());
    }

    @Test
    public void emptyInput() {
        Assertions.assertTrue(PluginPrepare.inOrder(List.of(), input -> input).isEmpty());
    }
}
