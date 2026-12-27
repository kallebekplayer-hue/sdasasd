package dev.cortelab;

import dev.cortelab.physics.*;
import java.util.ArrayList;
import java.util.List;

/** Testes do motor sem Minecraft: ./gradlew physicsTest */
public final class PhysicsTest {
    static final Box FLOOR = new Box(new Vec(-50, -1, -50), new Vec(50, 0, 50));
    static int failures;

    static CollisionWorld world(Box... boxes) {
        return region -> java.util.Arrays.stream(boxes).filter(region::intersects).toList();
    }
    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "OK    " : "FALHA ") + name + " (" + detail + ")");
        if (!ok) failures++;
    }
    static List<Face> cube(double cx, double cy, double cz, double hx, double hy, double hz) {
        return Face.box(new Vec(cx / 16, cy / 16, cz / 16), new Vec(hx / 16, hy / 16, hz / 16), -1, true);
    }
    static List<List<Face>> humanoid(double up) {
        double y = up * 16;
        return List.of(cube(0, 18 + y, 0, 4, 6, 2), cube(0, 28 + y, 0, 4, 4, 4), cube(0, 28 + y, 0, 4.5, 4.5, 4.5),
                cube(-6, 18 + y, 0, 2, 6, 2), cube(6, 18 + y, 0, 2, 6, 2),
                cube(-2, 6 + y, 0, 2, 6, 2), cube(2, 6 + y, 0, 2, 6, 2));
    }
    static List<List<Face>> quadruped() {
        return List.of(cube(0, 12, 0, 6, 5, 8), cube(0, 16, 11, 4, 4, 3), cube(-4, 4, -6, 2, 4, 2),
                cube(4, 4, -6, 2, 4, 2), cube(-4, 4, 6, 2, 4, 2), cube(4, 4, 6, 2, 4, 2));
    }
    static void run(PhysicsWorld w, int ticks) {
        for (int i = 0; i < ticks; i++) w.tick(world(FLOOR), List.of());
    }
    static double volume(Ragdoll r) { return r.bodies.stream().mapToDouble(b -> b.volume).sum(); }
    static double lowest(Ragdoll r) {
        return r.bodies.stream().mapToDouble(Body::lowestPoint).min().orElseThrow();
    }
    static boolean finite(PhysicsWorld w) {
        return w.ragdolls.stream().flatMap(r -> r.bodies.stream())
                .allMatch(b -> Double.isFinite(b.x.length()) && b.x.length() < 100);
    }
    static PhysicsWorld with(List<List<Face>> cubes) {
        PhysicsWorld w = new PhysicsWorld();
        w.ragdolls.add(Ragdoll.fromCubes(cubes, Vec.ZERO));
        return w;
    }

    public static void main(String[] args) {
        for (var model : List.of(humanoid(0), quadruped(), humanoid(8))) {
            PhysicsWorld w = with(model);
            Ragdoll r = w.ragdolls.get(0);
            check("esqueleto é uma árvore", r.joints.size() == r.bodies.size() - 1, r.bodies.size() + " partes");
            run(w, 300);
            double error = r.joints.stream().mapToDouble(Joint::error).max().orElse(0);
            check("juntas unidas", error < 0.08, "erro " + error);
            check("acima do chão", lowest(r) > -0.08, "mínimo " + lowest(r));
        }

        Vec[][] planes = {{new Vec(0, 1.1, 0), new Vec(0, 1, 0)}, {new Vec(0.05, 1, 0), new Vec(1, 1, 0.3).normalized()},
                {new Vec(0.05, 1, 0), new Vec(1, 0, 0)}};
        for (Vec[] plane : planes) {
            PhysicsWorld w = with(humanoid(0));
            Ragdoll r = w.ragdolls.get(0);
            double before = volume(r);
            int parts = r.bodies.size(), cuts = 0;
            for (Body b : List.copyOf(r.bodies)) if (w.split(r, b, plane[0], plane[1])) cuts++;
            check("corte divide", cuts > 0 && r.bodies.size() == parts + cuts, cuts + " cortes");
            check("corte conserva volume", Math.abs(volume(r) - before) < before * 0.01, before + " -> " + volume(r));
            run(w, 200);
            check("pedaços estáveis", finite(w) && lowest(r) > -0.1, "mínimo " + lowest(r));
        }

        PhysicsWorld w = with(humanoid(0));
        Ragdoll r = w.ragdolls.get(0);
        for (int i = 0; i < 6; i++)
            w.slash(new Vec(0, 0.3 + i * 0.25, -3), new Vec(0, 0, 1), new Vec(0, 1, 0.1 * i).normalized(), 8, 3);
        run(w, 100);
        check("múltiplos cortes", r.bodies.size() > 10 && finite(w), r.bodies.size() + " pedaços");

        w = with(humanoid(0));
        r = w.ragdolls.get(0);
        r.classify(new Vec(0, 0, 1), new Vec(1, 0, 0));
        check("anatomia do humanoide", r.bodies.get(0).x.y() < 1.3 && r.part(Anatomy.HEAD).x.y() > 1.5
                && r.part(Anatomy.ARM_L) != null && r.part(Anatomy.ARM_R) != null
                && r.part(Anatomy.LEG_L) != null && r.part(Anatomy.LEG_R) != null, r.bodies.size() + " partes");
        check("fratura parte o osso", w.fracture(r, Anatomy.LEG_L) && r.bodies.size() == 7 && r.joints.size() == 6,
                r.bodies.size() + " corpos, " + r.joints.size() + " juntas");
        Ragdoll arm = w.severRegion(r, Anatomy.ARM_R);
        check("membro arrancado vira peça solta", arm != null && arm.bodies.size() == 1 && r.bodies.size() == 6, "ok");
        Ragdoll leg = w.severRegion(r, Anatomy.LEG_L);
        check("perna fraturada sai inteira", leg != null && leg.bodies.size() == 2, "ok");
        w.organs(new Vec(2, 1, 0), false);
        for (int i = 0; i < 80; i++) {
            w.pins.clear();
            w.pins.add(new PhysicsWorld.Pin(r.part(Anatomy.ARM_L), Vec.ZERO, new Vec(0, 3, 0), 0.6, false));
            run(w, 1);
        }
        check("preso na mão", r.part(Anatomy.ARM_L).x.sub(new Vec(0, 3, 0)).length() < 0.15,
                "distância " + r.part(Anatomy.ARM_L).x.sub(new Vec(0, 3, 0)).length());
        check("órgãos e peças estáveis", finite(w), "ok");

        Anatomy a1 = new Anatomy();
        java.util.Random rnd = new java.util.Random(1);
        for (int i = 0; i < 10; i++) a1.damage(Anatomy.ARM_L, 1, Anatomy.Hit.BLUNT, 1, rnd::nextDouble);
        check("socos quebram o braço sem arrancar", a1.isBroken(Anatomy.ARM_L) && !a1.isSevered(Anatomy.ARM_L), "ok");
        Anatomy strong = new Anatomy();
        strong.damage(Anatomy.LEG_R, 8, Anatomy.Hit.BLUNT, 1, rnd::nextDouble);
        check("pancada forte fratura na hora", strong.isBroken(Anatomy.LEG_R), "ok");
        check("uma perna manca, duas derrubam", Anatomy.legsLost(1 << Anatomy.LEG_L, 0) == 1
                && Anatomy.legsLost(1 << Anatomy.LEG_L, 1 << Anatomy.LEG_R) == 2, "ok");
        int free = 0, anchored = 0;
        Anatomy a2 = new Anatomy(), a3 = new Anatomy();
        do free++; while (!a2.pull(Anatomy.LEG_L, false, 1));
        do anchored++; while (!a3.pull(Anatomy.LEG_L, true, 1));
        check("preso no bloco arranca mais rápido", anchored < free, anchored + " < " + free);

        Blood blood = new Blood();
        blood.spray(new Vec(0, 1, 0), new Vec(1, 0, 0), 100, 3);
        for (int i = 0; i < 60; i++) blood.tick(world(FLOOR));
        check("sangue mancha o chão", !blood.splats.isEmpty() && blood.drops.isEmpty(), blood.splats.size() + " manchas");

        PhysicsWorld many = new PhysicsWorld();
        for (int i = 0; i < 16; i++) many.ragdolls.add(Ragdoll.fromCubes(humanoid(i / 4 * 2.2 + 0.5), Vec.ZERO));
        run(many, 20);
        long t0 = System.nanoTime();
        run(many, 100);
        System.out.printf("Custo médio com 16 ragdolls: %.2f ms/tick%n", (System.nanoTime() - t0) / 1e8);
        check("muitos ragdolls estáveis", finite(many), "sem NaN");

        if (failures > 0) throw new AssertionError(failures + " falha(s)");
    }
}
