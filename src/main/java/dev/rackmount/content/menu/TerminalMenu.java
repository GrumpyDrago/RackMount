package dev.rackmount.content.menu;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.core.storage.StorageView;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.TerminalSession;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/**
 * The Terminal screen (DESIGN.md §3.1, §14.4): the network's items and fluids, and the player
 * inventory. Everything that moves items goes to the server, which moves them through storage
 * transactions on the network thread (CLAUDE.md rule 5).
 *
 * <p>Button ids: 0 = put the cursor stack in, 1 = put one item from the cursor in, 2 = pour the
 * fluid of the container on the cursor in. Shift-clicking an inventory slot puts that stack in.
 */
public final class TerminalMenu extends AbstractContainerMenu {

    public static final int BUTTON_INSERT_ALL = 0;
    public static final int BUTTON_INSERT_ONE = 1;
    public static final int BUTTON_POUR = 2;

    private final ContainerData data;
    private final ContainerLevelAccess access;
    private final BlockPos terminal;
    /** Server side only: this player's connection to the network. */
    private final TerminalSession session;

    // Client side: what the server sent.
    private final StorageView<ItemKey> items = new StorageView<>();
    private final StorageView<FluidKey> fluids = new StorageView<>();
    private int contentsVersion;

    /** Server side. {@code session} is created by the network manager when the menu opens. */
    public TerminalMenu(int containerId, Inventory inventory, Level level, BlockPos terminal, TerminalSession session) {
        this(containerId, inventory, terminal, new ContainerData() {
            @Override
            public int get(int index) {
                return session.status().ordinal();
            }

            @Override
            public void set(int index, int value) {
            }

            @Override
            public int getCount() {
                return 1;
            }
        }, ContainerLevelAccess.create(level, terminal), session);
    }

    /** Client side, from the open-screen packet. */
    public static TerminalMenu client(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        return new TerminalMenu(containerId, inventory, buf.readBlockPos(), new SimpleContainerData(1),
                ContainerLevelAccess.NULL, null);
    }

    private TerminalMenu(int containerId, Inventory inventory, BlockPos terminal, ContainerData data,
                         ContainerLevelAccess access, TerminalSession session) {
        super(RackmountMenus.TERMINAL.get(), containerId);
        this.data = data;
        this.access = access;
        this.terminal = terminal;
        this.session = session;
        MenuLayout.addPlayerInventory(this::addSlot, inventory, 8, 140);
        addDataSlots(data);
    }

    public BlockPos terminal() {
        return terminal;
    }

    /** The terminal's state: ONLINE when usable. */
    public RackStatus status() {
        int id = data.get(0);
        RackStatus[] values = RackStatus.values();
        return id >= 0 && id < values.length ? values[id] : RackStatus.OFFLINE;
    }

    /** Server side. */
    public TerminalSession session() {
        return session;
    }

    // ---- client view ----------------------------------------------------------------------------

    /** Client side: applies contents from the server. */
    public void applyContents(TerminalContentsPayload payload) {
        if (payload.reset()) {
            items.clear();
            fluids.clear();
        }
        Map<ItemKey, Long> itemDelta = new HashMap<>();
        payload.items().forEach(e -> itemDelta.put(e.getKey(), e.getValue()));
        Map<FluidKey, Long> fluidDelta = new HashMap<>();
        payload.fluids().forEach(e -> fluidDelta.put(e.getKey(), e.getValue()));
        items.apply(itemDelta);
        fluids.apply(fluidDelta);
        contentsVersion++;
    }

    public Map<ItemKey, Long> items() {
        return items.asMap();
    }

    public Map<FluidKey, Long> fluids() {
        return fluids.asMap();
    }

    /** Changes whenever the contents change (the screen re-sorts then). */
    public int contentsVersion() {
        return contentsVersion;
    }

    // ---- interaction ---------------------------------------------------------------------------

    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (session == null) {
            return id >= BUTTON_INSERT_ALL && id <= BUTTON_POUR;
        }
        switch (id) {
            case BUTTON_INSERT_ALL -> session.insertCarried(false);
            case BUTTON_INSERT_ONE -> session.insertCarried(true);
            case BUTTON_POUR -> session.pourCarried();
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Shift-click on an inventory slot: the whole stack goes into the network. */
    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        if (session != null && index >= 0 && index < slots.size()) {
            Slot slot = slots.get(index);
            if (slot.hasItem() && slot.mayPickup(player)) {
                session.insertFromSlot(slot);
            }
        }
        return ItemStack.EMPTY;
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        if (session != null) {
            session.close();
        }
    }

    @Override
    public boolean stillValid(Player player) {
        if (session != null && session.isWireless()) {
            return session.isOpen(); // the network ends it out of range (TerminalHub)
        }
        return stillValid(access, player, RackmountBlocks.TERMINAL.get());
    }
}
