package dev.cortelab;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.cortelab.physics.Anatomy;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingFallEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.*;

/** O servidor decide lesões, quedas e agarrões; os clientes só simulam o visual. */
@Mod.EventBusSubscriber(modid = CorteLab.ID)
public final class ServerEvents {
    private static final String TAG = "cortelab";

    private static final class Victim {
        final LivingEntity entity;
        final Anatomy body = new Anatomy();
        int ragdollTicks, held = -1, nailed = -1, pullCooldown;
        UUID holder;
        Vec3 nail = Vec3.ZERO;
        Boolean hadNoAi;
        boolean crawling;
        int fear, quiet;
        boolean terrified;
        Vec3 threat = Vec3.ZERO;

        Victim(LivingEntity e) {
            entity = e;
            CompoundTag t = e.getPersistentData().getCompound(TAG);
            body.broken = t.getInt("broken");
            body.severed = t.getInt("severed");
            body.organs = t.getInt("organs");
            for (int i = 0; i < Anatomy.REGIONS; i++) {
                body.bone[i] = t.getFloat("bone" + i);
                body.flesh[i] = t.getFloat("flesh" + i);
            }
        }

        void save() {
            CompoundTag t = new CompoundTag();
            t.putInt("broken", body.broken);
            t.putInt("severed", body.severed);
            t.putInt("organs", body.organs);
            for (int i = 0; i < Anatomy.REGIONS; i++) {
                t.putFloat("bone" + i, body.bone[i]);
                t.putFloat("flesh" + i, body.flesh[i]);
            }
            entity.getPersistentData().put(TAG, t);
        }

        boolean down() { return ragdollTicks > 0 || holder != null || nailed >= 0; }
        float scale() { return Math.max(0.4f, Math.min(6, entity.getMaxHealth() / 20)); }

        Network.State state(Player grabber) {
            return new Network.State(entity.getId(), down(), body.broken, body.severed, body.organs,
                    grabber == null ? -1 : grabber.getId(), held, nailed, nail);
        }
    }

    private static final Map<UUID, Victim> VICTIMS = new HashMap<>();
    /** Região informada pelo cliente para o próximo golpe (ele sabe qual parte do ragdoll atingiu). */
    private static int forcedRegion = -1;

    private static Victim victim(LivingEntity e) {
        Victim v = VICTIMS.get(e.getUUID());
        if (v == null || v.entity != e) VICTIMS.put(e.getUUID(), v = new Victim(e));
        return v;
    }

    private static Player holder(Victim v) {
        return v.holder == null ? null : v.entity.level().getPlayerByUUID(v.holder);
    }

    private static void sync(Victim v) {
        v.save();
        Network.send(v.state(holder(v)), v.entity);
    }

    private static boolean valid(Entity e) {
        return e instanceof LivingEntity l && l.isAlive() && !(e instanceof ArmorStand);
    }

    // ---------- Ações do jogador ----------

    static void action(ServerPlayer player, Network.Action a) {
        if (player.isSpectator() || !(player.serverLevel().getEntity(a.id()) instanceof LivingEntity target)
                || target == player || !valid(target) || target.distanceTo(player) > 9) return;
        if (target instanceof Player other && !player.canHarmPlayer(other)) return;
        if (a.region() < -1 || a.region() >= Anatomy.REGIONS) return;
        Victim v = victim(target);
        boolean holding = player.getUUID().equals(v.holder);
        switch (a.type()) {
            case GRAB -> {
                if (v.holder != null || a.region() < 0) return;
                if (v.nailed == a.region()) v.nailed = -1; // pegar a parte presa a solta
                v.holder = player.getUUID();
                v.held = a.region();
                freeze(v);
                frighten(v, player.position(), 200);
                say(v, Say.GRABBED, true);
            }
            case RELEASE -> {
                if (!holding) return;
                v.holder = null;
                v.ragdollTicks = 60;
                Vec3 throwing = a.point();
                if (throwing.lengthSqr() > 4) throwing = throwing.normalize().scale(2);
                if (v.nailed < 0) {
                    thaw(v);
                    target.setDeltaMovement(throwing);
                    target.hurtMarked = true;
                }
            }
            case PIN -> {
                if (!holding || a.point().distanceTo(player.getEyePosition()) > 7) return;
                v.nailed = v.held;
                v.nail = a.point();
                v.holder = null;
                say(v, Say.NAILED, true);
            }
            case PULL -> {
                if (!holding || v.pullCooldown > 0) return;
                v.pullCooldown = 5;
                if (v.body.pull(v.held, v.nailed >= 0, v.scale())) {
                    target.hurt(target.damageSources().magic(), target.getMaxHealth() * 0.2f);
                    v.holder = null; // o membro fica na mão; o corpo cai
                    v.ragdollTicks = 80;
                    if (v.nailed < 0) thaw(v);
                    say(v, Say.SEVERED, true);
                    witnesses(target, player);
                }
            }
            case KNOCK -> v.ragdollTicks = 100;
            case ATTACK -> {
                if (player.getAttackStrengthScale(0.5f) < 0.5f) return;
                forcedRegion = a.region();
                player.attack(target);
                player.resetAttackStrengthTicker();
                forcedRegion = -1;
                return; // o evento de dano sincroniza
            }
        }
        sync(v);
    }

