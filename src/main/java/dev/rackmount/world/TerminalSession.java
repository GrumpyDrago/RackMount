package dev.rackmount.world;

import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.Slot;

/**
 * One player's open Terminal (DESIGN.md §14.4). Main thread only. Created by
 * {@link NetworkManager#openTerminal} and tied to the running network of the terminal; it ends when
 * the screen closes, the terminal leaves that network, or the network stops.
 */
public final class TerminalSession {

    final ServerPlayer player;
    /** The Terminal block, or for a Wireless Terminal the Access Point Rack it goes through. */
    BlockPos terminal;
    /** A Wireless Terminal session: ends out of range instead of when the screen is far away. */
    boolean wireless;
    private final TerminalHub hub;
    TerminalMenu menu;
    /** Whether this player has been sent the full list since it opened. */
    boolean initialized;
    boolean closed;
    RackStatus status = RackStatus.OFFLINE;
    /** Sees every contents packet sent to this player (tests); null normally. */
    private Consumer<TerminalContentsPayload> sentListener;

    TerminalSession(ServerPlayer player, BlockPos terminal, TerminalHub hub) {
        this.player = player;
        this.terminal = terminal.immutable();
        this.hub = hub;
    }

    /** Links the menu this session serves (it is created right after the session). */
    public void attach(TerminalMenu menu) {
        this.menu = menu;
    }

    public ServerPlayer player() {
        return player;
    }

    public BlockPos terminal() {
        return terminal;
    }

    /** ONLINE while the terminal has a port and power; only then does it move items. */
    public RackStatus status() {
        return status;
    }

    public boolean isWireless() {
        return wireless;
    }

    public boolean isOpen() {
        return !closed;
    }

    /** Puts the cursor stack (or one item of it) into the network. */
    public void insertCarried(boolean one) {
        hub.insertCarried(this, one);
    }

    /** Puts the stack in an inventory slot into the network (shift-click). */
    public void insertFromSlot(Slot slot) {
        hub.insertFromSlot(this, slot);
    }

    /** Takes up to one stack of {@code key}: onto the cursor, or into the inventory. */
    public void extract(ItemKey key, int amount, boolean toInventory) {
        hub.extract(this, key, amount, toInventory);
    }

    /** Fills the container on the cursor with {@code key}. */
    public void fill(FluidKey key) {
        hub.fill(this, key);
    }

    /** Pours the container on the cursor into the network. */
    public void pourCarried() {
        hub.pour(this);
    }

    /** Test hook: {@code listener} receives every contents packet sent to this player from now on. */
    public void onSent(Consumer<TerminalContentsPayload> listener) {
        this.sentListener = listener;
    }

    void sent(TerminalContentsPayload payload) {
        if (sentListener != null) {
            sentListener.accept(payload);
        }
    }

    /** The screen closed. */
    public void close() {
        closed = true;
    }
}
