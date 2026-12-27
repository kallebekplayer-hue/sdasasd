package dev.cortelab.client;

import dev.cortelab.CorteLab;
import dev.cortelab.Network;
import dev.cortelab.physics.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.*;

@Mod.EventBusSubscriber(modid = CorteLab.ID, value = Dist.CLIENT)
public final class ClientRagdolls {
    private static final int MAX = 24, LIFETIME = 20 * 180;

    static final PhysicsWorld WORLD = new PhysicsWorld();
    static final Blood BLOOD = new Blood();
    static boolean debug, gore = true;
    private static ClientLevel level;
    private static long time;
    private static boolean crawling;

    /** Hematoma visto em criatura de pé: posição relativa ao corpo. */
    record Mark(Vec offset, Vec normal, float size) {}

    static final class Track {
        Network.State state;
        Ragdoll doll;
        /** Pose de cada parte em relação aos pés, no momento da captura. */
        final Map<Body, Vec> restX = new HashMap<>();
        final Map<Body, Quat> restQ = new HashMap<>();
        float restYaw;
        int appliedSevered, appliedBroken, appliedOrgans;
        boolean dead, simulated;
        double lastY;
        final List<Mark> marks = new ArrayList<>();
    }
    static final Map<Integer, Track> TRACKS = new HashMap<>();

    record Speech(String key, int ticks) {}
    static final Map<Integer, Speech> SPEECH = new HashMap<>();
    private static final String[] SAY_KEYS = {"hurt", "flee", "one_leg", "two_legs", "arm", "severed", "grabbed",
            "nailed", "witness", "fall", "angry"};

    /** Ação local sobre um corpo morto (o servidor já não tem a entidade). */
    static final class Corpse {
        final Anatomy anatomy = new Anatomy();
    }
    static final Map<Ragdoll, Corpse> CORPSES = new IdentityHashMap<>();

    static Vec vec(Vec3 v) { return new Vec(v.x, v.y, v.z); }

    public static void state(Network.State s) {
        syncLevel();
        if (level == null) return;
        track(s.id()).state = s;
    }

    public static void fx(Network.Fx m) {
        syncLevel();
        if (level == null) return;
        switch (m.type()) {
            case HIT -> hit(m);
            case EXPLODE -> WORLD.explode(vec(m.point()), 8, m.value());
            case SAY -> SPEECH.put(m.id(), new Speech("cortelab.say." + SAY_KEYS[m.kind()] + "." + (int) m.value(), 60));
            case CLEAR -> { // mantém as lesões (e o HUD)
                WORLD.ragdolls.clear();
                WORLD.pins.clear();
                BLOOD.clear();
                CORPSES.clear();
                TRACKS.values().forEach(t -> t.doll = null);
                Controls.reset();
            }
            case DEBUG -> debug = !debug;
            case GORE -> gore = !gore;
            case QUALITY -> WORLD.substeps = (int) m.value();
        }
    }

    private static Track track(int id) { return TRACKS.computeIfAbsent(id, i -> new Track()); }

    private static boolean bleeds(LivingEntity e) { return gore && !(e instanceof AbstractSkeleton); }

    private static void hit(Network.Fx m) {
        if (!(level.getEntity(m.id()) instanceof LivingEntity e)) return;
        Track t = track(m.id());
        Vec point = vec(m.point()), dir = vec(m.dir()).normalized();
        Anatomy.Hit kind = Anatomy.Hit.values()[m.kind()];
        if (bleeds(e)) {
            int amount = (int) (m.value() * (kind == Anatomy.Hit.BLUNT ? 4 : 14));
            BLOOD.spray(point, dir.mul(kind == Anatomy.Hit.BLUNT ? 1 : -1), Math.min(120, amount), 3);
        }
        if (t.doll != null) {
            var aim = WORLD.aim(point.sub(dir.mul(1.5)), dir, 4);
            if (aim != null && aim.ragdoll() == t.doll) {
                if (kind == Anatomy.Hit.BLUNT) bruise(aim.body(), aim.point(), dir.mul(-1));
                aim.body().impulse(aim.point().sub(aim.body().x), dir.mul(m.value() * 3));
                t.doll.wake();
            }
        } else if (kind == Anatomy.Hit.BLUNT) {
            // Acha o ponto exato no modelo atual da criatura.
            Vec from = point.sub(dir.mul(1.5)), best = null, normal = null;
            double near = 4;
            for (List<Face> cube : ModelCapture.capture(e))
                for (Face f : cube) {
                    Vec n = f.normal();
                    double denom = n.dot(dir);
                    if (Math.abs(denom) < 1e-4) continue;
                    double d = n.dot(f.p()[0].sub(from)) / denom;
                    Vec at = from.add(dir.mul(d));
                    if (d > 0 && d < near && inside(f, at)) {
                        near = d;
                        best = at;
                        normal = denom > 0 ? n.mul(-1) : n;
                    }
                }
            if (best != null) {
                Quat inv = Quat.aroundY(Math.toRadians(e.yBodyRot));
                if (t.marks.size() >= 20) t.marks.remove(0);
                t.marks.add(new Mark(inv.rotate(best.sub(vec(e.position()))), inv.rotate(normal),
                        0.07f + Math.min(0.08f, m.value() * 0.01f)));
            }
        }
    }

