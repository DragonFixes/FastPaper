package io.papermc.paper.swift.worldgen;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.condition.ConditionEvaluator;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;
import org.jspecify.annotations.Nullable;

/**
 * Swift - patch 0262: a surface rule is compiled to one flat instruction array and run by one interpreter loop,
 * instead of a tree of lambdas that the block loop dispatches through once per level per block.
 * <p>
 * The tree the fork used to build ({@code SequenceRule}/{@code ConditionRule} lambdas) costs one megamorphic interface
 * call per level per block: two profiles of a Linux chunk worker put "itable stub" at 5.1% of its self time, 62-63% of
 * it from {@code SequenceRule#lambda$compile$0} and 23% from {@code ConditionRule#lambda$compile$0}.
 * <p>
 * <b>The program.</b> Compiling walks the rule sources depth-first in exactly the order {@code MaterialRule#compile}
 * walks them, so every {@code ConditionEvaluator} and every nested {@code RuleEvaluator} is created at the same moment as
 * before, and emits:
 * <ul>
 *   <li>{@code TEST cond} - a {@link ConditionRule}'s condition; false jumps past the sub-rule, i.e. the sub-rule
 *       yields null and, inside a sequence, the next child runs;</li>
 *   <li>{@code BLOCK state} - a {@link BlockRule}'s constant state, returned directly;</li>
 *   <li>{@code CALL evaluator} - any other rule ({@code BandlandsRule}, {@code OreVeinRule}, plugin rules): its own
 *       compiled evaluator is called and a null result falls through to the next instruction, exactly like the tree's
 *       {@code tryApply};</li>
 *   <li>{@code END} - the whole rule yields null.</li>
 * </ul>
 * A {@link SequenceRule} is its children emitted one after another (fall-through is "that child yielded null"), and its
 * first non-null child returns, which is the tree's semantics by construction.
 * <p>
 * <b>Condition order is identical by construction.</b> The interpreter issues one {@code ConditionEvaluator#test()} call
 * for one {@code TEST} instruction, in instruction order, and the instructions are emitted in the tree's evaluation
 * order; conditions that cache per column/per block (the {@code LazyXZCondition}/{@code LazyYCondition} family and the
 * noise samplers) therefore see the same call sequence, the same cache fills and the same cache hits as before. There is
 * intentionally no "run both and compare" verify path: running both forms over the same block would fill a condition's
 * per-block cache twice and change the state the second run sees. Parity is proven by the tests instead -
 * {@code flat_surface_rules_parity} (every block of the overworld, nether and end at three seeds off vs on) and
 * {@code flat_surface_rule_condition_order} (the recorded {@code test()} call sequence of the overworld rule, tree vs
 * flat, per block).
 * <p>
 * Switch: {@code swift.flatSurfaceRules}, read here at compile time. Off leaves the original lambda tree in place.
 */
public final class SwiftFlatSurfaceRules {

    /** {@code swift.flatSurfaceRules} - compile surface rules to one flat program. Default on: same blocks. */
    public static volatile boolean SWIFT_FLAT_SURFACE_RULES = Boolean.parseBoolean(System.getProperty("swift.flatSurfaceRules", "true"));

    static final byte TEST = 0;
    static final byte BLOCK = 1;
    static final byte CALL = 2;
    static final byte END = 3;

    /** Deeper than any vanilla or datapack surface rule; beyond it the subtree stays a tree (a {@code CALL}). */
    private static final int MAX_DEPTH = 512;

    private SwiftFlatSurfaceRules() {
    }

    /**
     * The one compile site: {@code ruleSource.compile(context)} with the switch on builds the flat program instead.
     */
    public static RuleEvaluator compile(final MaterialRule ruleSource, final MaterialRuleContext context) {
        if (!SWIFT_FLAT_SURFACE_RULES) {
            return ruleSource.compile(context);
        }
        final Builder builder = new Builder(context);
        builder.rule(ruleSource, 0);
        return builder.finish();
    }

    /** Emits instructions; one instance per compiled rule (its condition/evaluator lists are the program's). */
    private static final class Builder {

        private final MaterialRuleContext context;
        private final List<ConditionEvaluator> conditions = new ArrayList<>();
        private final List<BlockState> states = new ArrayList<>();
        private final List<RuleEvaluator> evaluators = new ArrayList<>();
        private byte[] ops = new byte[64];
        private int[] args = new int[64];
        private int[] jumps = new int[64];
        private int size;

        private Builder(final MaterialRuleContext context) {
            this.context = context;
        }

