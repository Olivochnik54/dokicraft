package dev.dokicraft.test;

import dev.dokicraft.renpy.CharacterDef;
import dev.dokicraft.renpy.Py;
import dev.dokicraft.renpy.PyCallable;
import dev.dokicraft.renpy.RenPyVariables;
import dev.dokicraft.renderer.DDLCMenu;
import dev.dokicraft.renderer.RichText;
import dev.dokicraft.renderer.VnSettings;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Regression checks for Step12_58's history API and RichText style parsing. */
public final class Step1258HistoryAndTextSelfTest {
    private static int passed;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) {
        RenPyVariables variables = new RenPyVariables();
        Object globalHistory = variables.vars.get("_history_list");
        check(globalHistory instanceof List<?>, "store._history_list exists from init");
        check(Boolean.TRUE.equals(variables.vars.get("_history")), "store._history defaults to true");
        check(variables.eval("renpy.store._history_list") == globalHistory,
                "renpy.store._history_list references the same live list");

        int monikaColor = 0xFFFF88CC;
        CharacterDef adv = new CharacterDef("Monika", monikaColor, "monika", "", "",
                false, "", "", variables);
        PyCallable addAdv = (PyCallable) adv.getAttr("add_history");
        Object first = addAdv.call(List.of("say", "Monika", "History API works"), Map.of());
        check(first instanceof RenPyVariables.HistoryEntry, "ADVCharacter.add_history returns HistoryEntry");
        check("Monika".equals(Py.str(((RenPyVariables.HistoryEntry) first).getAttr("who"))),
                "ADVCharacter history stores speaker");
        check(monikaColor == ((Number) ((RenPyVariables.HistoryEntry) first).getAttr("who_color")).intValue(),
                "ADVCharacter history stores speaker color");

        variables.vars.put("speaker_name", "Dynamic Monika");
        CharacterDef dynamic = new CharacterDef("speaker_name", 0xFF66CCFF, "monika", "", "",
                true, "", "", variables);
        PyCallable addDynamic = (PyCallable) dynamic.getAttr("add_history");
        Object second = addDynamic.call(List.of("say"), Map.of("what", "dynamic history line"));
        check(second instanceof RenPyVariables.HistoryEntry, "DynamicCharacter.add_history accepts kwargs");
        check("Dynamic Monika".equals(Py.str(((RenPyVariables.HistoryEntry) second).getAttr("who"))),
                "DynamicCharacter resolves its name expression for default who");
        check(((List<?>) globalHistory).size() == 2, "both Character types append to the shared history list");

        variables.vars.put("_history", Boolean.FALSE);
        Object suppressed = addAdv.call(List.of("say", "Monika", "hidden"), Map.of());
        check(suppressed == null && ((List<?>) globalHistory).size() == 2,
                "history is not appended when _history is false");

        RichText.Parsed parsed = RichText.parse(
                "plain {=edited}edited{/=} plain {font=gui/font/y3.ttf}poem{/font} {b}bold{/b}");
        RichText.Run edited = parsed.runs().stream().filter(RichText.Run::edited).findFirst().orElseThrow();
        check(edited.bold(), "{=edited} supplies bold style");
        check(edited.font() != null && edited.font().endsWith("aller_bd.ttf"),
                "edited style requests the optional Aller bold face");
        RichText.Run poem = parsed.runs().stream().filter(r -> r.text().contains("poem")).findFirst().orElseThrow();
        check("gui/font/y3.ttf".equals(poem.font()), "{font=...} preserves explicit font path");
        RichText.Run bold = parsed.runs().stream().filter(r -> r.text().contains("bold")).findFirst().orElseThrow();
        check(bold.bold(), "{b}...{/b} remains supported");

        DDLCMenu.Listener listener = new DDLCMenu.Listener() {
            public void newGame() { }
            public void load(int slot) { }
            public void save(int slot) { }
            public void resume() { }
            public void toMain() { }
            public void quit() { }
            public void settingsChanged() { }
        };
        DDLCMenu menu = new DDLCMenu(listener, new DDLCMenu.SlotProvider() {
            public int slotCount() { return 3; }
            public DDLCMenu.SlotInfo info(int slot) { return new DDLCMenu.SlotInfo(true, "", ""); }
        }, new VnSettings());
        menu.show(DDLCMenu.Screen.PAUSE);
        check(menu.buttonLabels().contains("History"), "pause menu exposes History entry");
        System.out.println("Step1258HistoryAndTextSelfTest: " + passed + " passed, 0 failed");
    }
}
