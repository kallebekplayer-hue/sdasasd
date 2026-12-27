package dev.cortelab.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import dev.cortelab.CorteLab;
import dev.cortelab.physics.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.*;

@Mod.EventBusSubscriber(modid = CorteLab.ID, value = Dist.CLIENT)
public final class RagdollRenderer {
    private static final ResourceLocation WHITE =
            ResourceLocation.fromNamespaceAndPath(CorteLab.ID, "textures/white.png");

    private record Placed(Face face, Vec[] points, int light) {}

    @SubscribeEvent
    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        var world = ClientRagdolls.WORLD;
        Vec3 c = event.getCamera().getPosition();
        Vec camera = new Vec(c.x, c.y, c.z);
        float partial = event.getPartialTick();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        RenderType solid = RenderType.entityCutoutNoCull(WHITE);

        // Agrupa por material para desenhar cada textura uma única vez.
        Map<RenderType, List<Placed>> batches = new LinkedHashMap<>();
        for (Ragdoll r : world.ragdolls)
            for (Body b : r.bodies) {
                Vec pos = b.lastX.add(b.x.sub(b.lastX).mul(partial));
                Quat q = Quat.nlerp(b.lastQ, b.q, partial);
                int light = LevelRenderer.getLightColor(mc.level, BlockPos.containing(pos.x(), pos.y() + 0.1, pos.z()));
                if (b == ClientCamera.hidden()) continue;
                for (Face f : b.faces) {
                    Vec[] p = new Vec[f.p().length];
                    for (int i = 0; i < p.length; i++) p[i] = pos.add(q.rotate(f.p()[i])).sub(camera);
                    RenderType type = f.material() instanceof RenderType t ? t
                            : f.argb() >>> 24 < 255 ? RenderType.entityTranslucent(WHITE) : solid;
                    batches.computeIfAbsent(type, k -> new ArrayList<>()).add(new Placed(f, p, light));
                }
            }
        blood(mc, batches, camera, solid);
        marks(mc, batches, camera, partial);

        batches.forEach((type, faces) -> {
            VertexConsumer out = buffers.getBuffer(type);
            for (Placed f : faces) polygon(out, f);
            buffers.endBatch(type);
        });

        speech(mc, buffers, event, camera, partial);

