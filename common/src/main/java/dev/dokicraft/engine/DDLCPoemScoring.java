package dev.dokicraft.engine;

import java.util.Locale;

public final class DDLCPoemScoring {
    public record Outcome(double sayori, double natsuki, double yuri,
                          String winner, boolean routeBonusApplied) {}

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