    private static void freeze(Victim v) {
        if (v.entity instanceof Mob mob && v.hadNoAi == null) {
            v.hadNoAi = mob.isNoAi();
            mob.setNoAi(true);
            mob.getPersistentData().putBoolean("cortelab_frozen", !v.hadNoAi);
        }
    }

    private static void thaw(Victim v) {
        if (v.entity instanceof Mob mob && v.hadNoAi != null) {
            mob.setNoAi(v.hadNoAi);
            mob.getPersistentData().remove("cortelab_frozen");
            v.hadNoAi = null;
        }
    }

    // ---------- Dano ----------

    @SubscribeEvent
    public static void hurt(LivingHurtEvent event) {
        LivingEntity target = event.getEntity();
        if (target.level().isClientSide || !valid(target)) return;
        var source = event.getSource();
        if (source.getDirectEntity() == null) return; // sangramento, fogo, queda etc. não têm local
        Victim v = victim(target);
        Vec3 point, dir;
        Anatomy.Hit kind = Anatomy.Hit.BLUNT;
        if (source.getDirectEntity() instanceof LivingEntity attacker) {
            Vec3 eye = attacker.getEyePosition(), look = attacker.getViewVector(1);
            var item = attacker.getMainHandItem().getItem();
            if (item instanceof SwordItem) kind = Anatomy.Hit.CUT;
            else if (item instanceof AxeItem) kind = Anatomy.Hit.CHOP;
            point = target.getBoundingBox().inflate(0.1).clip(eye, eye.add(look.scale(7)))
                    .orElse(target.getBoundingBox().getCenter());
            dir = look;
        } else {
            point = source.getDirectEntity().position();
            dir = source.getDirectEntity().getDeltaMovement().normalize();
            kind = Anatomy.Hit.CUT; // projéteis perfuram
        }
        int region = forcedRegion >= 0 ? forcedRegion : region(target, point);
        int severed = v.body.severed, broken = v.body.broken;
        float trauma = event.getAmount();
        // Socos de mão vazia machucam os ossos mais do que tiram vida: dá para quebrar uma perna sem matar.
        if (kind == Anatomy.Hit.BLUNT && source.getDirectEntity() instanceof Player puncher
                && puncher.getMainHandItem().isEmpty()) {
            trauma *= 1.5f;
            event.setAmount(event.getAmount() * 0.35f);
        }
        v.body.damage(region, trauma, kind, v.scale(), target.getRandom()::nextDouble);
        if (v.body.severed != severed) {
            event.setAmount(event.getAmount() + target.getMaxHealth() * 0.2f);
            v.ragdollTicks = Math.max(v.ragdollTicks, 80);
        }
        if (event.getAmount() >= 7 || (region == Anatomy.HEAD && v.body.isBroken(region)))
            v.ragdollTicks = Math.max(v.ragdollTicks, 70);
        react(v, source.getEntity(), broken, severed);
        sync(v);
        Network.send(new Network.Fx(Network.FxType.HIT, target.getId(), point, dir, event.getAmount(),
                kind.ordinal()), target);
    }

    private static int region(LivingEntity e, Vec3 point) {
        double yaw = Math.toRadians(e.yBodyRot);
        Vec3 rel = point.subtract(e.position());
        double side = rel.x * Math.cos(yaw) + rel.z * Math.sin(yaw);       // + = esquerda
        double front = -rel.x * Math.sin(yaw) + rel.z * Math.cos(yaw);
        double h = rel.y / e.getBbHeight(), w = e.getBbWidth();
        boolean fourLegs = w >= e.getBbHeight() * 0.6;
        if (fourLegs ? h > 0.5 && front > 0.3 * w : h > 0.75) return Anatomy.HEAD;
        if (h < 0.42) return side > 0 ? Anatomy.LEG_L : Anatomy.LEG_R;
        if (!fourLegs && Math.abs(side) > 0.28 * w) return side > 0 ? Anatomy.ARM_L : Anatomy.ARM_R;
        return Anatomy.TORSO;
    }

