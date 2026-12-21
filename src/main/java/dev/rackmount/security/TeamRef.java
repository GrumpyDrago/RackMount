package dev.rackmount.security;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * The team a Team Access Card is bound to (DESIGN.md §10, Phase 21): which team mod ({@link
 * TeamProvider#id()}) and that mod's team id. The name is for display only; provider and id decide.
 */
public record TeamRef(String provider, UUID id, String name) {

    public static final Codec<TeamRef> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.fieldOf("provider").forGetter(TeamRef::provider),
            UUIDUtil.CODEC.fieldOf("id").forGetter(TeamRef::id),
            Codec.STRING.fieldOf("name").forGetter(TeamRef::name)
    ).apply(i, TeamRef::new));

    public static final StreamCodec<ByteBuf, TeamRef> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.stringUtf8(64), TeamRef::provider,
            UUIDUtil.STREAM_CODEC, TeamRef::id,
            ByteBufCodecs.stringUtf8(128), TeamRef::name,
            TeamRef::new);

    /** The key the security rules use ({@link dev.rackmount.core.security.SecurityPolicy#teamGrants()}). */
    public String key() {
        return key(provider, id);
    }

    public static String key(String provider, UUID id) {
        return provider + ":" + id;
    }
}