        if (ClientRagdolls.debug) {
            VertexConsumer lines = buffers.getBuffer(RenderType.lines());
            for (Ragdoll r : world.ragdolls) {
                for (Body b : r.bodies)
                    for (Face f : b.faces) {
                        if (!f.solid()) continue;
                        for (int i = 0; i < f.p().length; i++)
                            line(lines, b.toWorld(f.p()[i]).sub(camera),
                                    b.toWorld(f.p()[(i + 1) % f.p().length]).sub(camera), 0, 255, 80);
                    }
                for (Joint j : r.joints)
                    line(lines, j.a().x.sub(camera), j.a().toWorld(j.anchorA()).sub(camera), 255, 255, 0);
            }
            buffers.endBatch(RenderType.lines());
        }
    }

    /** Falas flutuando sobre a cabeça, mesmo com a criatura caída. */
    private static void speech(Minecraft mc, MultiBufferSource.BufferSource buffers, RenderLevelStageEvent event,
                               Vec camera, float partial) {
        for (var en : ClientRagdolls.SPEECH.entrySet()) {
            if (!(mc.level.getEntity(en.getKey()) instanceof LivingEntity e)) continue;
            Vec at = ClientRagdolls.vec(e.getPosition(partial)).add(new Vec(0, e.getBbHeight() + 0.55, 0));
            var t = ClientRagdolls.TRACKS.get(en.getKey());
            if (t != null && t.doll != null && !t.doll.posed) {
                Body head = t.doll.part(Anatomy.HEAD);
                at = (head != null ? head : t.doll.bodies.get(0)).x.add(new Vec(0, 0.6, 0));
            }
            Vec rel = at.sub(camera);
            if (rel.length() > 24) continue;
            PoseStack pose = new PoseStack();
            pose.translate(rel.x(), rel.y(), rel.z());
            pose.mulPose(event.getCamera().rotation());
            pose.scale(0.025f, -0.025f, 0.025f);
            Component text = Component.translatable(en.getValue().key());
            mc.font.drawInBatch(text, -mc.font.width(text) / 2f, 0, 0xFFFFFFFF, false, pose.last().pose(), buffers,
                    Font.DisplayMode.NORMAL, 0x90000000, 0xF000F0);
        }
        buffers.endBatch();
    }

    /** Manchas, poças e gotas de sangue. */
    private static void blood(Minecraft mc, Map<RenderType, List<Placed>> batches, Vec camera, RenderType solid) {
        var out = batches.computeIfAbsent(solid, k -> new ArrayList<>());
        for (var s : ClientRagdolls.BLOOD.splats) {
            Vec n = s.normal;
            Vec a = Math.abs(n.y()) > 0.5 ? new Vec(1, 0, 0) : new Vec(0, 1, 0), b = n.cross(a);
            Vec[] ring = new Vec[8];
            double seed = s.x.x() * 17 + s.x.z() * 31;
            for (int i = 0; i < 8; i++) {
                double angle = i * Math.PI / 4, r = s.size * (0.6 + 0.4 * Math.abs(Math.sin(seed + i * 2.3)));
                ring[i] = s.x.add(a.mul(Math.cos(angle) * r)).add(b.mul(Math.sin(angle) * r)).sub(camera);
            }
            add(mc, out, Face.flat(0xFF6E0306, false, ring), s.x);
        }
        for (var d : ClientRagdolls.BLOOD.drops) {
            Vec tail = d.v.normalized().mul(-d.size * 2.5);
            Vec side = d.v.cross(d.x.sub(camera)).normalized().mul(d.size);
            Vec p = d.x.sub(camera);
            add(mc, out, Face.flat(0xFF9A0509, false, p.add(side), p.add(tail), p.sub(side), p.sub(tail.mul(0.4))), d.x);
        }
    }

    private static void add(Minecraft mc, List<Placed> out, Face face, Vec at) {
        int light = LevelRenderer.getLightColor(mc.level, BlockPos.containing(at.x(), at.y() + 0.1, at.z()));
        out.add(new Placed(face, face.p(), light));
    }

    /** Hematomas sobre criaturas de pé. */
    private static void marks(Minecraft mc, Map<RenderType, List<Placed>> batches, Vec camera, float partial) {
        RenderType clear = RenderType.entityTranslucent(WHITE);
        for (var en : ClientRagdolls.TRACKS.entrySet()) {
            var t = en.getValue();
            if (t.marks.isEmpty() || t.doll != null || t.dead
                    || !(mc.level.getEntity(en.getKey()) instanceof LivingEntity e)
                    || (e == mc.player && mc.options.getCameraType().isFirstPerson())) continue;
            Quat turn = Quat.aroundY(Math.toRadians(-Mth.rotLerp(partial, e.yBodyRotO, e.yBodyRot)));
            Vec feet = ClientRagdolls.vec(e.getPosition(partial));
            for (var m : t.marks) {
                Vec at = feet.add(turn.rotate(m.offset())), n = turn.rotate(m.normal());
                Vec a = n.cross(Math.abs(n.y()) < 0.9 ? new Vec(0, 1, 0) : new Vec(1, 0, 0)).normalized(), b = n.cross(a);
                Vec[] ring = new Vec[7];
                for (int i = 0; i < 7; i++) {
                    double angle = i * Math.PI * 2 / 7, r = m.size() * (0.8 + 0.3 * Math.sin(i * 2.7));
                    ring[i] = at.add(n.mul(0.008)).add(a.mul(Math.cos(angle) * r)).add(b.mul(Math.sin(angle) * r)).sub(camera);
                }
                add(mc, batches.computeIfAbsent(clear, k -> new ArrayList<>()), Face.flat(0xA0401448, false, ring), at);
            }
        }
    }

    /** Leque de quads degenerados: aceita qualquer polígono convexo. */
    private static void polygon(VertexConsumer out, Placed pl) {
        Face f = pl.face;
        Vec[] p = pl.points;
        Vec n = p[1].sub(p[0]).cross(p[p.length - 1].sub(p[0])).normalized();
        for (int i = 1; i + 1 < p.length; i += 2) {
            int last = Math.min(i + 2, p.length - 1);
            for (int k : new int[]{0, i, i + 1, last})
                out.addVertex((float) p[k].x(), (float) p[k].y(), (float) p[k].z())
                        .setColor(f.argb() >> 16 & 255, f.argb() >> 8 & 255, f.argb() & 255, f.argb() >>> 24)
                        .setUv(f.u()[k], f.v()[k])
                        .setOverlay(OverlayTexture.NO_OVERLAY)
                        .setLight(pl.light)
                        .setNormal((float) n.x(), (float) n.y(), (float) n.z());
        }
    }

    private static void strip(VertexConsumer out, Vec a, Vec b, Vec thick, int alpha) {
        for (Vec p : new Vec[]{a.sub(thick), b.sub(thick), b.add(thick), a.add(thick)})
            out.addVertex((float) p.x(), (float) p.y(), (float) p.z()).setColor(225, 215, 255, alpha);
    }

    private static void line(VertexConsumer out, Vec a, Vec b, int r, int g, int bl) {
        Vec n = b.sub(a).normalized();
        for (Vec p : new Vec[]{a, b})
            out.addVertex((float) p.x(), (float) p.y(), (float) p.z()).setColor(r, g, bl, 255)
                    .setNormal((float) n.x(), (float) n.y(), (float) n.z());
    }
}
