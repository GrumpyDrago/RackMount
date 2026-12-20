package dev.rackmount.compat.mekanism;

import dev.rackmount.storage.ChemicalBridge;
import dev.rackmount.storage.ChemicalKey;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import mekanism.api.Action;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

/** {@link ChemicalBridge} over Mekanism's chemical registry and handlers. */
final class MekanismChemicalBridge implements ChemicalBridge {

    /** The chemical of {@code key}, or empty if Mekanism does not know it. */
    static Optional<Holder<Chemical>> holder(ChemicalKey key) {
        return MekanismAPI.CHEMICAL_REGISTRY.getHolder(key.id())
                .filter(h -> !h.value().isEmptyType())
                .map(h -> (Holder<Chemical>) h);
    }

    static ChemicalKey key(Chemical chemical) {
        return new ChemicalKey(MekanismAPI.CHEMICAL_REGISTRY.getKey(chemical));
    }

    @Override
    public boolean present() {
        return true;
    }

    @Override
    public boolean exists(ChemicalKey key) {
        return holder(key).isPresent();
    }

    @Override
    public Component name(ChemicalKey key) {
        return holder(key).map(h -> h.value().getTextComponent()).orElse(Component.literal(key.id().toString()));
    }

    @Override
    public int rawId(ChemicalKey key) {
        return holder(key).map(h -> MekanismAPI.CHEMICAL_REGISTRY.getId(h.value())).orElse(-1);
    }

    @Override
    public Optional<ChemicalKey> byRawId(int id) {
        Chemical c = MekanismAPI.CHEMICAL_REGISTRY.byId(id);
        return c == null || c.isEmptyType() ? Optional.empty() : Optional.of(key(c));
    }

    @Override
    public ResourceLocation icon(ChemicalKey key) {
        return holder(key).map(h -> h.value().getIcon()).orElse(ChemicalBridge.super.icon(key));
    }

    @Override
    public int tint(ChemicalKey key) {
        return holder(key).map(h -> h.value().getTint()).orElse(0xFFFFFFFF);
    }

    @Override
    public Optional<Handler> block(ServerLevel level, BlockPos pos, Direction side) {
        return Optional.ofNullable(level.getCapability(MekanismCompat.CHEMICAL_BLOCK, pos, side)).map(Adapter::new);
    }

    @Override
    public Optional<Handler> item(ItemStack stack) {
        return Optional.ofNullable(stack.getCapability(MekanismCompat.CHEMICAL_ITEM)).map(Adapter::new);
    }

    /** A Mekanism chemical handler seen as a {@link Handler}. */
    private record Adapter(IChemicalHandler handler) implements Handler {

        @Override
        public long amount(ChemicalKey key) {
            return contents().getOrDefault(key, 0L);
        }

        @Override
        public Map<ChemicalKey, Long> contents() {
            Map<ChemicalKey, Long> out = new LinkedHashMap<>();
            for (int i = 0; i < handler.getChemicalTanks(); i++) {
                ChemicalStack s = handler.getChemicalInTank(i);
                if (!s.isEmpty()) {
                    out.merge(key(s.getChemical()), s.getAmount(), Long::sum);
                }
            }
            return out;
        }

        @Override
        public long insert(ChemicalKey key, long amount, boolean simulate) {
            Optional<Holder<Chemical>> h = holder(key);
            if (h.isEmpty() || amount <= 0) {
                return 0;
            }
            ChemicalStack left = handler.insertChemical(new ChemicalStack(h.get(), amount),
                    simulate ? Action.SIMULATE : Action.EXECUTE);
            return Math.max(0, amount - left.getAmount());
        }

        @Override
        public long extract(ChemicalKey key, long amount, boolean simulate) {
            Optional<Holder<Chemical>> h = holder(key);
            if (h.isEmpty() || amount <= 0) {
                return 0;
            }
            ChemicalStack out = handler.extractChemical(new ChemicalStack(h.get(), amount),
                    simulate ? Action.SIMULATE : Action.EXECUTE);
            return out.isEmpty() || !key(out.getChemical()).equals(key) ? 0 : Math.min(amount, out.getAmount());
        }
    }
}
