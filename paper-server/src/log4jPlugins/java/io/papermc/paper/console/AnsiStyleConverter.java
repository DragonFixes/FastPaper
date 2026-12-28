package io.papermc.paper.console;

import java.util.List;
import net.minecrell.terminalconsole.TerminalConsoleAppender;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.apache.logging.log4j.core.pattern.LogEventPatternConverter;
import org.apache.logging.log4j.core.pattern.PatternFormatter;

/**
 * Wraps its nested pattern in an ANSI style picked by log level. Prints the pattern unstyled when the
 * terminal has no ANSI support, so output piped to a file or panel without colours stays clean.
 */
abstract class AnsiStyleConverter extends LogEventPatternConverter {
    private static final String ANSI_RESET = "\u001B[39;0m";

    private final List<PatternFormatter> formatters;

    AnsiStyleConverter(final String name, final List<PatternFormatter> formatters) {
        super(name, null);
        this.formatters = formatters;
    }

    abstract String style(Level level);

    @Override
    public final void format(final LogEvent event, final StringBuilder toAppendTo) {
        final boolean ansi = TerminalConsoleAppender.isAnsiSupported();
        if (ansi) {
            toAppendTo.append(this.style(event.getLevel()));
        }
        for (final PatternFormatter formatter : this.formatters) {
            formatter.format(event, toAppendTo);
        }
        if (ansi) {
            toAppendTo.append(ANSI_RESET);
        }
    }

    /** The parsed nested pattern, or null (with an error logged) when the options are not exactly one pattern. */
    static List<PatternFormatter> parse(final String name, final Configuration config, final String[] options) {
        if (options.length != 1 || options[0] == null) {
            LOGGER.error("Expected exactly 1 pattern on {}, received {}", name, options.length);
            return null;
        }
        return PatternLayout.createPatternParser(config).parse(options[0]);
    }
}