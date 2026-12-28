package io.papermc.paper.console;

import java.util.List;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.pattern.ConverterKeys;
import org.apache.logging.log4j.core.pattern.PatternConverter;
import org.apache.logging.log4j.core.pattern.PatternFormatter;

/** Colours the console log level: green for info, yellow for warnings, red for errors and debug output. */
@Plugin(name = "highlightLevel", category = PatternConverter.CATEGORY)
@ConverterKeys({"highlightLevel"})
public final class HighlightLevelConverter extends AnsiStyleConverter {
    private static final String RED = "\u001B[31;1m";
    private static final String YELLOW = "\u001B[33;1m";
    private static final String GREEN = "\u001B[32;22m";

    private HighlightLevelConverter(final List<PatternFormatter> formatters) {
        super("highlightLevel", formatters);
    }

    @Override
    String style(final Level level) {
        if (level.isMoreSpecificThan(Level.ERROR)) {
            return RED;
        }
        if (level.isMoreSpecificThan(Level.WARN)) {
            return YELLOW;
        }
        return level.isMoreSpecificThan(Level.INFO) ? GREEN : RED;
    }

    public static HighlightLevelConverter newInstance(final Configuration config, final String[] options) {
        final List<PatternFormatter> formatters = parse("highlightLevel", config, options);
        return formatters == null ? null : new HighlightLevelConverter(formatters);
    }
}