    @SubscribeEvent
    public static void fall(LivingFallEvent event) {
        LivingEntity e = event.getEntity();
        if (e.level().isClientSide || !valid(e) || event.getDistance() <= 4) return;
        Victim v = victim(e);
        float d = event.getDistance(), force = (d - 3) * 1.6f;
        for (int leg : new int[]{Anatomy.LEG_L, Anatomy.LEG_R})
            v.body.damage(leg, force * (0.5f + e.getRandom().nextFloat()), Anatomy.Hit.FALL, v.scale(), e.getRandom()::nextDouble);
        if (d > 12) v.body.damage(Anatomy.TORSO, force, Anatomy.Hit.FALL, v.scale(), e.getRandom()::nextDouble);
        if (d > 18) v.body.damage(Anatomy.HEAD, force * 0.6f, Anatomy.Hit.FALL, v.scale(), e.getRandom()::nextDouble);
        v.ragdollTicks = Math.max(v.ragdollTicks, 60);
        say(v, Say.FALL, false);
        sync(v);
    }

    @SubscribeEvent
    public static void explosion(ExplosionEvent.Detonate event) {
        if (event.getLevel().isClientSide) return;
        Vec3 c = event.getExplosion().center();
        for (Entity e : event.getAffectedEntities()) {
            if (!valid(e)) continue;
            LivingEntity l = (LivingEntity) e;
            Victim v = victim(l);
            float force = (float) Math.max(0, 7 - l.position().distanceTo(c)) * 4;
            for (int r = 0; r < Anatomy.REGIONS; r++)
                v.body.damage(r, force * l.getRandom().nextFloat(), Anatomy.Hit.BLAST, v.scale(), l.getRandom()::nextDouble);
            v.ragdollTicks = 100;
            sync(v);
        }
        Network.toDimension(new Network.Fx(Network.FxType.EXPLODE, 0, c, Vec3.ZERO, 10, 0),
                event.getLevel().dimension());
    }

    // ---------- Comportamento e falas ----------

    /** A ordem é a mesma das chaves cortelab.say.<nome>.<0-2> nos arquivos de idioma. */
    public enum Say { HURT, FLEE, ONE_LEG, TWO_LEGS, ARM, SEVERED, GRABBED, NAILED, WITNESS, FALL, ANGRY }

    private static void say(Victim v, Say what, boolean urgent) {
        if (!(v.entity instanceof Mob) || (!urgent && v.quiet > 0)) return;
        v.quiet = 50;
        Network.send(new Network.Fx(Network.FxType.SAY, v.entity.getId(), Vec3.ZERO, Vec3.ZERO,
                v.entity.getRandom().nextInt(3), what.ordinal()), v.entity);
    }

    private static void frighten(Victim v, Vec3 from, int ticks) {
        v.threat = from;
        v.fear = Math.max(v.fear, ticks);
    }

    private static void react(Victim v, Entity attacker, int brokenBefore, int severedBefore) {
        if (attacker == null) return;
        frighten(v, attacker.position(), 160);
        int broken = v.body.broken & ~brokenBefore, severed = v.body.severed & ~severedBefore;
        int legBits = 1 << Anatomy.LEG_L | 1 << Anatomy.LEG_R;
        if (severed != 0) {
            v.terrified = true;
            say(v, Say.SEVERED, true);
            witnesses(v.entity, attacker);
        } else if ((broken & legBits) != 0)
            say(v, Anatomy.legsLost(v.body.broken, v.body.severed) == 2 ? Say.TWO_LEGS : Say.ONE_LEG, true);
        else if ((broken & (1 << Anatomy.ARM_L | 1 << Anatomy.ARM_R)) != 0) say(v, Say.ARM, true);
        else say(v, v.entity instanceof Enemy && !scared(v) ? Say.ANGRY : Say.HURT, false);
    }

    /** Criaturas próximas que enxergam a cena entram em pânico. */
    private static void witnesses(LivingEntity victim, Entity culprit) {
        for (Mob m : victim.level().getEntitiesOfClass(Mob.class, victim.getBoundingBox().inflate(10),
                m -> m != victim && m != culprit && m.isAlive())) {
            if (!m.hasLineOfSight(victim)) continue;
            Victim w = victim(m);
            frighten(w, culprit.position(), 200);
            w.terrified = true;
            say(w, Say.WITNESS, false);
        }
    }

    @SubscribeEvent
    public static void death(LivingDeathEvent event) {
        var culprit = event.getSource().getEntity();
        if (!event.getEntity().level().isClientSide && culprit != null) witnesses(event.getEntity(), culprit);
    }

