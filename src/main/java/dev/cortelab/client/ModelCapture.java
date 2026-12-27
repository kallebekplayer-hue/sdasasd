package dev.cortelab.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.cortelab.physics.Face;
import dev.cortelab.physics.Vec;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.*;

/**
 * Desenha a entidade em um buffer que grava os vértices. Modelos feitos de cubos
 * (ModelPart, usado pelo jogo e por muitos mods) emitem 24 vértices por cubo.
 */
final class ModelCapture {
    /** Verdadeiro enquanto capturamos, para não cancelar a própria renderização. */
    static boolean capturing;

    private static final class Recorder implements VertexConsumer {
        final List<float[]> vertices = new ArrayList<>(); // x,y,z,u,v
        final List<Integer> colors = new ArrayList<>();

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            vertices.add(new float[]{x, y, z, 0, 0});
            colors.add(-1);
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) {
            if (!colors.isEmpty()) colors.set(colors.size() - 1, a << 24 | r << 16 | g << 8 | b);
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) {
            if (!vertices.isEmpty()) {
                float[] last = vertices.get(vertices.size() - 1);
                last[3] = u;
                last[4] = v;
            }
            return this;
        }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
    }

    /** Cubos em coordenadas do mundo, prontos para o motor. */
    static <T extends Entity> List<List<Face>> capture(T entity) {
        Map<RenderType, Recorder> buffers = new LinkedHashMap<>();
        MultiBufferSource source = type -> buffers.computeIfAbsent(type, t -> new Recorder());
        @SuppressWarnings("unchecked")
        EntityRenderer<T> renderer = (EntityRenderer<T>) Minecraft.getInstance()
                .getEntityRenderDispatcher().getRenderer(entity);
        int death = 0;
        if (entity instanceof LivingEntity living) {
            death = living.deathTime;
            living.deathTime = 0; // sem a animação de tombar
        }
        capturing = true;
        try {
            renderer.render(entity, entity.getYRot(), 1, new PoseStack(), source, 0xF000F0);
        } finally {
            capturing = false;
            if (entity instanceof LivingEntity living) living.deathTime = death;
        }

        List<List<Face>> cubes = new ArrayList<>();
        buffers.forEach((type, rec) -> {
            // Ignora texto, linhas e brilhos de encantamento.
            if (type.mode() != VertexFormat.Mode.QUADS || type.format() != DefaultVertexFormat.NEW_ENTITY) return;
            for (int start = 0; start + 24 <= rec.vertices.size(); start += 24) {
                List<Face> cube = new ArrayList<>(6);
                for (int q = start; q < start + 24; q += 4) {
                    Vec[] p = new Vec[4];
                    float[] u = new float[4], v = new float[4];
                    for (int i = 0; i < 4; i++) {
                        float[] vertex = rec.vertices.get(q + i);
                        p[i] = new Vec(entity.getX() + vertex[0], entity.getY() + vertex[1], entity.getZ() + vertex[2]);
                        u[i] = vertex[3];
                        v[i] = vertex[4];
                    }
                    cube.add(new Face(p, u, v, type, rec.colors.get(q), true));
                }
                cubes.add(cube);
            }
        });
        return cubes;
    }
}
