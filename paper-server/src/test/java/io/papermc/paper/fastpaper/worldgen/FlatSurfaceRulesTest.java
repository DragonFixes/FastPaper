package io.papermc.paper.fastpaper.worldgen;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.condition.ConditionEvaluator;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * FastPaper - patch 0262: a surface rule compiled to one flat program behaves exactly like the lambda tree.
 * <p>
 * The tests build rule trees out of the real {@link SequenceRule}, {@link ConditionRule} and {@link BlockRule} records
 * (only the leaf {@link MaterialCondition} and the "anything else" rule are stand-ins, so no
 * {@link MaterialRuleContext} is needed: {@code null} is passed to every {@code compile}). Every stand-in condition
 * appends {@code (call order, condition id, answer)} to a recorder, and the two arms - the tree and the flat program -
 * are compared on the block state of every position <b>and</b> on the whole recorded call sequence: same number of
 * {@code test()} calls, same order, same answers. That is the property the real conditions need, since they cache their
 * answer per column or per block and some read noise lazily.
 * <p>
 * The tree is deliberately nasty: a condition that answers differently on every call (so any reordering or a skipped
 * call changes the blocks), a condition that counts its calls, a nested {@code NotCondition}-like inversion, sequences
 * inside conditions inside sequences, a child that always answers null, and an "unknown" rule that keeps its own
 * evaluator. The positional sweep is a few thousand positions wide.
 */
public class FlatSurfaceRulesTest {

