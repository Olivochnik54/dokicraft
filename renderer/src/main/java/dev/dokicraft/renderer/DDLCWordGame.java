package dev.dokicraft.renderer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Minimal, non-animated DDLC poem minigame model.
 * Words are read from the user's local poemwords.txt by the Ren'Py init scripts;
 * this class only presents ten choices per turn and accumulates their point values.
 */
public final class DDLCWordGame {
    public record Word(String text, double sayori, double natsuki, double yuri, boolean glitch) {
        public Word {
            text = text == null ? "" : text;
        }
    }

    public enum Phase { INTRO, WORDS, COMPLETE }

    private static final int WORDS_PER_POEM = 20;
    private static final int CHOICES_PER_TURN = 10;
    private static final String[] ACT_THREE_GLITCH_WORDS = {
            "M0N1K4", "M0N!KA", "MON1K4", "M0NIKA", "M0N!K4",
            "M0n1kA", "MON!K4", "M0N1KA", "M0N!kA", "M0N1k4"
    };

    private final List<Word> remaining;
    private final Random random;
    private final boolean actTwo;
    private final boolean actThree;
    private final boolean monikaGlitchSticker;
    private final List<Word> choices = new ArrayList<>(CHOICES_PER_TURN);
    private Phase phase = Phase.INTRO;
    private int progress = 1;
    private int selectedIndex;
    private double sayoriPoints;
    private double natsukiPoints;
    private double yuriPoints;
    private double reactionTimer;
    /** Seconds elapsed in the rare Act 2 Monika sticker pop-up; -1 means hidden/finished. */
    private double monikaStickerElapsed = -1.0;
    private boolean sayoriHappy;
    private boolean natsukiHappy;
    private boolean yuriHappy;
    private Word lastSelected;

    public DDLCWordGame(List<Word> wordSource, Random random) {
        this(wordSource, random, true, false);
    }

    /**
     * @param showIntro true only for the first poem in a fresh playthrough; later poems
     *                  begin directly with their word choices, as in DDLC.
     */
    public DDLCWordGame(List<Word> wordSource, Random random, boolean showIntro) {
        this(wordSource, random, showIntro, false);
    }

    /** Act 2 removes words which award points only to Sayori and never selects her sticker. */
    public DDLCWordGame(List<Word> wordSource, Random random, boolean showIntro, boolean actTwo) {
        this(wordSource, random, showIntro, actTwo, false);
    }

    /** Act 3 replaces the ordinary vocabulary with ten distinct Monika glitch variants. */
    public DDLCWordGame(List<Word> wordSource, Random random, boolean showIntro, boolean actTwo, boolean actThree) {
        this.random = random == null ? new Random() : random;
        this.actThree = actThree;
        this.actTwo = actTwo && !actThree;
        this.monikaGlitchSticker = this.actTwo && this.random.nextInt(11) == 0;
        this.monikaStickerElapsed = this.monikaGlitchSticker ? 0.0 : -1.0;
        List<Word> usable = new ArrayList<>();
        if (wordSource != null) {
            for (Word word : wordSource) {
                if (word == null) continue;
                boolean pureSayori = word.sayori() > 0.0 && word.natsuki() <= 0.0
                        && word.yuri() <= 0.0 && !word.glitch();
                if (!this.actTwo && !actThree || this.actTwo && !pureSayori) usable.add(word);
            }
        }
        int minimum = actThree ? 1 : this.actTwo ? CHOICES_PER_TURN : CHOICES_PER_TURN * WORDS_PER_POEM;
        if (!actThree && usable.size() < minimum)
            throw new IllegalArgumentException("DDLC poem word list has only " + usable.size()
                    + " usable words; at least " + minimum + " are required");
        // Act 2 filtering can leave fewer than 200 source words. The game still
        // needs 20 rounds of ten options, so recycle the filtered pool rather than
        // reintroducing Sayori-only words or failing halfway through the minigame.
        this.remaining = new ArrayList<>(usable);
        if (this.actTwo) {
            while (this.remaining.size() < CHOICES_PER_TURN * WORDS_PER_POEM)
                this.remaining.addAll(usable);
        }
        if (!showIntro) {
            phase = Phase.WORDS;
            nextChoices();
        }
    }