    private static boolean inside(Face f, Vec p) {
        Vec n = f.normal();
        int sign = 0;
        for (int i = 0; i < f.p().length; i++) {
            Vec a = f.p()[i], b = f.p()[(i + 1) % f.p().length];
            int s = (int) Math.signum(b.sub(a).cross(p.sub(a)).dot(n));
            if (s != 0 && sign != 0 && s != sign) return false;
            if (s != 0) sign = s;
        }
        return true;
    }

    /** Mancha roxa colada na superfície, em camadas. */
    static void bruise(Body body, Vec worldPoint, Vec worldNormal) {
        Vec p = body.toLocal(worldPoint), n = body.q.conjugate().rotate(worldNormal).normalized();
        Vec a = n.cross(Math.abs(n.y()) < 0.9 ? new Vec(0, 1, 0) : new Vec(1, 0, 0)).normalized(), b = n.cross(a);
        int[] colors = {0x70603070, 0x9038183F, 0xA0601030};
        for (int layer = 0; layer < 3; layer++) {
            double size = 0.11 - layer * 0.032;
            Vec[] ring = new Vec[7];
            for (int i = 0; i < 7; i++) {
                double angle = i * Math.PI * 2 / 7, r = size * (0.75 + 0.35 * Math.abs(Math.sin(angle * 3 + p.x() * 40)));
                ring[i] = p.add(n.mul(0.004 + layer * 0.001)).add(a.mul(Math.cos(angle) * r)).add(b.mul(Math.sin(angle) * r));
            }
            body.faces.add(Face.flat(colors[layer], false, ring));
        }
        if (body.faces.size() > 600) body.faces.remove(body.faces.size() / 2);
    }

    private static Ragdoll create(LivingEntity e, Track t, Vec velocity) {
        if (e.isInvisible() || e instanceof ArmorStand) return null;
        var cubes = ModelCapture.capture(e);
        if (cubes.isEmpty()) return null;
        Ragdoll r = Ragdoll.fromCubes(cubes, velocity);
        if (r.bodies.isEmpty()) return null;
        t.simulated = false;
        double yaw = Math.toRadians(e.yBodyRot);
        r.classify(new Vec(-Math.sin(yaw), 0, Math.cos(yaw)), new Vec(Math.cos(yaw), 0, Math.sin(yaw)));
        while (WORLD.ragdolls.size() >= MAX) WORLD.ragdolls.remove(0);
        WORLD.ragdolls.add(r);
        t.doll = r;
        t.restYaw = e.yBodyRot;
        t.restX.clear();
        t.restQ.clear();
        for (Body b : r.bodies) {
            t.restX.put(b, b.x.sub(vec(e.position())));
            t.restQ.put(b, b.q);
        }
        // Lesões antigas são reaplicadas sem gerar novas peças soltas.
        t.appliedBroken = t.appliedOrgans = t.appliedSevered = 0;
        if (t.state != null) {
            for (int i = 0; i < Anatomy.REGIONS; i++)
                if ((t.state.severed() & 1 << i) != 0) {
                    Ragdoll piece = WORLD.severRegion(r, i);
                    if (piece != null) WORLD.ragdolls.remove(piece);
                }
            t.appliedSevered = t.state.severed();
            t.appliedOrgans = t.state.organs();
            WORLD.wounds.clear();
        }
        return r;
    }