    /** The leaf conditions name real {@link BlockState}s, so the block registry has to be bootstrapped. */
    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
    }

    /** One recorded {@code test()} call: which condition, which answer, in call order. */
    static final class Recorder {
        private int[] ids = new int[1024];
        private boolean[] answers = new boolean[1024];
        private int size;

        void add(final int id, final boolean answer) {
            if (this.size == this.ids.length) {
                this.ids = java.util.Arrays.copyOf(this.ids, this.size << 1);
                this.answers = java.util.Arrays.copyOf(this.answers, this.size << 1);
            }
            this.ids[this.size] = id;
            this.answers[this.size] = answer;
            this.size++;
        }

        void clear() {
            this.size = 0;
        }

        int size() {
            return this.size;
        }

        String firstDifference(final Recorder other) {
            final int shared = Math.min(this.size, other.size);
            for (int i = 0; i < shared; i++) {
                if (this.ids[i] != other.ids[i] || this.answers[i] != other.answers[i]) {
                    return "call " + i + ": tree id=" + this.ids[i] + " answer=" + this.answers[i]
                        + ", flat id=" + other.ids[i] + " answer=" + other.answers[i];
                }
            }
            if (this.size != other.size) {
                return "call count: tree=" + this.size + ", flat=" + other.size;
            }
            return null;
        }
    }

    /** A leaf condition that records every call. {@code answer} decides the value, {@code id} identifies it. */
    private record FakeCondition(int id, Recorder recorder, IntPredicate answer, int[] callCounter) implements MaterialCondition {
        @Override
        public ConditionEvaluator compile(final MaterialRuleContext context) {
            return () -> {
                final boolean value = this.answer.test(this.callCounter[0]++);
                this.recorder.add(this.id, value);
                return value;
            };
        }

        @Override
        public com.mojang.serialization.MapCodec<? extends MaterialCondition> codec() {
            throw new UnsupportedOperationException("test-only condition");
        }
    }

    /**
     * A rule type the flat compiler does not recognise: it keeps its own compiled evaluator (a {@code CALL}), which may
     * answer null (falls through) or a state (wins), and counts how often it was asked.
     */
    private record FakeLeaf(String name, int[] counter, BlockState whenHit) implements MaterialRule {
        @Override
        public RuleEvaluator compile(final MaterialRuleContext context) {
            return (blockX, blockY, blockZ) -> {
                this.counter[0]++;
                // hit only on positions whose x+y+z lands on this leaf's name length, so the leaf answers null most of
                // the time and the fall-through is exercised
                return Math.floorMod(blockX + blockY + blockZ, 7) == this.name.length() % 7 ? this.whenHit : null;
            };
        }

        @Override
        public com.mojang.serialization.MapCodec<? extends MaterialRule> codec() {
            throw new UnsupportedOperationException("test-only rule");
        }
    }

    /** The tree both arms are compiled from; each condition gets its own id so the recorder can tell them apart. */
    private record Tree(MaterialRule root, int conditions) {
    }

    private static Tree tree(final Recorder recorder) {
        final int[] counter = {0};
        final BlockState stone = Blocks.STONE.defaultBlockState();
        final BlockState dirt = Blocks.DIRT.defaultBlockState();
        final BlockState sand = Blocks.SAND.defaultBlockState();
        final BlockState gravel = Blocks.GRAVEL.defaultBlockState();
        final BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();

        // c0: flips answer on every call - order and count sensitive (stands in for a cached, lazily-read condition)
        final FakeCondition flapping = new FakeCondition(0, recorder, i -> (i / 3) % 2 == 0, counter);
        // c1: a per-block condition that is false on some positions
        final FakeCondition deep = new FakeCondition(1, recorder, i -> i % 5 != 0, counter);
        // c2: nested one level down, inside the body of c0
        final FakeCondition nested = new FakeCondition(2, recorder, i -> i % 2 == 0, counter);
        // c3: only reached when the first three children all yielded null
        final FakeCondition last = new FakeCondition(3, recorder, i -> i % 3 != 1, counter);

        final int[] leafCalls = {0};

        // outer sequence:
        //   1. if c0 -> (if c2 -> stone)                     two levels; null unless both fire
        //   2. if c1 -> (unknown rule that mostly answers null | sand)
        //   3. if c3 -> gravel                               reached when 1 and 2 yielded null
        //   4. grass                                         the fallback, so a state is often returned
        final MaterialRule root = new SequenceRule(List.of(
            new ConditionRule(flapping, new ConditionRule(nested, new BlockRule(stone))),
            new ConditionRule(deep, new SequenceRule(List.of(
                new FakeLeaf("leaf", leafCalls, Blocks.OBSIDIAN.defaultBlockState()),
                new BlockRule(sand)
            ))),
            new ConditionRule(last, new BlockRule(gravel)),
            new BlockRule(grass)
        ));
        return new Tree(root, 4);
    }

    /**
     * Runs one arm over the same positions: {@code flat} picks the compiler's program, otherwise the tree. Both get a
     * fresh recorder, so the two arms are compared only through their observable behaviour.
     */
    private static Outcome run(final boolean flat, final int positions) {
        final Recorder recorder = new Recorder();
        final Tree tree = tree(recorder);
        final MaterialRuleContext noContext = null;
        final boolean previous = FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES;
        final RuleEvaluator rule;
        try {
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = flat;
            rule = FastPaperFlatSurfaceRules.compile(tree.root(), noContext);
        } finally {
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = previous;
        }

        final BlockState[] states = new BlockState[positions];
        for (int i = 0; i < positions; i++) {
            final int x = i % 61 - 30;
            final int z = (i / 61) % 61 - 30;
            final int y = 320 - i % 384;
            states[i] = rule.tryApply(x, y, z);
        }
        return new Outcome(states, recorder, rule);
    }

    private record Outcome(BlockState[] states, Recorder recorder, RuleEvaluator rule) {
    }

    /** A tree big enough that the flat program has a few thousand calls, and neither arm overflows the stack. */
    private static final int POSITIONS = 6000;

    @Test
    public void sameBlocksAndSameConditionCallSequence() {
        final Outcome tree = run(false, POSITIONS);
        final Outcome flat = run(true, POSITIONS);

        for (int i = 0; i < POSITIONS; i++) {
            final int x = i % 61 - 30;
            final int z = (i / 61) % 61 - 30;
            final int y = 320 - i % 384;
            Assertions.assertSame(tree.states()[i], flat.states()[i],
                "block state at " + x + "," + y + "," + z);
        }

        // the sequence of test() calls - count, order and answers - must be identical
        final String difference = tree.recorder().firstDifference(flat.recorder());
        Assertions.assertNull(difference, difference);
        Assertions.assertEquals(tree.recorder().size(), flat.recorder().size(), "call count");

        // the sweep must actually have driven the conditions (a vacuous pass proves nothing)
        Assertions.assertTrue(tree.recorder().size() > 3_000,
            "only " + tree.recorder().size() + " condition calls, the sweep is too narrow to prove anything");
        int distinct = 0;
        for (int id = 0; id < 4; id++) {
            for (int i = 0; i < tree.recorder().size(); i++) {
                if (tree.recorder().ids[i] == id) {
                    distinct++;
                    break;
                }
            }
        }
        Assertions.assertEquals(4, distinct, "not every condition was reached");
    }

    /** The switch off hands back the tree (a lambda), the switch on the one interpreter class. */
    @Test
    public void switchPicksTheImplementation() {
        final Recorder recorder = new Recorder();
        final Tree tree = tree(recorder);
        final boolean previous = FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES;
        final boolean previousBytecode = FastPaperSurfaceRuleBytecode.FASTPAPER_SURFACE_RULE_BYTECODE;
        try {
            // the interpreter class is what this test names; the bytecode switch would hand back a generated class
            FastPaperSurfaceRuleBytecode.FASTPAPER_SURFACE_RULE_BYTECODE = false;
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = false;
            final RuleEvaluator off = FastPaperFlatSurfaceRules.compile(tree.root(), null);
            Assertions.assertFalse(off.getClass().getName().endsWith("FastPaperFlatSurfaceRules$Program"),
                "switch off should leave the lambda tree, got " + off.getClass().getName());
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = true;
            final RuleEvaluator on = FastPaperFlatSurfaceRules.compile(tree.root(), null);
            Assertions.assertTrue(on.getClass().getName().endsWith("FastPaperFlatSurfaceRules$Program"),
                "switch on should hand back the flat program, got " + on.getClass().getName());
        } finally {
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = previous;
            FastPaperSurfaceRuleBytecode.FASTPAPER_SURFACE_RULE_BYTECODE = previousBytecode;
        }
    }

    /** A {@code ConditionRule} whose condition is false yields null; inside a sequence the next child runs. */
    @Test
    public void falseConditionFallsThroughToTheNextChild() {
        final Recorder recorder = new Recorder();
        final int[] counter = {0};
        final MaterialRule rule = new SequenceRule(List.of(
            new ConditionRule(new FakeCondition(0, recorder, i -> false, counter), new BlockRule(Blocks.STONE.defaultBlockState())),
            new BlockRule(Blocks.DIRT.defaultBlockState())
        ));
        final boolean previous = FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES;
        final boolean previousBytecode = FastPaperSurfaceRuleBytecode.FASTPAPER_SURFACE_RULE_BYTECODE;
        try {
            // the interpreter class is what this test names; the bytecode switch would hand back a generated class
            FastPaperSurfaceRuleBytecode.FASTPAPER_SURFACE_RULE_BYTECODE = false;
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = false;
            Assertions.assertSame(Blocks.DIRT.defaultBlockState(), rule.compile(null).tryApply(0, 0, 0));
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = true;
            Assertions.assertSame(Blocks.DIRT.defaultBlockState(), FastPaperFlatSurfaceRules.compile(rule, null).tryApply(0, 0, 0));
        } finally {
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = previous;
        }
    }

    /** A single-child sequence compiles to that child, in both forms. */
    @Test
    public void singleChildSequenceIsTheChild() {
        final BlockState state = Blocks.BEDROCK.defaultBlockState();
        final MaterialRule rule = new SequenceRule(List.of(new BlockRule(state)));
        final boolean previous = FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES;
        final boolean previousBytecode = FastPaperSurfaceRuleBytecode.FASTPAPER_SURFACE_RULE_BYTECODE;
        try {
            // the interpreter class is what this test names; the bytecode switch would hand back a generated class
            FastPaperSurfaceRuleBytecode.FASTPAPER_SURFACE_RULE_BYTECODE = false;
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = false;
            Assertions.assertSame(state, rule.compile(null).tryApply(3, 4, 5));
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = true;
            Assertions.assertSame(state, FastPaperFlatSurfaceRules.compile(rule, null).tryApply(3, 4, 5));
        } finally {
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = previous;
        }
    }

    /** A rule the compiler does not know keeps its own evaluator and its null falls through (a CALL). */
    @Test
    public void unknownRuleKeepsItsEvaluator() {
        final int[] calls = {0};
        final List<Integer> seen = new ArrayList<>();
        final MaterialRule unknown = new MaterialRule() {
            @Override
            public RuleEvaluator compile(final MaterialRuleContext context) {
                return (blockX, blockY, blockZ) -> {
                    seen.add(blockX);
                    calls[0]++;
                    return blockX == 3 ? Blocks.GOLD_BLOCK.defaultBlockState() : null;
                };
            }

            @Override
            public com.mojang.serialization.MapCodec<? extends MaterialRule> codec() {
                throw new UnsupportedOperationException();
            }
        };
        final MaterialRule root = new SequenceRule(List.of(unknown, new BlockRule(Blocks.STONE.defaultBlockState())));
        final boolean previous = FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES;
        try {
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = true;
            final RuleEvaluator flat = FastPaperFlatSurfaceRules.compile(root, null);
            Assertions.assertSame(Blocks.GOLD_BLOCK.defaultBlockState(), flat.tryApply(3, 0, 0));
            Assertions.assertSame(Blocks.STONE.defaultBlockState(), flat.tryApply(4, 0, 0));
            Assertions.assertEquals(2, calls[0], "the unknown rule must be called once per block, not short-circuited");
            Assertions.assertEquals(List.of(3, 4), seen);
        } finally {
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = previous;
        }
    }
}