    public Phase phase() { return phase; }
    public int progress() { return progress; }
    public int totalWords() { return WORDS_PER_POEM; }
    public int selectedIndex() { return selectedIndex; }
    public List<Word> choices() { return List.copyOf(choices); }
    public double sayoriPoints() { return sayoriPoints; }
    public double natsukiPoints() { return natsukiPoints; }
    public double yuriPoints() { return yuriPoints; }
    public Word lastSelected() { return lastSelected; }
    public boolean isComplete() { return phase == Phase.COMPLETE; }
    public boolean actTwo() { return actTwo; }
    public boolean actThree() { return actThree; }
    public boolean monikaGlitchSticker() { return monikaGlitchSticker; }
    /** Name used for Act 3's generated words; the engine may set a localized Monika name. */
    private String monikaName = "Monika";
    public void setMonikaName(String name) {
        if (name != null && !name.isBlank()) monikaName = name.strip();
        if (actThree && phase != Phase.COMPLETE && progress == 1) nextChoices();
    }

    private static final String GLITCH_SYMBOLS = "!@#$%^&*()_+-=[]{};:<>?/\\|~`0123456789\u2588\u2593\u2592\u2591\u00a7\u00b6\u2020\u2021\u221e";

    /**
     * Per-character Act 3 corruption of the name: each symbol has a 25% chance to become a
     * space, otherwise a 25% chance to become a random glitch symbol, otherwise it is kept.
     */
    public static String glitchMonikaName(Random random, String name) {
        StringBuilder out = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); ) {
            int cp = name.codePointAt(i);
            i += Character.charCount(cp);
            if (random.nextInt(4) == 0) out.append(' ');
            else if (random.nextInt(4) == 0) out.appendCodePoint(GLITCH_SYMBOLS.codePointAt(random.nextInt(GLITCH_SYMBOLS.length())));
            else out.appendCodePoint(cp);
        }
        return out.toString();
    }

    public static List<String> actThreeGlitchWords() { return List.of(ACT_THREE_GLITCH_WORDS.clone()); }
    /** Virtual Y for the 0.5-second bottom-edge Monika pop-in animation. */
    public float monikaStickerY() {
        if (!monikaGlitchSticker || monikaStickerElapsed < 0.0) return 735f;
        double t = Math.min(0.5, monikaStickerElapsed);
        if (t < 0.12) {
            double p = t / 0.12;
            p = 1.0 - Math.pow(1.0 - p, 3.0);
            return (float) (735.0 - 95.0 * p);
        }
        if (t < 0.38) return 640f;
        double p = (t - 0.38) / 0.12;
        p = p * p * p;
        return (float) (640.0 + 95.0 * p);
    }

    public void begin() {
        if (phase != Phase.INTRO) return;
        phase = Phase.WORDS;
        nextChoices();
    }

    public void moveSelection(int delta) {
        if (phase != Phase.WORDS || choices.isEmpty()) return;
        selectedIndex = Math.floorMod(selectedIndex + delta, choices.size());
    }

    public Word choose(int index) {
        if (phase != Phase.WORDS) return null;
        if (index < 0 || index >= choices.size()) return null;
        Word selected = choices.get(index);
        lastSelected = selected;
        sayoriPoints += selected.sayori();
        natsukiPoints += selected.natsuki();
        yuriPoints += selected.yuri();
        sayoriHappy = selected.sayori() >= 3.0;
        natsukiHappy = selected.natsuki() >= 3.0;
        yuriHappy = selected.yuri() >= 3.0;
        reactionTimer = (sayoriHappy || natsukiHappy || yuriHappy) ? 0.65 : 0.0;
        progress++;
        if (progress > WORDS_PER_POEM) {
            phase = Phase.COMPLETE;
            choices.clear();
        } else {
            nextChoices();
        }
        return selected;
    }

    public void update(double dt) {
        if (monikaStickerElapsed >= 0.0) {
            monikaStickerElapsed += Math.max(0.0, dt);
            if (monikaStickerElapsed >= 0.5) monikaStickerElapsed = -1.0;
        }
        if (reactionTimer > 0) {
            reactionTimer = Math.max(0, reactionTimer - Math.max(0, dt));
            if (reactionTimer == 0) {
                sayoriHappy = false;
                natsukiHappy = false;
                yuriHappy = false;
            }
        }
    }

    public boolean sayoriHappy() { return sayoriHappy; }
    public boolean natsukiHappy() { return natsukiHappy; }
    public boolean yuriHappy() { return yuriHappy; }

    private void nextChoices() {
        choices.clear();
        if (actThree) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < CHOICES_PER_TURN; i++) {
                String candidate = glitchMonikaName(random, monikaName);
                // The ten choices on screen must differ; retry a bounded number of times.
                for (int attempt = 0; attempt < 64 && !seen.add(candidate); attempt++)
                    candidate = glitchMonikaName(random, monikaName);
                choices.add(new Word(candidate, 0, 0, 0, true));
            }
        } else {
            Collections.shuffle(remaining, random);
            for (int i = 0; i < CHOICES_PER_TURN; i++) choices.add(remaining.remove(remaining.size() - 1));
        }
        selectedIndex = 0;
    }
}
