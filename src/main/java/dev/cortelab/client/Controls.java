package dev.cortelab.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.cortelab.CorteLab;
import dev.cortelab.Network;
import dev.cortelab.physics.*;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

import java.util.Map;

public final class Controls {
    private static final KeyMapping GRAB = key("grab", GLFW.GLFW_KEY_G);
    private static final KeyMapping PULL = key("tear", GLFW.GLFW_KEY_R);
    private static final KeyMapping KNOCK = key("knock", GLFW.GLFW_KEY_H);

    // O que está na mão: uma criatura viva (servidor) ou um cadáver (local).
    private static int liveId = -1;
    private static Ragdoll corpse;
    private static Body part;
    private static boolean waitRelease;
    private static Vec lastHand = Vec.ZERO, handVelocity = Vec.ZERO;
    /** Partes de cadáveres pregadas em blocos. */
    private static final Map<Body, Vec> NAILS = new java.util.IdentityHashMap<>();

    private static KeyMapping key(String name, int code) {
        return new KeyMapping("key.cortelab." + name, InputConstants.Type.KEYSYM, code, "key.categories.cortelab");
    }

    static boolean grabbing() { return liveId >= 0 || corpse != null; }

    static void reset() {
        liveId = -1;
        corpse = null;
        NAILS.clear();
    }

