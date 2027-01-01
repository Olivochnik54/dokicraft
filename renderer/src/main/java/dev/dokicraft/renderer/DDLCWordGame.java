package dev.dokicraft.renderer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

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
    private double monikaStickerElapsed = -1.0;
    private boolean sayoriHappy;
    private boolean natsukiHappy;
    private boolean yuriHappy;
    private Word lastSelected;

    private final Random motionRandom = new Random();
    private final StickerMotion[] stickers = {new StickerMotion(motionRandom), new StickerMotion(motionRandom),
            new StickerMotion(motionRandom), new StickerMotion(motionRandom)};
    public static final int SAYORI = 0, NATSUKI = 1, YURI = 2, MONIKA = 3;
    private boolean secondAct;
    private boolean cutYuri;
    private boolean glitchWords;
    private boolean glitched;
    private boolean rareSeen;
    private boolean rarePending;
    private boolean rareShowing;
    private boolean baaPlayed;

    public void configureStickers(boolean playthroughTwo, long chapter, boolean rareAlreadySeen) {
        secondAct = actTwo && playthroughTwo;
        cutYuri = secondAct && chapter == 2L;
        glitchWords = secondAct && chapter >= 1L;
        rareSeen = rareAlreadySeen;
    }

    public StickerMotion sticker(int who) { return stickers[who]; }
    public boolean cutYuri() { return cutYuri; }
    public boolean glitched() { return glitched; }
    public boolean rareSticker() { return rareShowing && stickers[YURI].hopping(); }
    public boolean consumeRareSticker() {
        boolean pending = rarePending;
        rarePending = false;
        return pending;
    }
    public boolean takeBaa() {
        if (baaPlayed || motionRandom.nextInt(11) != 0) return false;
        baaPlayed = true;
        return true;
    }

    private void react(Word selected) {
        if (glitched || actThree) return;
        if (selected.glitch()) {
            glitched = true;
            return;
        }
        if (!actTwo) {
            if (selected.sayori() >= 3.0) stickers[SAYORI].hop();
            if (selected.natsuki() >= 3.0) stickers[NATSUKI].hop();
            if (selected.yuri() >= 3.0) stickers[YURI].hop();
        } else if (cutYuri && motionRandom.nextInt(11) == 0) {
            stickers[MONIKA].hop();
        } else if (selected.natsuki() > selected.yuri()) {
            stickers[NATSUKI].hop();
        } else {
            rareShowing = secondAct && !rareSeen && motionRandom.nextInt(101) == 0;
            if (rareShowing) {
                rareSeen = true;
                rarePending = true;
            }
            stickers[YURI].hop();
        }
    }

    public DDLCWordGame(List<Word> wordSource, Random random) {
        this(wordSource, random, true, false);
    }

    public DDLCWordGame(List<Word> wordSource, Random random, boolean showIntro) {
        this(wordSource, random, showIntro, false);
    }

    public DDLCWordGame(List<Word> wordSource, Random random, boolean showIntro, boolean actTwo) {
        this(wordSource, random, showIntro, actTwo, false);
    }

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
    private String monikaName = "Monika";
    public void setMonikaName(String name) {
        if (name != null && !name.isBlank()) monikaName = name.strip();
        if (actThree && phase != Phase.COMPLETE && progress == 1) nextChoices();
    }

    private static final String GLITCH_SYMBOLS = "!@#$%^&*()_+-=[]{};:<>?/\\|~`0123456789\u2588\u2593\u2592\u2591\u00a7\u00b6\u2020\u2021\u221e";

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
        selectedIndex = selectedIndex < 0 ? (delta > 0 ? 0 : choices.size() - 1)
                : Math.floorMod(selectedIndex + delta, choices.size());
    }

    public void select(int index) {
        selectedIndex = phase == Phase.WORDS && index >= 0 && index < choices.size() ? index : -1;
    }

    public Word choose(int index) {
        if (phase != Phase.WORDS) return null;
        if (index < 0 || index >= choices.size()) return null;
        Word selected = choices.get(index);
        lastSelected = selected;
        react(selected);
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
        for (StickerMotion motion : stickers) motion.update(Math.max(0.0, dt));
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
                for (int attempt = 0; attempt < 64 && !seen.add(candidate); attempt++)
                    candidate = glitchMonikaName(random, monikaName);
                choices.add(new Word(candidate, 0, 0, 0, true));
            }
        } else {
            Collections.shuffle(remaining, random);
            for (int i = 0; i < CHOICES_PER_TURN; i++) {
                if (glitchWords && !glitched && progress < WORDS_PER_POEM && motionRandom.nextInt(401) == 0) {
                    StringBuilder noise = new StringBuilder();
                    for (int c = 0; c < 80; c++)
                        noise.appendCodePoint(GLITCH_SYMBOLS.codePointAt(motionRandom.nextInt(GLITCH_SYMBOLS.length())));
                    choices.add(new Word(noise.toString(), 0, 0, 0, true));
                } else choices.add(remaining.remove(remaining.size() - 1));
            }
        }
        selectedIndex = -1;
    }
}
