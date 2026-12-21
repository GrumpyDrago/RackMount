package dev.rackmount.compat.refinedstorage;

import com.refinedmods.refinedstorage.api.core.Action;
import com.refinedmods.refinedstorage.api.network.Network;
import com.refinedmods.refinedstorage.api.network.storage.StorageNetworkComponent;
import com.refinedmods.refinedstorage.api.resource.ResourceAmount;
import com.refinedmods.refinedstorage.api.storage.Actor;
import com.refinedmods.refinedstorage.common.api.support.network.NetworkNodeContainerProvider;
import com.refinedmods.refinedstorage.common.exporter.AbstractExporterBlockEntity;
import com.refinedmods.refinedstorage.common.support.resource.ItemResource;
import com.refinedmods.refinedstorage.common.support.resource.ResourceContainerImpl;
import com.refinedmods.refinedstorage.neoforge.api.RefinedStorageNeoForgeApi;
import dev.rackmount.compat.mekanism.MekanismRig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;

/**
 * Scenario A with Refined Storage 2 (DESIGN.md §16.3): the Mekanism rig, an Exporter on top of
 * every machine (iron ore in, filtered) and an Importer on its output side (dust out), joined by
 * Cable to a Creative Controller and a 64k Storage Block. Benchmark only (CLAUDE.md rule 7).
 */
public final class RefinedStorageScenario implements dev.rackmount.benchmark.Scenario {

    private static final int BUS_Y = MekanismRig.MACHINE_Y + 1;
    private static final int JOIN_X = 34;
    private static final BlockPos CONTROLLER = new BlockPos(JOIN_X + 1, BUS_Y, 4);
    private static final BlockPos STORAGE = CONTROLLER.south();

    private final long ore;
    private boolean stored;

    public RefinedStorageScenario(long ore) {
        this.ore = ore;
    }

    @Override
    public String name() {
        return "Mekanism + Refined Storage";
    }

    private static Block rs(String path) {
        return MekanismRig.block("refinedstorage:" + path);
    }

    private static void directional(GameTestHelper h, BlockPos pos, String path, Direction facing) {
        Block b = rs(path);
        h.setBlock(pos, MekanismRig.with(b.defaultBlockState(), "direction", facing.getSerializedName()));
    }

    @Override
    public void build(GameTestHelper h) {
        MekanismRig.build(h);
        Direction out = MekanismRig.outputSide();
        Block cable = rs("cable");
        for (int z : MekanismRig.ROWS) {
            for (int x = 1; x <= JOIN_X; x++) {
                h.setBlock(new BlockPos(x, BUS_Y, z), cable);
            }
        }
        for (int z = MekanismRig.ROWS[0]; z <= MekanismRig.ROWS[1]; z++) {
            h.setBlock(new BlockPos(JOIN_X, BUS_Y, z), cable);
        }
        var provider = h.getLevel().registryAccess();
        for (BlockPos m : MekanismRig.machines()) {
            directional(h, m.above(), "exporter", Direction.DOWN);
            if (!(h.getBlockEntity(m.above()) instanceof AbstractExporterBlockEntity exporter)) {
                throw new GameTestAssertException("no exporter at " + m.above());
            }
            // Its filter, set as a Configuration Card would: iron ore in the first slot.
            CompoundTag config = new CompoundTag();
            exporter.writeConfiguration(config, provider);
            var filter = ResourceContainerImpl.createForFilter();
            filter.set(0, new ResourceAmount(ItemResource.ofItemStack(new ItemStack(Items.IRON_ORE)), 1));
            config.put("rf", filter.toTag(provider));
            exporter.readConfiguration(config, provider);
            directional(h, m.relative(out), "importer", out.getOpposite());
        }
        h.setBlock(CONTROLLER, rs("creative_controller"));
        h.setBlock(STORAGE, rs("64k_storage_block"));
    }

    private Network network(GameTestHelper h) {
        NetworkNodeContainerProvider p = h.getLevel().getCapability(
                RefinedStorageNeoForgeApi.INSTANCE.getNetworkNodeContainerProviderCapability(), h.absolutePos(STORAGE), null);
        if (p == null) {
            return null;
        }
        for (var c : p.getContainers()) {
            Network n = c.getNode().getNetwork();
            if (n != null) {
                return n;
            }
        }
        return null;
    }

    private static ItemResource dust() {
        return ItemResource.ofItemStack(new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("mekanism:dust_iron"))));
    }

    @Override
    public String waiting(GameTestHelper h) {
        String machines = MekanismRig.waiting(h);
        if (machines != null) {
            return machines;
        }
        Network n = network(h);
        if (n == null) {
            return "no Refined Storage network yet";
        }
        if (!stored) {
            long in = n.getComponent(StorageNetworkComponent.class)
                    .insert(ItemResource.ofItemStack(new ItemStack(Items.IRON_ORE)), ore, Action.EXECUTE, Actor.EMPTY);
            if (in == 0) {
                return "storage not active yet";
            }
            if (in != ore) {
                throw new GameTestAssertException("the storage block took " + in + " of " + ore + " ore");
            }
            stored = true;
        }
        return null;
    }

    @Override
    public long produced(GameTestHelper h) {
        Network n = network(h);
        return n == null ? 0 : n.getComponent(StorageNetworkComponent.class).get(dust());
    }
}