        /**
         * Emits {@code rule} so that a null result continues at the instruction after its last one: the fall-through
         * is the tree's "this child yielded null, try the next one".
         */
        private void rule(final MaterialRule rule, final int depth) {
            if (depth > MAX_DEPTH) {
                this.call(rule);
                return;
            }
            if (rule instanceof BlockRule blockRule) {
                this.block(blockRule.resultState());
                return;
            }
            if (rule instanceof ConditionRule conditionRule) {
                // the tree compiles the condition first and the body second; same order here, so every evaluator is
                // created at the same moment as before
                final int test = this.emit(TEST);
                this.args[test] = this.conditions.size();
                this.conditions.add(conditionRule.ifTrue().compile(this.context));
                this.rule(conditionRule.thenRun(), depth + 1);
                this.jumps[test] = this.size; // false: skip the whole body, i.e. the sub-rule answers null
                return;
            }
            if (rule instanceof SequenceRule sequenceRule) {
                // first non-null child wins; a child that yields null falls through to the next emitted instruction
                for (final MaterialRule child : sequenceRule.sequence()) {
                    this.rule(child, depth + 1);
                }
                return;
            }
            if (rule instanceof MaterialRule.HolderHolder holderHolder) {
                this.rule(holderHolder.holder().value(), depth + 1);
                return;
            }
            // anything else (bandlands, ore vein, a plugin's own rule type): keep its compiled evaluator and call it
            this.call(rule);
        }

        private void block(final BlockState state) {
            final int pc = this.emit(BLOCK);
            this.args[pc] = this.states.size();
            this.states.add(state);
        }

        private void call(final MaterialRule rule) {
            final int pc = this.emit(CALL);
            this.args[pc] = this.evaluators.size();
            this.evaluators.add(rule.compile(this.context));
        }

        private int emit(final byte op) {
            if (this.size == this.ops.length) {
                final int length = this.size << 1;
                this.ops = java.util.Arrays.copyOf(this.ops, length);
                this.args = java.util.Arrays.copyOf(this.args, length);
                this.jumps = java.util.Arrays.copyOf(this.jumps, length);
            }
            this.ops[this.size] = op;
            this.args[this.size] = 0;
            this.jumps[this.size] = 0;
            return this.size++;
        }

        private RuleEvaluator finish() {
            this.emit(END);
            final byte[] ops = java.util.Arrays.copyOf(this.ops, this.size);
            final int[] args = java.util.Arrays.copyOf(this.args, this.size);
            final int[] jumps = java.util.Arrays.copyOf(this.jumps, this.size);
            final ConditionEvaluator[] conditions = this.conditions.toArray(new ConditionEvaluator[0]);
            final BlockState[] states = this.states.toArray(new BlockState[0]);
            final RuleEvaluator[] evaluators = this.evaluators.toArray(new RuleEvaluator[0]);
            // Swift - the same program as straight-line bytecode, one call site per instruction (SwiftSurfaceRuleBytecode)
            final RuleEvaluator compiled = SwiftSurfaceRuleBytecode.instantiate(ops, args, jumps, conditions, states, evaluators);
            return compiled != null ? compiled : new Program(ops, args, jumps, conditions, states, evaluators);
        }
    }

    /** The compiled rule: one loop over the instruction array, one call per TEST / CALL. */
    private static final class Program implements RuleEvaluator {

        private final byte[] ops;
        private final int[] args;
        private final int[] jumps;
        private final ConditionEvaluator[] conditions;
        private final BlockState[] states;
        private final RuleEvaluator[] evaluators;

        private Program(
            final byte[] ops,
            final int[] args,
            final int[] jumps,
            final ConditionEvaluator[] conditions,
            final BlockState[] states,
            final RuleEvaluator[] evaluators
        ) {
            this.ops = ops;
            this.args = args;
            this.jumps = jumps;
            this.conditions = conditions;
            this.states = states;
            this.evaluators = evaluators;
        }

        @Override
        public @Nullable BlockState tryApply(final int blockX, final int blockY, final int blockZ) {
            final byte[] ops = this.ops;
            final int[] args = this.args;
            int pc = 0;
            while (true) {
                switch (ops[pc]) {
                    case TEST -> {
                        if (this.conditions[args[pc]].test()) {
                            pc++;
                        } else {
                            pc = this.jumps[pc];
                        }
                    }
                    case BLOCK -> {
                        return this.states[args[pc]];
                    }
                    case CALL -> {
                        final BlockState state = this.evaluators[args[pc]].tryApply(blockX, blockY, blockZ);
                        if (state != null) {
                            return state;
                        }
                        pc++;
                    }
                    default -> {
                        return null; // END
                    }
                }
            }
        }
    }
}