    private static void injuries(LivingEntity e, Track t, boolean simulate) {
        var s = t.state;
        for (int i = 0; i < Anatomy.REGIONS; i++) {
            int bit = 1 << i;
            if ((s.severed() & bit) != 0 && (t.appliedSevered & bit) == 0) {
                Body part = t.doll.part(i);
                if (part != null) {
                    Vec at = part.x;
                    WORLD.severRegion(t.doll, i);
                    if (bleeds(e)) BLOOD.spray(at, new Vec(0, 1, 0), 140, 4);
                }
            }
            // A fratura divide a malha; só em corpo simulado (de pé, a pose mostra o mancar).
            if (simulate && (s.broken() & bit) != 0 && (t.appliedBroken & bit) == 0 && (s.severed() & bit) == 0) {
                WORLD.fracture(t.doll, i);
                t.appliedBroken |= bit;
            }
        }
        int fresh = s.organs() & ~t.appliedOrgans;
        if (fresh != 0 && bleeds(e) && (t.doll.part(Anatomy.TORSO) != null)) {
            // Órgãos só saem se o corpo estiver aberto (algum membro arrancado ou morto).
            if (s.severed() != 0 || e.isDeadOrDying())
                WORLD.organs(t.doll.part(Anatomy.TORSO).x, (fresh & Anatomy.BRAIN) != 0);
        }
        t.appliedSevered = s.severed();
        t.appliedOrgans = s.organs();
    }

    static void clear() {
        WORLD.ragdolls.clear();
        WORLD.pins.clear();
        WORLD.wounds.clear();
        BLOOD.clear();
        TRACKS.clear();
        CORPSES.clear();
        SPEECH.clear();
        Controls.reset();
    }

    private static void syncLevel() {
        ClientLevel now = Minecraft.getInstance().level;
        if (now != level) {
            clear();
            level = now;
        }
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        syncLevel();
        if (level == null || mc.player == null || mc.isPaused()) return;
        time++;
        SPEECH.replaceAll((id, s) -> new Speech(s.key(), s.ticks() - 1));
        SPEECH.values().removeIf(s -> s.ticks() <= 0);
        WORLD.pins.clear();
        watch(mc);
        Track own = TRACKS.get(mc.player.getId());
        boolean legs = own != null && own.state != null
                && Anatomy.legsLost(own.state.broken(), own.state.severed()) == 2;
        if (legs || crawling) ClientCamera.crawlPose(mc, legs);
        crawling = legs;
        Controls.tick(mc);
        WORLD.ragdolls.removeIf(r -> r.age > LIFETIME);
        CORPSES.keySet().retainAll(new HashSet<>(WORLD.ragdolls));
        List<Box> pushers = new ArrayList<>();
        Track self = TRACKS.get(mc.player.getId());
        if (!mc.player.isSpectator() && !Controls.grabbing() && (self == null || self.doll == null))
            pushers.add(box(mc.player.getBoundingBox()));
        WORLD.tick(ClientRagdolls::blocks, pushers);
        wounds();
        BLOOD.tick(ClientRagdolls::blocks);
    }

    private static void wounds() {
        if (gore)
            for (Vec at : WORLD.wounds) {
                BLOOD.spray(at, new Vec(0, 1, 0), 60, 3);
                var aim = WORLD.aim(at.add(new Vec(0, 0.6, 0)), new Vec(0, -1, 0), 1.2);
                if (aim != null) {
                    Body b = aim.body();
                    BLOOD.spurt(b, b.toLocal(at), b.q.conjugate().rotate(at.sub(b.x).normalized()), 100);
                }
            }
        WORLD.wounds.clear();
    }

    /** Decide, para cada criatura, se ela é simulada, posada, arrastando ou normal. */
    private static void watch(Minecraft mc) {
        Set<Integer> seen = new HashSet<>();
        for (var entity : level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity e)) continue;
            seen.add(e.getId());
            Track t = track(e.getId());
            var s = t.state;
            double dy = e.getY() - t.lastY;
            t.lastY = e.getY();
            boolean dead = e.isDeadOrDying();
            boolean down = s != null && s.ragdoll();
            int legs = s == null ? 0 : Anatomy.legsLost(s.broken(), s.severed());
            boolean crawl = legs == 2;
            boolean maimed = s != null && (s.severed() != 0 || legs == 1);
            // Em pé e inteiro em primeira pessoa: o próprio corpo não é desenhado.
            boolean self = e == mc.player && mc.options.getCameraType().isFirstPerson() && !down && !dead;

