package io.papermc.paper.console;

import java.util.List;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.pattern.ConverterKeys;
import org.apache.logging.log4j.core.pattern.PatternConverter;
import org.apache.logging.log4j.core.pattern.PatternFormatter;

/** Colours the console timestamp cyan. */
@Plugin(name = "highlightTime", category = PatternConverter.CATEGORY)
@ConverterKeys({"highlightTime"})
public final class HighlightTimeConverter extends AnsiStyleConverter {
    private static final String CYAN = "\u001B[36;1m";

    private HighlightTimeConverter(final List<PatternFormatter> formatters) {
        super("highlightTime", formatters);
    }

    @Override
    String style(final Level level) {
        return CYAN;
    }

    public static HighlightTimeConverter newInstance(final Configuration config, final String[] options) {
        final List<PatternFormatter> formatters = parse("highlightTime", config, options);
        return formatters == null ? null : new HighlightTimeConverter(formatters);
    }
}