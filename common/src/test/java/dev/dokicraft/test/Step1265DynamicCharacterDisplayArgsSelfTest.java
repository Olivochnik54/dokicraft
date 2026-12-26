package dev.dokicraft.test;

import dev.dokicraft.renpy.CharacterDef;
import dev.dokicraft.renpy.RenPyVariables;
import dev.dokicraft.renpy.PyParser;

import java.util.Map;

/** Regression test for Ren'Py Character.display_args / DynamicCharacter compatibility. */
public final class Step1265DynamicCharacterDisplayArgsSelfTest {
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
        Object dynamicValue = variables.eval(
                "DynamicCharacter('monika_name', interact=False, afm=True, ctc_position='fixed', slow=False)");
        check(dynamicValue instanceof CharacterDef, "DynamicCharacter creates a CharacterDef");
        CharacterDef character = (CharacterDef) dynamicValue;
        Object displayValue = character.getAttr("display_args");
        check(displayValue instanceof Map<?, ?>, "DynamicCharacter.display_args returns a mapping");

        Map<String, Object> displayArgs = (Map<String, Object>) displayValue;
        eq(Boolean.FALSE, displayArgs.get("interact"), "interact option is preserved");
        eq(Boolean.FALSE, displayArgs.get("slow"), "slow option is preserved");
        eq(Boolean.TRUE, displayArgs.get("afm"), "afm option is preserved");
        eq("fixed", displayArgs.get("ctc_position"), "ctc_position option is preserved");
        check(displayArgs.containsKey("ctc") && displayArgs.containsKey("ctc_pause")
                        && displayArgs.containsKey("ctc_timedpause") && displayArgs.containsKey("all_at_once")
                        && displayArgs.containsKey("with_none") && displayArgs.containsKey("callback")
                        && displayArgs.containsKey("type"),
                "Ren'Py display_args includes the standard display option keys");

        variables.vars.put("probe_character", character);
        eq(Boolean.FALSE, variables.eval("probe_character.display_args['interact']"),
                "display_args is accessible through Ren'Py attribute and mapping syntax");
        variables.exec(java.util.List.of(PyParser.parseSimple(
                "probe_character.display_args['interact'] = True", "display-args-test.rpy", 1)));
        eq(Boolean.TRUE, variables.eval("probe_character.display_args['interact']"),
                "Python scripts can mutate display_args through mapping assignment");

        System.out.println("Step1265DynamicCharacterDisplayArgsSelfTest: " + passed + " passed, 0 failed");
    }
}
