package dev.dokicraft.test;

import dev.dokicraft.engine.DDLCSceneManager;
import dev.dokicraft.renderer.DDLCDialogue;
import dev.dokicraft.renderer.DDLCWordGame;
import dev.dokicraft.renderer.VnSettings;

import java.util.Random;

/** Step 12.78: fixed-rate text reveal, Act 3 glitch names and inline displayable recognition. */
public final class Step1278SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    public static void main(String[] args) {
        VnSettings settings = new VnSettings();
        check(settings.cps == 50, "default Text Speed is 50 characters per second");

        DDLCDialogue d = new DDLCDialogue(settings);
        String text = "x".repeat(200);
        d.say("A", 0xFFFFFFFF, text, false);
        for (int i = 0; i < 60; i++) d.update(1.0 / 60.0);      // exactly one second
        int shown = d.revealedCountForTest();
        check(Math.abs(shown - 50) <= 1, "one second at 50 cps reveals about 50 characters, got " + shown);
        for (int i = 0; i < 60; i++) d.update(1.0 / 60.0);
        check(Math.abs(d.revealedCountForTest() - 100) <= 1, "reveal is linear across frames");

        Random random = new Random(7);
        boolean sawSpace = false, sawSymbol = false, sawKept = false;
        for (int i = 0; i < 200; i++) {
            String g = DDLCWordGame.glitchMonikaName(random, "Monika");
            check(g.codePointCount(0, g.length()) == 6, "glitched name keeps its length");
            for (char c : g.toCharArray()) {
                if (c == ' ') sawSpace = true; else if ("Monika".indexOf(c) >= 0) sawKept = true; else sawSymbol = true;
            }
        }
        check(sawSpace && sawSymbol && sawKept, "glitch names mix spaces, symbols and kept letters");

        check(DDLCSceneManager.isInlineDisplayableExpression("Solid(\"ff0000\")"), "Solid(\"ff0000\") is an inline displayable");
        check(DDLCSceneManager.isInlineDisplayableExpression("Solid(\"#440000\")"), "Solid(\"#440000\") is an inline displayable");
        check(DDLCSceneManager.isInlineDisplayableExpression("Text(\"Now everyone can be happy.\", style=\"sayori_text\")"), "Text(...) is an inline displayable");
        check(!DDLCSceneManager.isInlineDisplayableExpression("monika 1a"), "ordinary names are not inline displayables");

        System.out.println("Step1278SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