            if (t.dead && !dead) { // renasceu
                t.dead = false;
                t.doll = null;
                t.state = null;
                t.marks.clear();
                continue;
            }
            if (t.dead) continue;
            if (self || !(dead || down || crawl || maimed)) {
                if (t.doll != null) {
                    WORLD.ragdolls.remove(t.doll); // as peças soltas continuam no chão
                    t.doll = null;
                }
                continue;
            }
            if (t.doll != null && !WORLD.ragdolls.contains(t.doll)) t.doll = null;
            boolean simulate = dead || down || crawl;
            // Ao se levantar, a malha é capturada de novo na pose em pé.
            if (!simulate && t.doll != null && t.simulated) {
                WORLD.ragdolls.remove(t.doll);
                t.doll = null;
            }
            if (t.doll == null && create(e, t, new Vec(e.getDeltaMovement().x * 20, dy * 20,
                    e.getDeltaMovement().z * 20)) == null) continue;
            t.simulated = simulate;
            if (s != null) injuries(e, t, simulate);
            t.doll.age = 0;
            if (dead) {
                t.dead = true;
                t.doll.posed = false;
                Corpse corpse = new Corpse();
                if (s != null) corpse.anatomy.severed = s.severed();
                CORPSES.put(t.doll, corpse);
                continue;
            }
            if (down) {
                t.doll.posed = false;
                drive(e, t);
            } else if (crawl) {
                t.doll.posed = false;
                crawl(e, t);
            } else pose(e, t);
        }
        // Corpos de criaturas que sumiram continuam no mundo, como cadáveres.
        TRACKS.entrySet().removeIf(en -> {
            if (seen.contains(en.getKey())) return false;
            Ragdoll doll = en.getValue().doll;
            if (doll != null) {
                doll.posed = false;
                CORPSES.putIfAbsent(doll, new Corpse());
            }
            return true;
        });
    }

    /** Ragdoll vivo: preso na mão, pregado em um bloco ou acompanhando a posição do servidor. */
    private static void drive(LivingEntity e, Track t) {
        var s = t.state;
        Body torso = t.doll.bodies.get(0);
        if (s.nailed() >= 0) {
            Body part = t.doll.part(s.nailed());
            if (part != null) WORLD.pins.add(new PhysicsWorld.Pin(part, Vec.ZERO, vec(s.nail()), 0.8, false));
        }
        if (s.holder() >= 0 && level.getEntity(s.holder()) instanceof Player holder) {
            Body part = t.doll.part(s.held());
            if (part == null) part = torso;
            WORLD.pins.add(new PhysicsWorld.Pin(part, Vec.ZERO, hand(holder), 0.7, false));
        } else if (s.nailed() < 0) {
            Vec target = vec(e.position()).add(new Vec(0, Math.min(0.4, e.getBbHeight() * 0.3), 0));
            if (torso.x.sub(target).length() > 1) WORLD.pins.add(new PhysicsWorld.Pin(torso, Vec.ZERO, target, 0.04, false));
        }
    }

    static Vec hand(Player p) {
        Vec eye = vec(p.getEyePosition()), look = vec(p.getViewVector(1));
        Vec right = look.cross(new Vec(0, 1, 0)).normalized();
        return eye.add(look.mul(0.9)).add(right.mul(0.3)).add(new Vec(0, -0.3, 0));
    }

    /** Pernas inutilizadas: o tronco é puxado pelo chão e os braços remam. */
    private static void crawl(LivingEntity e, Track t) {
        Body torso = t.doll.bodies.get(0);
        Vec here = vec(e.position());
        WORLD.pins.add(new PhysicsWorld.Pin(torso, Vec.ZERO, here.add(new Vec(0, 0.25, 0)), 0.12, true));
        double yaw = Math.toRadians(e.yBodyRot);
        Vec forward = new Vec(-Math.sin(yaw), 0, Math.cos(yaw));
        boolean moving = Math.abs(e.getX() - e.xo) + Math.abs(e.getZ() - e.zo) > 0.005;
        if (!moving) return;
        t.doll.wake();
        for (int region : new int[]{Anatomy.ARM_L, Anatomy.ARM_R}) {
            Body arm = t.doll.part(region);
            if (arm == null || ((t.state.broken() | t.state.severed()) & 1 << region) != 0) continue;
            double phase = Math.sin(time * 0.35 + (region == Anatomy.ARM_L ? 0 : Math.PI));
            arm.impulse(Vec.ZERO, forward.mul(phase * arm.mass * 1.2).add(new Vec(0, Math.max(0, phase) * arm.mass, 0)));
        }
    }

    /** Criatura de pé ferida: as partes seguem a entidade; com uma perna ruim, ela manca. */
    private static void pose(LivingEntity e, Track t) {
        t.doll.posed = true;
        Quat turn = Quat.aroundY(Math.toRadians(t.restYaw - e.yBodyRot));
        boolean moving = Math.abs(e.getX() - e.xo) + Math.abs(e.getZ() - e.zo) > 0.005;
        int bad = t.state == null ? 0 : t.state.broken() | t.state.severed();
        boolean leftBad = (bad & 1 << Anatomy.LEG_L) != 0, rightBad = (bad & 1 << Anatomy.LEG_R) != 0;
        double yaw = Math.toRadians(e.yBodyRot);
        Vec forward = new Vec(-Math.sin(yaw), 0, Math.cos(yaw));
        Vec side = new Vec(Math.cos(yaw), 0, Math.sin(yaw));
        // O corpo tomba e afunda ao apoiar o peso no lado ferido.
        double step = moving ? Math.max(0, Math.sin(time * 0.35)) : 0.3;
        double lean = leftBad == rightBad ? 0 : (leftBad ? 1 : -1) * (0.08 + 0.14 * step);
        Quat tilt = turnAbout(forward, -lean);
        Vec feet = vec(e.position()), sink = new Vec(0, leftBad == rightBad ? 0 : -0.1 * step, 0);
        for (Body b : t.doll.bodies) {
            Vec rest = t.restX.get(b);
            if (rest == null) continue;
            b.lastX = b.x;
            b.lastQ = b.q;
            b.x = feet.add(tilt.rotate(turn.rotate(rest))).add(sink);
            b.q = tilt.mul(turn.mul(t.restQ.get(b)));
            b.v = b.omega = Vec.ZERO;
            boolean left = b.region == Anatomy.LEG_L, leg = left || b.region == Anatomy.LEG_R;
            if (!leg) continue;
            boolean hurt = left ? leftBad : rightBad;
            double angle = !moving ? 0 : Math.sin(time * 0.35 + (left ? 0 : Math.PI)) * (hurt ? 0.12 : 0.55);
            if (hurt) angle += 0.3; // a perna quebrada fica arrastada para trás
            Quat swing = turnAbout(side, angle);
            Vec hip = b.x.add(new Vec(0, b.half.y(), 0));
            b.x = hip.add(swing.rotate(b.x.sub(hip)));
            b.q = swing.mul(b.q);
        }
    }

    private static Quat turnAbout(Vec axis, double angle) {
        double s = Math.sin(angle / 2);
        return new Quat(axis.x() * s, axis.y() * s, axis.z() * s, Math.cos(angle / 2));
    }

    @SubscribeEvent
    public static void hide(RenderLivingEvent.Pre<?, ?> event) {
        if (ModelCapture.capturing) return;
        Track t = TRACKS.get(event.getEntity().getId());
        if (t != null && (t.doll != null || t.dead)) event.setCanceled(true);
    }

    private static Box box(AABB a) {
        return new Box(new Vec(a.minX, a.minY, a.minZ), new Vec(a.maxX, a.maxY, a.maxZ));
    }

    private static List<Box> blocks(Box region) {
        List<Box> out = new ArrayList<>();
        if (!level.hasChunkAt(BlockPos.containing(region.min().x(), region.min().y(), region.min().z()))) {
            out.add(region);
            return out;
        }
        AABB area = new AABB(region.min().x(), region.min().y(), region.min().z(),
                region.max().x(), region.max().y(), region.max().z());
        BlockPos.betweenClosedStream(Mth.floor(area.minX), Mth.floor(area.minY) - 1, Mth.floor(area.minZ),
                        Mth.floor(area.maxX), Mth.floor(area.maxY), Mth.floor(area.maxZ))
                .forEach(pos -> {
                    VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
                    for (AABB a : shape.toAabbs()) {
                        AABB moved = a.move(pos);
                        if (moved.intersects(area)) out.add(box(moved));
                    }
                });
        return out;
    }
}
