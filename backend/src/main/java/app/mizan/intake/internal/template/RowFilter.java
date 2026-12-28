package app.mizan.intake.internal.template;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * Which rows of the data region are not lines ({@link TemplateDsl#rowFilters()}). JSON: an object with a
 * {@code "filter"} discriminator. Labels compare with {@code ArabicText.normalizeForMatch}.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "filter")
@JsonSubTypes({
        @JsonSubTypes.Type(value = RowFilter.SkipBlank.class, name = "SKIP_BLANK"),
        @JsonSubTypes.Type(value = RowFilter.SkipLabel.class, name = "SKIP_LABEL"),
        @JsonSubTypes.Type(value = RowFilter.StopAtLabel.class, name = "STOP_AT_LABEL")})
public sealed interface RowFilter {

    /** Skip rows whose cells are all blank. */
    @Schema(name = "RowFilterSkipBlank")
    record SkipBlank() implements RowFilter {
    }

    /** Skip rows whose cell in {@code column} equals one of {@code labels} (e.g. a repeated sub-header). */
    @Schema(name = "RowFilterSkipLabel")
    record SkipLabel(String column, List<String> labels) implements RowFilter {

        public SkipLabel {
            Refs.requireColumn(column, "column");
            Refs.requireLabels(labels);
            labels = List.copyOf(labels);
        }
    }

    /** End the data region before the first row whose cell in {@code column} equals one of {@code labels}. */
    @Schema(name = "RowFilterStopAtLabel")
    record StopAtLabel(String column, List<String> labels) implements RowFilter {

        public StopAtLabel {
            Refs.requireColumn(column, "column");
            Refs.requireLabels(labels);
            labels = List.copyOf(labels);
        }
    }
}
