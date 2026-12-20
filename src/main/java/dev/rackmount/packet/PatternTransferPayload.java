package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * Client → server: a recipe viewer (JEI, EMI) moves a recipe into the Pattern Terminal's encoder
 * (DESIGN.md §12). Only ghost copies are set; no item moves.
 *
 * @param crafting   a crafting-table recipe: {@code inputs} are the 3×3 grid, row by row
 * @param recipeType the recipe's type (processing), to pick a server type whose {@code recipe_types} has it
 * @param machines   the viewer's catalysts / workstations for the recipe (processing), matched against
 *                   {@code machine_item} when the recipe type does not settle it
 * @param inputs     at most 9 stacks (empty for an empty grid slot)
 * @param outputs    what the recipe makes, first the main output (to pick the output choice)
 */
public record PatternTransferPayload(int containerId, boolean crafting, Optional<ResourceLocation> recipeType,
                                     List<ResourceLocation> machines, List<ItemStack> inputs, List<ItemStack> outputs)
        implements CustomPacketPayload {

    public static final int MAX_STACKS = 9;
    public static final int MAX_MACHINES = 16;

    public static final Type<PatternTransferPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "pattern_transfer"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PatternTransferPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, PatternTransferPayload::containerId,
            ByteBufCodecs.BOOL, PatternTransferPayload::crafting,
            ByteBufCodecs.optional(ResourceLocation.STREAM_CODEC), PatternTransferPayload::recipeType,
            ResourceLocation.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_MACHINES)), PatternTransferPayload::machines,
            ItemStack.OPTIONAL_STREAM_CODEC.apply(ByteBufCodecs.list(MAX_STACKS)), PatternTransferPayload::inputs,
            ItemStack.OPTIONAL_STREAM_CODEC.apply(ByteBufCodecs.list(MAX_STACKS)), PatternTransferPayload::outputs,
            PatternTransferPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
