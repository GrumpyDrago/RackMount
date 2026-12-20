package dev.rackmount.security;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/** The player an Access Card is bound to (DESIGN.md §10). The name is for display only; the UUID decides. */
public record CardHolder(UUID id, String name) {

    public static final Codec<CardHolder> CODEC = RecordCodecBuilder.create(i -> i.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(CardHolder::id),
            Codec.STRING.fieldOf("name").forGetter(CardHolder::name)
    ).apply(i, CardHolder::new));

    public static final StreamCodec<ByteBuf, CardHolder> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, CardHolder::id,
            ByteBufCodecs.stringUtf8(64), CardHolder::name,
            CardHolder::new);
}
