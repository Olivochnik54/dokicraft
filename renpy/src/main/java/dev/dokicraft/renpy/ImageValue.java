package dev.dokicraft.renpy;

import java.util.List;

/** Значения, которые возвращают Image(...), Solid(...), LiveComposite(...) / im.Composite(...). */
public sealed interface ImageValue {
    /** A Ren'Py ConditionSwitch, evaluated against the current script variables when shown. */
    record ConditionSwitch(List<ConditionBranch> branches, ConditionEvaluator evaluator) implements ImageValue {
        public ConditionSwitch {
            branches = List.copyOf(branches);
        }

        /** Selects the first matching displayable. A null condition is an unconditional fallback. */
        public Object select() {
            for (ConditionBranch branch : branches) {
                if (branch.condition() == null || evaluator.test(branch.condition())) {
                    return branch.displayable();
                }
            }
            return null;
        }
    }
    record ConditionBranch(String condition, Object displayable) {}
    @FunctionalInterface interface ConditionEvaluator { boolean test(String expression); }
    record File(String path) implements ImageValue {}
    record Solid(int argb) implements ImageValue {}
    /** One step of an Image.atl timeline; image is a path, image name or nested ImageValue. */
    record Cue(Object image, double hold, double fade) {}
    /** Executed Image.atl: displayables shown in order with pauses and dissolves (optionally looping). */
    record Cues(List<Cue> cues, boolean loop, java.util.Map<String, Expr> placement) implements ImageValue {
        public Cues {
            cues = List.copyOf(cues);
            placement = placement == null ? java.util.Map.of() : java.util.Map.copyOf(placement);
        }
        public Cues(List<Cue> cues, boolean loop) { this(cues, loop, java.util.Map.of()); }
    }
    /** A looping sequence of full-screen frames (used by DDLC's animated noise overlay). */
    record AnimatedFrames(List<String> paths, double frameDuration, float alpha) implements ImageValue {
        public AnimatedFrames {
            paths = List.copyOf(paths == null ? List.of() : paths);
            if (frameDuration <= 0 || !Double.isFinite(frameDuration)) frameDuration = 0.1;
            alpha = Math.max(0f, Math.min(1f, alpha));
        }
    }
    /** Ren'Py text displayable configured once and supplied with its text when shown. */
    record ParameterizedText(String style, java.util.Map<String, Object> properties, String text) implements ImageValue {
        public ParameterizedText(String style, java.util.Map<String, Object> properties) {
            this(style, properties, null);
        }
        public ParameterizedText {
            style = style == null || style.isBlank() ? "default" : style;
            properties = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(properties));
        }
        public ParameterizedText withText(String value) { return new ParameterizedText(style, properties, value); }
    }
    /** A Text displayable whose text is fixed when the image is declared. */
    record Text(String text, String style, java.util.Map<String, Object> properties) implements ImageValue {
        public Text {
            text = text == null ? "" : text;
            style = style == null || style.isBlank() ? "default" : style;
            properties = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(properties));
        }
    }
    /** Слои накладываются в порядке списка; w/h = 0 означает «размер первого слоя». */
    record Composite(int w, int h, List<Layer> layers) implements ImageValue {}
    record Layer(int x, int y, String path) {}
    /** im.MatrixColor(child, matrix) / im.Recolor: child is a path, File, Composite or another ColorMatrixImage. */
    record ColorMatrixImage(Object child, ColorMatrix matrix) implements ImageValue {}
}
