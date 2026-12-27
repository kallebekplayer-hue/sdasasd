package dev.cortelab.client;

import dev.cortelab.CorteLab;
import dev.cortelab.physics.*;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Pose;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.MovementInputUpdateEvent;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

import java.lang.reflect.Method;

/** A câmera acompanha a cabeça do próprio ragdoll. */
@Mod.EventBusSubscriber(modid = CorteLab.ID, value = Dist.CLIENT)
public final class ClientCamera {
    private static final Method SET_POSITION = ObfuscationReflectionHelper.findMethod(
            Camera.class, "setPosition", double.class, double.class, double.class);

    static boolean isDown(Minecraft mc) {
        ClientRagdolls.Track t = mc.player == null ? null : ClientRagdolls.TRACKS.get(mc.player.getId());
        return t != null && t.doll != null && !t.doll.posed && t.state != null && t.state.ragdoll();
    }

    private static Body head(Minecraft mc) {
        ClientRagdolls.Track t = mc.player == null ? null : ClientRagdolls.TRACKS.get(mc.player.getId());
        if (t == null || t.doll == null || !(isDown(mc) || t.dead)) return null;
        Body head = t.doll.part(Anatomy.HEAD);
        return head != null ? head : t.doll.bodies.get(0);
    }

    /** Cabeça que não deve ser desenhada porque a câmera está dentro dela. */
    static Body hidden() {
        Minecraft mc = Minecraft.getInstance();
        return mc.options.getCameraType().isFirstPerson() ? head(mc) : null;
    }

    @SubscribeEvent
    public static void camera(ViewportEvent.ComputeCameraAngles event) {
        Minecraft mc = Minecraft.getInstance();
        Body head = head(mc);
        if (head == null) return;
        float partial = (float) event.getPartialTick();
        Vec at = head.lastX.add(head.x.sub(head.lastX).mul(partial)).add(new Vec(0, 0.15, 0));
        if (!mc.options.getCameraType().isFirstPerson()) {
            Vec look = ClientRagdolls.vec(mc.player.getViewVector(partial));
            if (mc.options.getCameraType().isMirrored()) look = look.mul(-1);
            at = at.add(look.mul(-3.5));
        } else {
            // A cabeça tombada inclina a visão.
            Vec up = head.q.rotate(new Vec(0, 1, 0));
            event.setRoll((float) Math.max(-35, Math.min(35, Math.toDegrees(up.x() * 0.6))));
        }
        try {
            SET_POSITION.invoke(event.getCamera(), at.x(), at.y(), at.z());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @SubscribeEvent
    public static void hand(RenderHandEvent event) {
        if (head(Minecraft.getInstance()) != null) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void movement(MovementInputUpdateEvent event) {
        Minecraft mc = Minecraft.getInstance();
        var t = ClientRagdolls.TRACKS.get(event.getEntity().getId());
        if (t == null || t.state == null) return;
        var input = event.getInput();
        boolean legs = Anatomy.legsLost(t.state.broken(), t.state.severed()) == 2;
        if (isDown(mc)) {
            input.forwardImpulse = input.leftImpulse = 0;
            input.jumping = input.shiftKeyDown = false;
        } else if (legs) input.jumping = false;
    }

    /** Rastejar também no cliente (a pose altera a altura dos olhos). */
    static void crawlPose(Minecraft mc, boolean crawl) {
        mc.player.setForcedPose(crawl ? Pose.SWIMMING : null);
    }
}
