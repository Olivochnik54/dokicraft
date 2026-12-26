package dev.dokicraft.test;

import dev.dokicraft.renpy.CharacterDef;
import dev.dokicraft.renpy.PyParser;
import dev.dokicraft.renpy.RenPyVariables;

import java.util.List;
import java.util.Map;

/** Regression coverage for Ren'Py ADVCharacter argument maps exposed on DynamicCharacter. */
public final class Step1266DynamicCharacterWhatArgsSelfTest {
    private static int passed;

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        passed++;
    }

    private static void eq(Object expected, Object actual, String description) {
        check(expected == null ? actual == null : expected.equals(actual),
                description + " (expected=" + expected + ", actual=" + actual + ")");
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) {
        RenPyVariables variables = new RenPyVariables();
        Object value = variables.eval("DynamicCharacter('monika_name', what_color='#ffccdd', "
                + "what_size=31, what_slow_abortable=False, who_bold=True, "
                + "window_background='dialogue-window.png', show_screen='say', cb_name='monika-callback')");
        check(value instanceof CharacterDef, "DynamicCharacter returns a CharacterDef");
        CharacterDef character = (CharacterDef) value;

        Object whatValue = character.getAttr("what_args");
        check(whatValue instanceof Map<?, ?>, "DynamicCharacter.what_args returns a mutable mapping");
        Map<String, Object> whatArgs = (Map<String, Object>) whatValue;
        eq(Boolean.FALSE, whatArgs.get("substitute"), "what_args defaults substitute to False");
        eq("#ffccdd", whatArgs.get("color"), "what_* properties are routed into what_args");
        eq(31L, whatArgs.get("size"), "what_size is routed without its prefix");
        eq(Boolean.FALSE, whatArgs.get("slow_abortable"), "what_slow_abortable is routed to what_args");

        Map<String, Object> whoArgs = (Map<String, Object>) character.getAttr("who_args");
        eq(Boolean.FALSE, whoArgs.get("substitute"), "who_args defaults substitute to False");
        eq(Boolean.TRUE, whoArgs.get("bold"), "who_* properties are routed into who_args");
        Map<String, Object> windowArgs = (Map<String, Object>) character.getAttr("window_args");
        eq("dialogue-window.png", windowArgs.get("background"), "window_* properties are routed into window_args");
        Map<String, Object> showArgs = (Map<String, Object>) character.getAttr("show_args");
        eq("say", showArgs.get("screen"), "show_* properties are routed into show_args");
        Map<String, Object> cbArgs = (Map<String, Object>) character.getAttr("cb_args");
        eq("monika-callback", cbArgs.get("name"), "cb_* properties are routed into cb_args");

        variables.vars.put("probe_character", character);
        eq(31L, variables.eval("probe_character.what_args['size']"),
                "what_args is exposed through Python attribute and mapping access");
        variables.exec(List.of(PyParser.parseSimple(
                "probe_character.what_args['size'] = 35", "what-args-test.rpy", 1)));
        eq(35L, variables.eval("probe_character.what_args['size']"),
                "script code can mutate what_args in place");

        System.out.println("Step1266DynamicCharacterWhatArgsSelfTest: " + passed + " passed, 0 failed");
    }
}