    /** Monstros só fogem quando muito feridos ou apavorados. */
    private static boolean scared(Victim v) {
        return !(v.entity instanceof Enemy) || v.terrified || v.body.broken != 0 || v.body.severed != 0
                || v.entity.getHealth() < v.entity.getMaxHealth() * 0.6f;
    }

    private static void behave(Victim v, int now) {
        if (v.quiet > 0) v.quiet--;
        if (v.holder != null && now % 60 == 0) say(v, Say.GRABBED, false);
        if (v.nailed >= 0 && now % 70 == 0) say(v, Say.NAILED, false);
        if (v.fear <= 0) {
            v.terrified = false;
            return;
        }
        v.fear--;
        if (now % 10 != 0 || v.down() || !(v.entity instanceof PathfinderMob mob) || !scared(v)) return;
        mob.setTarget(null);
        Vec3 away = DefaultRandomPos.getPosAway(mob, 16, 7, v.threat);
        if (away != null) mob.getNavigation().moveTo(away.x, away.y, away.z, 1.4);
        say(v, Anatomy.legsLost(v.body.broken, v.body.severed) == 2 ? Say.TWO_LEGS : Say.FLEE, false);
    }

    @SubscribeEvent
    public static void jump(LivingEvent.LivingJumpEvent event) {
        LivingEntity e = event.getEntity();
        Victim v = VICTIMS.get(e.getUUID());
        if (e.level().isClientSide || v == null || Anatomy.legsLost(v.body.broken, v.body.severed) < 2) return;
        Vec3 m = e.getDeltaMovement();
        e.setDeltaMovement(m.x, 0, m.z);
    }

    /** Reenvia as próprias lesões para o HUD. */
    @SubscribeEvent
    public static void login(PlayerEvent.PlayerLoggedInEvent event) { resend(event.getEntity()); }

    @SubscribeEvent
    public static void dimension(PlayerEvent.PlayerChangedDimensionEvent event) { resend(event.getEntity()); }

    private static void resend(Player p) {
        if (p instanceof ServerPlayer sp && p.getPersistentData().contains(TAG))
            Network.toPlayer(victim(p).state(null), sp);
    }

    // ---------- Por tick ----------

    @SubscribeEvent
    public static void tick(TickEvent.ServerTickEvent.Post event) {
        int now = event.getServer().getTickCount();
        VICTIMS.values().removeIf(v -> {
            LivingEntity e = v.entity;
            if (e.isRemoved() || !e.isAlive()) return true;
            boolean wasDown = v.down();
            if (v.pullCooldown > 0) v.pullCooldown--;
            Player grabber = holder(v);
            if (v.holder != null && (grabber == null || !grabber.isAlive() || grabber.distanceTo(e) > 12)) {
                v.holder = null;
                if (v.nailed < 0) thaw(v);
            }
            if (v.holder == null && v.ragdollTicks > 0 && (e.onGround() || e.isInWater())) v.ragdollTicks--;

            if (v.nailed >= 0) {
                hold(e, v.nail);
                if (!(e instanceof Player)) freeze(v);
            } else if (grabber != null && v.holder != null) hold(e, hand(grabber));

            effects(v, now);
            behave(v, now);
            if (wasDown != v.down()) {
                if (!v.down()) thaw(v);
                sync(v);
            }
            // Sem lesões nem estado: não precisa mais acompanhar.
            return !v.down() && v.fear <= 0 && v.body.broken == 0 && v.body.severed == 0 && v.body.organs == 0 && now % 600 == 0;
        });
    }

    /** Posição da mão direita, sem atravessar paredes. */
    private static Vec3 hand(Player p) {
        Vec3 eye = p.getEyePosition(), look = p.getViewVector(1);
        Vec3 want = eye.add(look.scale(1.3)).add(0, -0.3, 0);
        HitResult hit = p.level().clip(new ClipContext(eye, want, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, p));
        return hit.getType() == HitResult.Type.MISS ? want : hit.getLocation().subtract(look.scale(0.3));
    }

    private static void hold(LivingEntity e, Vec3 at) {
        e.teleportTo(at.x, at.y - e.getBbHeight() * 0.6, at.z);
        e.setDeltaMovement(Vec3.ZERO);
        e.fallDistance = 0;
    }

    private static void effect(LivingEntity e, net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> type,
                               int level) {
        e.addEffect(new MobEffectInstance(type, 60, level, false, false));
    }

