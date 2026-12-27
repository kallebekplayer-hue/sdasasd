package dev.cortelab.client;

import dev.cortelab.CorteLab;
import dev.cortelab.physics.Anatomy;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;

/** Boneco e lista de lesões do próprio jogador. Aparece só quando há algo ferido. */
@Mod.EventBusSubscriber(modid = CorteLab.ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class InjuryHud {
    /** x, y, largura, altura de cada região no boneco, na ordem de Anatomy. */
    private static final int[][] SHAPES = {
            {9, 0, 10, 10}, {7, 11, 14, 20}, {1, 11, 5, 19}, {22, 11, 5, 19}, {7, 32, 6, 22}, {15, 32, 6, 22}};
    private static final String[] ORGANS = {"brain", "heart", "lungs", "liver", "stomach", "intestines"};

    @SubscribeEvent
    public static void register(AddGuiOverlayLayersEvent event) {
        event.getLayeredDraw().add(ResourceLocation.fromNamespaceAndPath(CorteLab.ID, "injuries"),
                (graphics, delta) -> draw(graphics));
    }

    private static void draw(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui) return;
        ClientRagdolls.Track t = ClientRagdolls.TRACKS.get(mc.player.getId());
        if (t == null || t.state == null) return;
        var s = t.state;
        if ((s.broken() | s.severed() | s.organs()) == 0) return;

        List<Component> lines = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        int x = 6, y = 6;
        for (int i = 0; i < Anatomy.REGIONS; i++) {
            boolean gone = (s.severed() & 1 << i) != 0, broken = (s.broken() & 1 << i) != 0;
            int[] r = SHAPES[i];
            g.fill(x + r[0], y + r[1], x + r[0] + r[2], y + r[1] + r[3],
                    gone ? 0xC0B00010 : broken ? 0xE0FFB000 : 0x90D0D0D0);
            if (!gone && !broken) continue;
            lines.add(Component.translatable("cortelab.hud." + (gone ? "severed" : "broken"),
                    Component.translatable("cortelab.region." + i)));
            colors.add(gone ? 0xFFFF5050 : 0xFFFFC040);
        }
        for (int i = 0; i < ORGANS.length; i++)
            if ((s.organs() & 1 << i) != 0) {
                lines.add(Component.translatable("cortelab.organ." + ORGANS[i]));
                colors.add(0xFFFF80A0);
            }
        for (int i = 0; i < lines.size(); i++)
            g.drawString(mc.font, lines.get(i), x + 34, y + 2 + i * 10, colors.get(i));
    }
}
