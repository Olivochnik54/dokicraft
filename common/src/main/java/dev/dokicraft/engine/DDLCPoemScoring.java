package dev.dokicraft.engine;

import java.util.Locale;

/** First-act poem scoring rules used by DDLC's poem label. */
public final class DDLCPoemScoring {
    public record Outcome(double sayori, double natsuki, double yuri,
                          String winner, boolean routeBonusApplied) {}

    /**
     * Calculates the route winner after twenty word selections.
     * The first poem-response day is chapter 1. Its previous club choice contributes
     * five points before the stable three-character max selection. Later chapters and
     * subsequent playthroughs retain DDLC's Natsuki-vs-Yuri comparison branch.
     */
    public static Outcome calculate(double sayori, double natsuki, double yuri,
                                    long playthrough, long chapter, String previousChoice) {
        boolean bonusApplied = false;
        if (playthrough == 0L && chapter == 1L && previousChoice != null) {
            switch (previousChoice.toLowerCase(Locale.ROOT)) {
                case "sayori" -> { sayori += 5.0; bonusApplied = true; }
                case "natsuki" -> { natsuki += 5.0; bonusApplied = true; }
                case "yuri" -> { yuri += 5.0; bonusApplied = true; }
                default -> { }
            }
        }

        String winner;
        if (playthrough == 0L && chapter == 1L) {
            // Stable ties in the original score map resolve by insertion order:
            // Sayori, then Natsuki, then Yuri (the last tied item wins).
            if (sayori > natsuki && sayori > yuri) winner = "sayori";
            else if (natsuki > yuri) winner = "natsuki";
            else winner = "yuri";
        } else {
            winner = natsuki > yuri ? "natsuki" : "yuri";
        }
        return new Outcome(sayori, natsuki, yuri, winner, bonusApplied);
    }

    private DDLCPoemScoring() {}
}
