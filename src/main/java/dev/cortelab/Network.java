package dev.cortelab;

import dev.cortelab.client.ClientRagdolls;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.network.ChannelBuilder;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.SimpleChannel;

public final class Network {
    private static final SimpleChannel CHANNEL = ChannelBuilder
            .named(ResourceLocation.fromNamespaceAndPath(CorteLab.ID, "main"))
            .networkProtocolVersion(3)
            .simpleChannel();

    /** STATE: estado de uma criatura. holder = id de quem segura (-1 ninguém). */
    public record State(int id, boolean ragdoll, int broken, int severed, int organs, int holder, int held,
                        int nailed, Vec3 nail) {
        static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC = StreamCodec.of((b, m) -> {
            b.writeVarInt(m.id); b.writeBoolean(m.ragdoll); b.writeVarInt(m.broken); b.writeVarInt(m.severed);
            b.writeVarInt(m.organs); b.writeInt(m.holder); b.writeInt(m.held); b.writeInt(m.nailed);
            write(b, m.nail);
        }, b -> new State(b.readVarInt(), b.readBoolean(), b.readVarInt(), b.readVarInt(), b.readVarInt(),
                b.readInt(), b.readInt(), b.readInt(), read(b)));
    }

    public enum FxType { HIT, SAY, EXPLODE, CLEAR, DEBUG, GORE, QUALITY }

    /** HIT: entidade id atingida em point, na direção dir; value = dano, kind = Anatomy.Hit. */
    public record Fx(FxType type, int id, Vec3 point, Vec3 dir, float value, int kind) {
        static final StreamCodec<RegistryFriendlyByteBuf, Fx> CODEC = StreamCodec.of((b, m) -> {
            b.writeEnum(m.type); b.writeVarInt(m.id); write(b, m.point); write(b, m.dir);
            b.writeFloat(m.value); b.writeVarInt(m.kind);
        }, b -> new Fx(b.readEnum(FxType.class), b.readVarInt(), read(b), read(b), b.readFloat(), b.readVarInt()));
    }

    public enum ActionType { GRAB, RELEASE, PIN, PULL, KNOCK, ATTACK }

    public record Action(ActionType type, int id, int region, Vec3 point) {
        static final StreamCodec<RegistryFriendlyByteBuf, Action> CODEC = StreamCodec.of((b, m) -> {
            b.writeEnum(m.type); b.writeVarInt(m.id); b.writeVarInt(m.region); write(b, m.point);
        }, b -> new Action(b.readEnum(ActionType.class), b.readVarInt(), b.readVarInt(), read(b)));
    }

    private static void write(RegistryFriendlyByteBuf b, Vec3 v) {
        b.writeDouble(v.x); b.writeDouble(v.y); b.writeDouble(v.z);
    }
    private static Vec3 read(RegistryFriendlyByteBuf b) {
        return new Vec3(b.readDouble(), b.readDouble(), b.readDouble());
    }

    static void init() {
        CHANNEL.messageBuilder(State.class, NetworkDirection.PLAY_TO_CLIENT).codec(State.CODEC)
                .consumerMainThread((m, ctx) -> ClientRagdolls.state(m)).add();
        CHANNEL.messageBuilder(Fx.class, NetworkDirection.PLAY_TO_CLIENT).codec(Fx.CODEC)
                .consumerMainThread((m, ctx) -> ClientRagdolls.fx(m)).add();
        CHANNEL.messageBuilder(Action.class, NetworkDirection.PLAY_TO_SERVER).codec(Action.CODEC)
                .consumerMainThread((m, ctx) -> {
                    ServerPlayer sender = ctx.getSender();
                    if (sender != null) ServerEvents.action(sender, m);
                }).add();
    }

    public static void send(Object message, Entity about) {
        CHANNEL.send(message, PacketDistributor.TRACKING_ENTITY_AND_SELF.with(about));
    }
    public static void toDimension(Object message, ResourceKey<Level> dimension) {
        CHANNEL.send(message, PacketDistributor.DIMENSION.with(dimension));
    }
    public static void toPlayer(Object message, ServerPlayer player) {
        CHANNEL.send(message, PacketDistributor.PLAYER.with(player));
    }
    public static void toServer(Action message) {
        CHANNEL.send(message, PacketDistributor.SERVER.noArg());
    }
}
