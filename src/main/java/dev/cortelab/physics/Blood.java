package dev.cortelab.physics;

import java.util.*;

/** Gotas com gravidade que viram manchas e poças nas superfícies, e jatos presos aos ferimentos. */
public final class Blood {
    public static final class Drop {
        public Vec x, v;
        public final float size;
        int age;
        Drop(Vec x, Vec v, float size) { this.x = x; this.v = v; this.size = size; }
    }
    public static final class Splat {
        public final Vec x, normal;
        public float size;
        public int age;
        Splat(Vec x, Vec normal, float size) { this.x = x; this.normal = normal; this.size = size; }
    }
    private static final class Spurt {
        final Body body; final Vec local, dir; int ticks;
        Spurt(Body body, Vec local, Vec dir, int ticks) { this.body = body; this.local = local; this.dir = dir; this.ticks = ticks; }
    }

    public final List<Drop> drops = new ArrayList<>();
    public final List<Splat> splats = new ArrayList<>();
    private final List<Spurt> spurts = new ArrayList<>();
    private final Random random = new Random();

    public void spray(Vec at, Vec dir, int count, double speed) {
        for (int i = 0; i < count && drops.size() < 700; i++) {
            Vec jitter = new Vec(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).mul(speed * 0.3);
            drops.add(new Drop(at, dir.mul(speed * (0.4 + random.nextDouble())).add(jitter),
                    0.025f + random.nextFloat() * 0.035f));
        }
    }

    /** Jato pulsante que acompanha o corpo (artéria rompida). */
    public void spurt(Body body, Vec local, Vec localDir, int ticks) {
        if (spurts.size() < 40) spurts.add(new Spurt(body, local, localDir, ticks));
    }

    public void clear() { drops.clear(); splats.clear(); spurts.clear(); }

    public void tick(CollisionWorld world) {
        spurts.removeIf(s -> {
            int beat = s.ticks % 10;
            if (beat < 4)
                spray(s.body.toWorld(s.local), s.body.q.rotate(s.dir), 2 + s.ticks / 40, 3.5);
            return --s.ticks <= 0;
        });
        drops.removeIf(d -> {
            d.v = d.v.add(new Vec(0, -0.9, 0)).mul(0.97);
            Vec next = d.x.add(d.v.mul(0.05));
            Box region = new Box(next.sub(new Vec(0.1, 0.1, 0.1)), next.add(new Vec(0.1, 0.1, 0.1)));
            for (Box b : world.boxes(region)) {
                if (!b.contains(next)) continue;
                for (int axis = 0; axis < 3; axis++)
                    for (int side = -1; side <= 1; side += 2) {
                        double face = side < 0 ? b.min().get(axis) : b.max().get(axis);
                        if (side * (d.x.get(axis) - face) < 0) continue;
                        Vec at = next.add(Vec.axis(axis, face - next.get(axis) + side * 0.003));
                        splat(at, Vec.axis(axis, side), d.size * 2.2f);
                        return true;
                    }
                return true;
            }
            d.x = next;
            return ++d.age > 100;
        });
        splats.removeIf(s -> ++s.age > 20 * 90);
    }

    private void splat(Vec at, Vec normal, float size) {
        for (Splat s : splats)
            if (s.normal.equals(normal) && s.x.sub(at).length() < s.size) {
                s.size = Math.min(0.7f, s.size + size * 0.12f);
                s.age = 0;
                return;
            }
        if (splats.size() >= 500) splats.remove(0);
        splats.add(new Splat(at, normal, size));
    }
}