    private static void effects(Victim v, int now) {
        LivingEntity e = v.entity;
        Anatomy b = v.body;
        int legs = Anatomy.legsLost(b.broken, b.severed);
        boolean crawl = legs == 2;
        if (e instanceof Player p && crawl != v.crawling) p.setForcedPose(crawl ? Pose.SWIMMING : null);
        v.crawling = crawl;
        if (now % 20 != 0) return;
        if (legs == 1) effect(e, MobEffects.MOVEMENT_SLOWDOWN, 1);
        if (crawl) effect(e, MobEffects.MOVEMENT_SLOWDOWN, 5);
        if (((b.broken | b.severed) & (1 << Anatomy.ARM_L | 1 << Anatomy.ARM_R)) != 0) effect(e, MobEffects.WEAKNESS, 1);
        if ((b.organs & Anatomy.BRAIN) != 0) {
            effect(e, MobEffects.CONFUSION, 0);
            effect(e, MobEffects.BLINDNESS, 0);
        }
        if ((b.organs & Anatomy.LUNGS) != 0) effect(e, MobEffects.MOVEMENT_SLOWDOWN, 1);
        if ((b.organs & Anatomy.STOMACH) != 0) effect(e, MobEffects.HUNGER, 1);
        float bleed = Integer.bitCount(b.severed) * 1f
                + ((b.organs & Anatomy.HEART) != 0 ? 2 : 0) + ((b.organs & (Anatomy.LIVER | Anatomy.LUNGS)) != 0 ? 0.5f : 0);
        if (bleed > 0 && now % 40 == 0) e.hurt(e.damageSources().magic(), bleed);
    }

    @SubscribeEvent
    public static void tracking(PlayerEvent.StartTracking event) {
        if (event.getTarget() instanceof LivingEntity e && event.getEntity() instanceof ServerPlayer viewer
                && e.getPersistentData().contains(TAG)) {
            // Se o jogo foi salvo com a criatura segurada, devolve a IA.
            if (e instanceof Mob mob && !VICTIMS.containsKey(e.getUUID())
                    && mob.getPersistentData().getBoolean("cortelab_frozen")) mob.setNoAi(false);
            Victim v = victim(e);
            Network.toPlayer(v.state(holder(v)), viewer);
        }
    }

    // ---------- Comandos ----------

    @SubscribeEvent
    public static void commands(RegisterCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal(CorteLab.ID)
                .requires(s -> s.hasPermission(2));
        root.then(Commands.literal("derrubar").then(Commands.argument("targets", EntityArgument.entities())
                .executes(c -> {
                    for (Entity e : EntityArgument.getEntities(c, "targets"))
                        if (valid(e)) {
                            Victim v = victim((LivingEntity) e);
                            v.ragdollTicks = 200;
                            sync(v);
                        }
                    return 1;
                })));
        root.then(Commands.literal("curar").then(Commands.argument("targets", EntityArgument.entities())
                .executes(c -> {
                    for (Entity e : EntityArgument.getEntities(c, "targets"))
                        if (valid(e)) {
                            LivingEntity l = (LivingEntity) e;
                            Victim v = victim(l);
                            thaw(v);
                            l.getPersistentData().remove(TAG);
                            if (l instanceof Player p) p.setForcedPose(null);
                            VICTIMS.remove(l.getUUID());
                            Network.send(new Victim(l).state(null), l);
                        }
                    return 1;
                })));
        root.then(Commands.literal("explode").then(Commands.argument("strength", DoubleArgumentType.doubleArg(0, 30))
                .executes(c -> {
                    Network.toDimension(new Network.Fx(Network.FxType.EXPLODE, 0, c.getSource().getPosition(),
                                    Vec3.ZERO, (float) DoubleArgumentType.getDouble(c, "strength"), 0),
                            c.getSource().getLevel().dimension());
                    return 1;
                })));
        root.then(Commands.literal("clear").executes(c -> fx(c.getSource(), Network.FxType.CLEAR, 0)));
        root.then(Commands.literal("debug").executes(c -> fx(c.getSource(), Network.FxType.DEBUG, 0)));
        root.then(Commands.literal("gore").executes(c -> fx(c.getSource(), Network.FxType.GORE, 0)));
        root.then(Commands.literal("quality").then(Commands.argument("substeps", IntegerArgumentType.integer(4, 20))
                .executes(c -> fx(c.getSource(), Network.FxType.QUALITY,
                        IntegerArgumentType.getInteger(c, "substeps")))));
        event.getDispatcher().register(root);
    }

    private static int fx(CommandSourceStack s, Network.FxType type, int value) throws CommandSyntaxException {
        Network.toPlayer(new Network.Fx(type, 0, Vec3.ZERO, Vec3.ZERO, value, 0), s.getPlayerOrException());
        return 1;
    }
}
