package dev.cortelab.physics;

import java.util.function.DoubleSupplier;

/** Lesões por região. Valores em pontos de dano para uma criatura de 20 de vida. */
public final class Anatomy {
    public static final int HEAD = 0, TORSO = 1, ARM_L = 2, ARM_R = 3, LEG_L = 4, LEG_R = 5, REGIONS = 6;
    public static final int BRAIN = 1, HEART = 2, LUNGS = 4, LIVER = 8, STOMACH = 16, INTESTINES = 32;
    /** Fratura: crânio, costelas, braço (úmero/antebraço), perna (fêmur/tíbia). */
    private static final float[] BONE = {14, 20, 10, 10, 16, 16};
    /** Arrancamento: o pescoço e a coxa resistem mais; o tronco não se solta. */
    private static final float[] TEAR = {32, 1e9f, 24, 24, 36, 36};

    public enum Hit { BLUNT, CUT, CHOP, FALL, BLAST }

    public final float[] bone = new float[REGIONS], flesh = new float[REGIONS];
    public int broken, severed, organs;

    public boolean isBroken(int r) { return (broken & 1 << r) != 0; }
    public boolean isSevered(int r) { return (severed & 1 << r) != 0; }
    /** Pernas inutilizadas: 1 = manca; 2 = não anda, só se arrasta. */
    public static int legsLost(int broken, int severed) {
        return Integer.bitCount((broken | severed) & (1 << LEG_L | 1 << LEG_R));
    }

    /** scale = resistência da criatura (vida máxima / 20). Retorna true se algo novo aconteceu. */
    public boolean damage(int region, float amount, Hit hit, float scale, DoubleSupplier random) {
        float[] k = switch (hit) { // {osso, carne}
            case BLUNT -> new float[]{1f, 0.15f};
            case CUT -> new float[]{0.6f, 1.6f};
            case CHOP -> new float[]{1.5f, 2f};
            case FALL -> new float[]{1.2f, 0.1f};
            case BLAST -> new float[]{1f, 1.3f};
        };
        int before = broken, beforeCut = severed, beforeOrgans = organs;
        bone[region] += amount * k[0] / scale;
        flesh[region] += amount * k[1] / scale;
        if (bone[region] >= BONE[region]) broken |= 1 << region;
        if (flesh[region] >= TEAR[region]) severed |= 1 << region;
        // Uma única pancada muito forte quebra o osso na hora.
        if ((hit == Hit.BLUNT || hit == Hit.CHOP) && amount / scale >= 7) broken |= 1 << region;
        float trauma = bone[region] + flesh[region];
        if (region == HEAD && trauma > BONE[HEAD] * 0.6f && random.getAsDouble() < 0.35) organs |= BRAIN;
        if (region == TORSO && trauma > BONE[TORSO] * 0.5f && random.getAsDouble() < 0.35)
            organs |= new int[]{HEART, LUNGS, LUNGS, LIVER, STOMACH, INTESTINES}[(int) (random.getAsDouble() * 6) % 6];
        return broken != before || severed != beforeCut || organs != beforeOrgans;
    }

    /** Puxão contínuo em um membro. Preso em um bloco, a força não se perde no corpo. */
    public boolean pull(int region, boolean anchored, float scale) {
        if (region == TORSO || isSevered(region)) return false;
        flesh[region] += (anchored ? 5f : 2f) / scale;
        if (flesh[region] >= TEAR[region] * 0.5f) broken |= 1 << region; // desloca antes de rasgar
        if (flesh[region] < TEAR[region]) return false;
        severed |= 1 << region;
        return true;
    }
}