    @Mod.EventBusSubscriber(modid = CorteLab.ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Keys {
        @SubscribeEvent
        public static void register(RegisterKeyMappingsEvent event) {
            event.register(GRAB);
            event.register(PULL);
            event.register(KNOCK);
        }
    }

    /** Criatura na mira: primeiro os ragdolls, depois as entidades em pé. */
    private record Target(int id, Ragdoll doll, Body body, int region, Vec point) {}

    private static Target target(Minecraft mc, double reach) {
        Vec eye = ClientRagdolls.vec(mc.player.getEyePosition()), look = ClientRagdolls.vec(mc.player.getViewVector(1));
        var aim = ClientRagdolls.WORLD.aim(eye, look, reach);
        if (aim != null) {
            for (var en : ClientRagdolls.TRACKS.entrySet())
                if (en.getValue().doll == aim.ragdoll())
                    return new Target(en.getValue().dead ? -1 : en.getKey(), aim.ragdoll(), aim.body(),
                            aim.body().region, aim.point());
            return new Target(-1, aim.ragdoll(), aim.body(), aim.body().region, aim.point());
        }
        Vec3 from = mc.player.getEyePosition(), to = from.add(mc.player.getViewVector(1).scale(reach));
        LivingEntity best = null;
        Vec3 at = null;
        double near = reach;
        for (LivingEntity e : mc.level.getEntitiesOfClass(LivingEntity.class,
                mc.player.getBoundingBox().inflate(reach), x -> x != mc.player && x.isAlive())) {
            var hit = e.getBoundingBox().clip(from, to);
            if (hit.isPresent() && hit.get().distanceTo(from) < near) {
                near = hit.get().distanceTo(from);
                best = e;
                at = hit.get();
            }
        }
        if (best == null) return null;
        double h = (at.y - best.getY()) / best.getBbHeight();
        double yaw = Math.toRadians(best.yBodyRot);
        double side = (at.x - best.getX()) * Math.cos(yaw) + (at.z - best.getZ()) * Math.sin(yaw);
        int region = h > 0.75 ? Anatomy.HEAD
                : h < 0.42 ? (side > 0 ? Anatomy.LEG_L : Anatomy.LEG_R)
                : Math.abs(side) > 0.28 * best.getBbWidth() ? (side > 0 ? Anatomy.ARM_L : Anatomy.ARM_R) : Anatomy.TORSO;
        return new Target(best.getId(), null, null, region, ClientRagdolls.vec(at));
    }

    private static void send(Network.ActionType type, int id, int region, Vec p) {
        Network.toServer(new Network.Action(type, id, region, new Vec3(p.x(), p.y(), p.z())));
    }

    static void tick(Minecraft mc) {
        var world = ClientRagdolls.WORLD;
        NAILS.entrySet().removeIf(n -> world.ragdolls.stream().noneMatch(r -> r.bodies.contains(n.getKey())));
        NAILS.forEach((body, at) -> world.pins.add(new PhysicsWorld.Pin(body, Vec.ZERO, at, 0.8, false)));

        Vec hand = ClientRagdolls.hand(mc.player);
        handVelocity = hand.sub(lastHand);
        lastHand = hand;
        boolean down = GRAB.isDown() && mc.screen == null && mc.player.getMainHandItem().isEmpty();
        if (!down) {
            if (liveId >= 0) send(Network.ActionType.RELEASE, liveId, -1, handVelocity);
            liveId = -1;
            corpse = null;
            waitRelease = false;
        } else if (!grabbing() && !waitRelease) {
            Target t = target(mc, 4);
            if (t != null) {
                if (t.id >= 0 && t.id != mc.player.getId()) {
                    liveId = t.id;
                    send(Network.ActionType.GRAB, t.id, t.region, t.point);
                } else if (t.doll != null) {
                    corpse = t.doll;
                    part = t.body;
                    NAILS.remove(part);
                    corpse.posed = false;
                }
            }
        }
        if (corpse != null) {
            if (world.ragdolls.stream().noneMatch(r -> r.bodies.contains(part))) corpse = null;
            else {
                // Depois de arrancado, o membro passa para um novo ragdoll e continua na mão.
                corpse = world.ragdolls.stream().filter(r -> r.bodies.contains(part)).findFirst().orElse(null);
                world.pins.add(new PhysicsWorld.Pin(part, Vec.ZERO, hand, 0.7, false));
            }
        }
        if (PULL.isDown() && mc.player.tickCount % 5 == 0) pull(mc);
        while (KNOCK.consumeClick()) {
            Target t = target(mc, 4);
            if (t != null && t.id >= 0) send(Network.ActionType.KNOCK, t.id, -1, t.point);
        }
    }

    private static void pull(Minecraft mc) {
        if (liveId >= 0) {
            send(Network.ActionType.PULL, liveId, -1, Vec.ZERO);
            return;
        }
        if (corpse == null) return;
        var data = ClientRagdolls.CORPSES.computeIfAbsent(corpse, k -> new ClientRagdolls.Corpse());
        boolean anchored = NAILS.keySet().stream().anyMatch(corpse.bodies::contains);
        if (data.anatomy.pull(part.region, anchored, 1)) {
            Vec at = part.x;
            ClientRagdolls.WORLD.severRegion(corpse, part.region);
            if (ClientRagdolls.gore) ClientRagdolls.BLOOD.spray(at, new Vec(0, 1, 0), 160, 4);
        }
    }

    /** Botão de usar enquanto segura: prega a parte no bloco mirado. */
    private static boolean pin(Minecraft mc) {
        if (!grabbing() || !(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK)
            return false;
        Vec3 face = Vec3.atLowerCornerOf(hit.getDirection().getNormal());
        Vec at = ClientRagdolls.vec(hit.getLocation().add(face.scale(0.15)));
        if (liveId >= 0) send(Network.ActionType.PIN, liveId, -1, at);
        else NAILS.put(part, at);
        liveId = -1;
        corpse = null;
        waitRelease = true;
        return true;
    }

    @Mod.EventBusSubscriber(modid = CorteLab.ID, value = Dist.CLIENT)
    public static final class Clicks {
        @SubscribeEvent
        public static void click(InputEvent.InteractionKeyMappingTriggered event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;
            if (ClientCamera.isDown(mc)) { // caído ou agarrado: não ataca nem usa
                event.setCanceled(true);
                return;
            }
            if (event.isUseItem() && pin(mc)) {
                event.setCanceled(true);
                return;
            }
            if (!event.isAttack()) return;
            Target t = target(mc, 4);
            if (t == null || t.doll == null) return; // criatura em pé: ataque normal do jogo
            if (mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.BLOCK
                    && mc.hitResult.getLocation().distanceTo(mc.player.getEyePosition()) + 0.3
                    < t.point.sub(ClientRagdolls.vec(mc.player.getEyePosition())).length()) return;
            Vec look = ClientRagdolls.vec(mc.player.getViewVector(1));
            if (t.id >= 0) send(Network.ActionType.ATTACK, t.id, t.region, t.point);
            else strikeCorpse(mc, t, look);
            event.setCanceled(true);
            mc.player.swing(InteractionHand.MAIN_HAND);
        }
    }

    private static void strikeCorpse(Minecraft mc, Target t, Vec look) {
        var world = ClientRagdolls.WORLD;
        var item = mc.player.getMainHandItem().getItem();
        boolean sharp = item instanceof SwordItem || item instanceof AxeItem;
        if (item instanceof SwordItem) {
            Vec side = look.cross(new Vec(0, 1, 0)).normalized();
            world.split(t.doll, t.body, t.point, mc.player.isShiftKeyDown() ? side : side.cross(look).normalized());
            if (t.region == Anatomy.TORSO && ClientRagdolls.gore) world.organs(t.point, false);
        } else if (item instanceof AxeItem) world.severAt(t.doll, t.point, 1.5);
        else ClientRagdolls.bruise(t.body, t.point, look.mul(-1));
        if (ClientRagdolls.gore) ClientRagdolls.BLOOD.spray(t.point, look.mul(-1), sharp ? 90 : 20, 3);
        t.body.impulse(t.point.sub(t.body.x), look.mul(sharp ? 20 : 10));
        t.doll.wake();
    }
}
