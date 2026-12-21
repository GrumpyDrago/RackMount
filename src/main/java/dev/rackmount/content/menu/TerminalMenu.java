package dev.rackmount.content.menu;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.core.storage.StorageView;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.item.EncodedPatternItem;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.packet.CraftingPayloads;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.TerminalSession;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/**
 * The Terminal screen (DESIGN.md §3.1, §14.4): the network's items and fluids, and the player
 * inventory. Everything that moves items goes to the server, which moves them through storage
 * transactions on the network thread (CLAUDE.md rule 5).
 *
 * <p>Button ids: 0 = put the cursor stack in, 1 = put one item from the cursor in, 2 = pour the
 * fluid of the container on the cursor in. Shift-clicking an inventory slot puts that stack in.
 *
 * <p>A Pattern Terminal (DESIGN.md §9.1) adds an encoder: a blank pattern slot, an encoded pattern
 * slot, and ghost slots (copies, never items) for the inputs and the outputs. The outputs come
 * from the recipe the inputs make, on the server. Its buttons: 10 = crafting/processing,
 * 11/12 = previous/next server type, 13 = next output choice, 14 = encode, 15 = clear.
 */
public final class TerminalMenu extends AbstractContainerMenu implements GhostMenu {

    public static final int BUTTON_INSERT_ALL = 0;
    public static final int BUTTON_INSERT_ONE = 1;
    public static final int BUTTON_POUR = 2;
    public static final int BUTTON_MODE = 10;
    public static final int BUTTON_TYPE_PREV = 11;
    public static final int BUTTON_TYPE_NEXT = 12;
    public static final int BUTTON_CHOICE = 13;
    public static final int BUTTON_ENCODE = 14;
    public static final int BUTTON_CLEAR = 15;

    /** Encoder layout (screen coordinates; the screen is wider for a Pattern Terminal). */
    public static final int ENCODER_X = 204;
    public static final int ENCODER_Y = 36;
    public static final int OUTPUT_X = 272;
    public static final int BLANK_Y = 100;
    public static final int GHOST_INPUTS = 9;
    public static final int GHOST_OUTPUTS = 3;
    /** Data slots: 0 status; Pattern Terminal: 1 mode (0 crafting, 1 processing), 2 type index, 3 choice. */
    private static final int DATA_PATTERN = 4;

    private final ContainerData data;
    private final ContainerLevelAccess access;
    private final BlockPos terminal;
    /** Server side only: this player's connection to the network. */
    private final TerminalSession session;
    private final boolean patterns;
    private final Level level;
    /** Pattern Terminal: blank pattern (0) and encoded pattern (1); given back when the screen closes. */
    private final SimpleContainer patternSlots = new SimpleContainer(2);
    /** Pattern Terminal: copies of the inputs (0-8) and the outputs (9-11). */
    private final SimpleContainer ghosts = new SimpleContainer(GHOST_INPUTS + GHOST_OUTPUTS);
    private int firstGhost = -1;
    /** Server side, Pattern Terminal: what the inputs make, if anything. */
    private EncodedPattern encodable;

    // Client side: what the server sent.
    private final StorageView<ItemKey> items = new StorageView<>();
    private final StorageView<FluidKey> fluids = new StorageView<>();
    private final StorageView<dev.rackmount.storage.ChemicalKey> chemicals = new StorageView<>();
    private int contentsVersion;
    private Set<ItemKey> craftables = Set.of();
    private CraftingPayloads.Preview preview;
    private int previewVersion;
    private List<CraftingPayloads.Job> jobs = List.of();

    /** Server side. {@code session} is created by the network manager when the menu opens. */
    public TerminalMenu(int containerId, Inventory inventory, Level level, BlockPos terminal, TerminalSession session,
                        boolean patterns) {
        this(containerId, inventory, level, terminal, serverData(session, patterns), ContainerLevelAccess.create(level, terminal),
                session, patterns);
    }

    private static ContainerData serverData(TerminalSession session, boolean patterns) {
        SimpleContainerData encoder = new SimpleContainerData(DATA_PATTERN);
        return new ContainerData() {
            @Override
            public int get(int index) {
                return index == 0 ? session.status().ordinal() : encoder.get(index);
            }

            @Override
            public void set(int index, int value) {
                if (index > 0) {
                    encoder.set(index, value);
                }
            }

            @Override
            public int getCount() {
                return patterns ? DATA_PATTERN : 1;
            }
        };
    }

    /** Client side, from the open-screen packet. */
    public static TerminalMenu client(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        return new TerminalMenu(containerId, inventory, inventory.player.level(), buf.readBlockPos(),
                new SimpleContainerData(1), ContainerLevelAccess.NULL, null, false);
    }

    /** Client side, Pattern Terminal. */
    public static TerminalMenu patternClient(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        return new TerminalMenu(containerId, inventory, inventory.player.level(), buf.readBlockPos(),
                new SimpleContainerData(DATA_PATTERN), ContainerLevelAccess.NULL, null, true);
    }

    private TerminalMenu(int containerId, Inventory inventory, Level level, BlockPos terminal, ContainerData data,
                         ContainerLevelAccess access, TerminalSession session, boolean patterns) {
        super(patterns ? RackmountMenus.PATTERN_TERMINAL.get() : RackmountMenus.TERMINAL.get(), containerId);
        this.data = data;
        this.access = access;
        this.terminal = terminal;
        this.session = session;
        this.patterns = patterns;
        this.level = level;
        MenuLayout.addPlayerInventory(this::addSlot, inventory, 8, 140);
        if (patterns) {
            addSlot(new Slot(patternSlots, 0, ENCODER_X, BLANK_Y) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return stack.is(RackmountItems.BLANK_PATTERN.get());
                }
            });
            addSlot(new Slot(patternSlots, 1, OUTPUT_X, BLANK_Y) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return stack.getItem() instanceof EncodedPatternItem;
                }
            });
            firstGhost = slots.size();
            for (int i = 0; i < GHOST_INPUTS; i++) {
                addSlot(new GhostSlot(ghosts, i, ENCODER_X + (i % 3) * 18, ENCODER_Y + (i / 3) * 18));
            }
            for (int i = 0; i < GHOST_OUTPUTS; i++) {
                addSlot(new GhostSlot(ghosts, GHOST_INPUTS + i, OUTPUT_X, ENCODER_Y + i * 18));
            }
        }
        addDataSlots(data);
    }

    /** A copy of an item, set by clicking: it never holds a real item. */
    private static final class GhostSlot extends Slot {
        GhostSlot(Container container, int index, int x, int y) {
            super(container, index, x, y);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return false;
        }

        @Override
        public boolean mayPickup(Player player) {
            return false;
        }
    }

    public boolean patterns() {
        return patterns;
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

    public void applyCraftables(CraftingPayloads.Craftables payload) {
        craftables = Set.copyOf(new HashSet<>(payload.keys()));
        contentsVersion++;
    }

    public Set<ItemKey> craftables() {
        return craftables;
    }

    public void applyPreview(CraftingPayloads.Preview payload) {
        preview = payload;
        previewVersion++;
    }

    public CraftingPayloads.Preview preview() {
        return preview;
    }

    public int previewVersion() {
        return previewVersion;
    }

    public void applyJobs(CraftingPayloads.Jobs payload) {
        jobs = List.copyOf(payload.jobs());
    }

    public List<CraftingPayloads.Job> jobs() {
        return jobs;
    }

    /** Pattern Terminal: true for processing, false for crafting. */
    public boolean processing() {
        return patterns && data.get(1) == 1;
    }

    /** Pattern Terminal, processing: the selected server type, if any (client or server). */
    public Optional<ResourceLocation> selectedType() {
        List<ResourceLocation> types = processingTypes(level.isClientSide ? ServerTypes.client() : ServerTypes.all());
        int i = patterns ? data.get(2) : 0;
        return types.isEmpty() ? Optional.empty() : Optional.of(types.get(Math.floorMod(i, types.size())));
    }

    /** Server types a processing pattern may target: all but the crafting ones, by id. */
    public static List<ResourceLocation> processingTypes(Map<ResourceLocation, ServerType> all) {
        List<ResourceLocation> out = new ArrayList<>();
        all.forEach((id, type) -> {
            if (!type.handler().equals(MachineHandlers.CRAFTING) && MachineHandlers.get(type.handler()).isPresent()) {
                out.add(id);
            }
        });
        out.sort(java.util.Comparator.comparing(ResourceLocation::toString));
        return out;
    }

    /**
     * Server types a recipe from a viewer may be encoded for (DESIGN.md §12): those whose
     * {@code recipe_types} has the recipe's type, else those whose {@code machine_item} is one of
     * the viewer's machines for it; in {@link #processingTypes} order.
     */
    public static List<ResourceLocation> typesFor(Map<ResourceLocation, ServerType> all, Optional<ResourceLocation> recipeType,
                                                  java.util.Collection<ResourceLocation> machines) {
        List<ResourceLocation> byRecipe = new ArrayList<>();
        List<ResourceLocation> byMachine = new ArrayList<>();
        for (ResourceLocation id : processingTypes(all)) {
            ServerType type = all.get(id);
            if (recipeType.isPresent() && type.recipeTypes().contains(recipeType.get())) {
                byRecipe.add(id);
            } else if (machines.contains(type.machineItem())) {
                byMachine.add(id);
            }
        }
        List<ResourceLocation> found = byRecipe.isEmpty() ? byMachine : byRecipe;
        // A pattern for the plain machine also runs on the factories that stand in for it
        // (DESIGN.md §7.8), so single-lane machines come first.
        found.sort(java.util.Comparator.comparingInt(id -> lanes(all.get(id))));
        return found;
    }

    private static int lanes(ServerType type) {
        return dev.rackmount.processing.MachineHandlers.get(type.handler()).map(h -> h.layout(type).lanes()).orElse(1);
    }

    /**
     * Server side: a recipe viewer's transfer (DESIGN.md §12). Sets the mode, the server type (the
     * selected one if it fits, else the first that does), the input ghosts and the output choice
     * that makes {@code outputs.get(0)}. Tells the player if no server type fits.
     */
    public void transfer(Player player, dev.rackmount.packet.PatternTransferPayload p) {
        if (!patterns || session == null) {
            return;
        }
        List<ItemStack> inputs = p.inputs();
        if (p.crafting()) {
            data.set(1, 0);
            for (int i = 0; i < GHOST_INPUTS; i++) {
                ItemStack in = i < inputs.size() ? inputs.get(i) : ItemStack.EMPTY;
                ghosts.setItem(i, in.isEmpty() ? ItemStack.EMPTY : in.copyWithCount(1));
            }
            data.set(3, 0);
            updateOutputs();
            return;
        }
        List<ResourceLocation> all = processingTypes(ServerTypes.all());
        List<ResourceLocation> fits = typesFor(ServerTypes.all(), p.recipeType(), p.machines());
        if (fits.isEmpty()) {
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable("message.rackmount.pattern.no_type"), true);
            return;
        }
        ResourceLocation type = selectedType().filter(fits::contains).orElse(fits.get(0));
        data.set(1, 1);
        data.set(2, all.indexOf(type));
        int slot = 0;
        for (int i = 0; i < GHOST_INPUTS; i++) {
            ghosts.setItem(i, ItemStack.EMPTY);
        }
        for (ItemStack in : inputs) {
            if (!in.isEmpty() && slot < GHOST_INPUTS) {
                ghosts.setItem(slot++, in.copyWithCount(Math.max(1, Math.min(in.getCount(), in.getMaxStackSize()))));
            }
        }
        data.set(3, choiceFor(type, p.outputs()));
        updateOutputs();
    }

    /** The output choice that makes the wanted main output, or 0. */
    private int choiceFor(ResourceLocation typeId, List<ItemStack> outputs) {
        if (outputs.isEmpty() || outputs.get(0).isEmpty() || !(level instanceof ServerLevel server)) {
            return 0;
        }
        Optional<ServerType> type = ServerTypes.get(typeId);
        Optional<MachineHandler> handler = type.flatMap(t -> MachineHandlers.get(t.handler()));
        if (handler.isEmpty()) {
            return 0;
        }
        List<ItemStack> inputs = new ArrayList<>();
        for (int i = 0; i < GHOST_INPUTS; i++) {
            inputs.add(ghosts.getItem(i).copy());
        }
        List<ItemStack> choices = handler.get().choices(type.get(), inputs, server);
        for (int i = 0; i < choices.size(); i++) {
            if (choices.get(i).is(outputs.get(0).getItem())) {
                return i;
            }
        }
        return 0;
    }

    @Override
    public boolean isGhostSlot(int slot) {
        return patterns && slot >= firstGhost && slot < firstGhost + GHOST_INPUTS;
    }

    /** Server side: a dragged ingredient sets an input ghost (processing keeps its count, crafting one). */
    @Override
    public void setGhost(int slot, ItemStack stack) {
        if (!isGhostSlot(slot) || session == null) {
            return;
        }
        int index = slots.get(slot).getContainerSlot();
        ItemStack next = stack.isEmpty() ? ItemStack.EMPTY
                : stack.copyWithCount(processing() ? Math.max(1, Math.min(stack.getCount(), stack.getMaxStackSize())) : 1);
        ghosts.setItem(index, next);
        updateOutputs();
    }

    /** Pattern Terminal: the input ghost (0-8) as the encoder has it (tests). */
    public ItemStack ghost(int index) {
        return ghosts.getItem(index);
    }

    /** Pattern Terminal, server side: what Encode would write, or null (tests). */
    public EncodedPattern encodable() {
        return encodable;
    }

    /** Client side: applies contents from the server. */
    public void applyContents(TerminalContentsPayload payload) {
        if (payload.reset()) {
            items.clear();
            fluids.clear();
            chemicals.clear();
        }
        Map<ItemKey, Long> itemDelta = new HashMap<>();
        payload.items().forEach(e -> itemDelta.put(e.getKey(), e.getValue()));
        Map<FluidKey, Long> fluidDelta = new HashMap<>();
        payload.fluids().forEach(e -> fluidDelta.put(e.getKey(), e.getValue()));
        items.apply(itemDelta);
        fluids.apply(fluidDelta);
        Map<dev.rackmount.storage.ChemicalKey, Long> chemicalDelta = new HashMap<>();
        payload.chemicals().forEach(e -> chemicalDelta.put(e.getKey(), e.getValue()));
        chemicals.apply(chemicalDelta);
        contentsVersion++;
    }

    public Map<ItemKey, Long> items() {
        return items.asMap();
    }

    public Map<FluidKey, Long> fluids() {
        return fluids.asMap();
    }

    public Map<dev.rackmount.storage.ChemicalKey, Long> chemicals() {
        return chemicals.asMap();
    }

    /** Changes whenever the contents change (the screen re-sorts then). */
    public int contentsVersion() {
        return contentsVersion;
    }

    // ---- interaction ---------------------------------------------------------------------------

    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (id >= BUTTON_MODE && id <= BUTTON_CLEAR) {
            if (!patterns) {
                return false;
            }
            if (session != null) {
                encoderButton(id);
            }
            return true;
        }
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

    /**
     * Shift-click on an inventory slot: the whole stack goes into the network (a blank pattern
     * goes to the encoder). Shift-click on an encoder slot: its pattern goes to the inventory.
     */
    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        if (index < 0 || index >= slots.size()) {
            return ItemStack.EMPTY;
        }
        Slot slot = slots.get(index);
        if (!slot.hasItem() || !slot.mayPickup(player)) {
            return ItemStack.EMPTY;
        }
        if (slot.container == patternSlots) {
            ItemStack stack = slot.getItem();
            moveItemStackTo(stack, 0, 36, true);
            slot.setChanged();
            return ItemStack.EMPTY;
        }
        if (patterns && slot.getItem().is(RackmountItems.BLANK_PATTERN.get())) {
            moveItemStackTo(slot.getItem(), firstGhost - 2, firstGhost - 1, false);
            slot.setChanged();
            return ItemStack.EMPTY;
        }
        if (session != null) {
            session.insertFromSlot(slot);
        }
        return ItemStack.EMPTY;
    }

    @Override
    public void clicked(int slotId, int button, ClickType clickType, Player player) {
        if (patterns && slotId >= firstGhost && slotId < slots.size()) {
            int index = slots.get(slotId).getContainerSlot();
            if (index < GHOST_INPUTS) {
                clickGhost(index, button, clickType);
            }
            return; // ghost slots never move real items
        }
        super.clicked(slotId, button, clickType, player);
    }

    @Override
    public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
        return !(slot instanceof GhostSlot) && super.canTakeItemForPickAll(stack, slot);
    }

    /**
     * Left-click with an item sets a copy (processing: the same item adds one), right-click takes
     * one away, a click with an empty cursor or a shift-click clears the slot.
     */
    private void clickGhost(int index, int button, ClickType clickType) {
        ItemStack carried = getCarried();
        ItemStack current = ghosts.getItem(index);
        ItemStack next = current;
        if (clickType == ClickType.QUICK_MOVE || (clickType == ClickType.PICKUP && carried.isEmpty() && button == 0)) {
            next = ItemStack.EMPTY;
        } else if (clickType == ClickType.PICKUP && button == 1) {
            next = current.getCount() > 1 && processing() ? current.copyWithCount(current.getCount() - 1) : ItemStack.EMPTY;
            if (!carried.isEmpty() && current.isEmpty()) {
                next = carried.copyWithCount(1);
            }
        } else if (clickType == ClickType.PICKUP && !carried.isEmpty()) {
            boolean same = ItemStack.isSameItemSameComponents(carried, current);
            next = same && processing() ? current.copyWithCount(Math.min(current.getCount() + 1, current.getMaxStackSize()))
                    : carried.copyWithCount(1);
        } else {
            return;
        }
        ghosts.setItem(index, next);
        updateOutputs();
    }

    private void encoderButton(int id) {
        switch (id) {
            case BUTTON_MODE -> {
                data.set(1, data.get(1) == 1 ? 0 : 1);
                if (data.get(1) == 0) {
                    for (int i = 0; i < GHOST_INPUTS; i++) {
                        ItemStack s = ghosts.getItem(i);
                        if (s.getCount() > 1) {
                            ghosts.setItem(i, s.copyWithCount(1));
                        }
                    }
                }
            }
            case BUTTON_TYPE_PREV -> data.set(2, data.get(2) - 1);
            case BUTTON_TYPE_NEXT -> data.set(2, data.get(2) + 1);
            case BUTTON_CHOICE -> data.set(3, data.get(3) + 1);
            case BUTTON_CLEAR -> {
                for (int i = 0; i < GHOST_INPUTS; i++) {
                    ghosts.setItem(i, ItemStack.EMPTY);
                }
            }
            case BUTTON_ENCODE -> encode();
            default -> {
            }
        }
        updateOutputs();
    }

    /** Server side: the outputs the inputs make, from the recipe. */
    private void updateOutputs() {
        if (!(level instanceof ServerLevel server)) {
            return;
        }
        List<ItemStack> inputs = new ArrayList<>();
        for (int i = 0; i < GHOST_INPUTS; i++) {
            inputs.add(ghosts.getItem(i).copy());
        }
        encodable = processing() ? processingPattern(inputs, server) : craftingPattern(inputs, server);
        for (int i = 0; i < GHOST_OUTPUTS; i++) {
            List<ItemStack> outputs = encodable == null ? List.of() : encodable.outputs();
            ghosts.setItem(GHOST_INPUTS + i, i < outputs.size() ? outputs.get(i).copy() : ItemStack.EMPTY);
        }
        broadcastChanges();
    }

    private static EncodedPattern craftingPattern(List<ItemStack> grid, ServerLevel level) {
        for (ServerType type : ServerTypes.all().values()) {
            if (!type.handler().equals(MachineHandlers.CRAFTING)) {
                continue;
            }
            Optional<MachineHandler.Operation> op = MachineHandlers.get(type.handler())
                    .flatMap(h -> h.resolve(type, grid, null, level));
            if (op.isPresent()) {
                return EncodedPattern.crafting(grid, op.get().outputs());
            }
        }
        return null;
    }

    /**
     * A processing pattern's inputs are exactly what one operation takes, so a plan and a running
     * job count the same items.
     */
    /**
     * A processing pattern's inputs: what each need takes, in order. A need from its own slot (the
     * Slice'n'Splice's) keeps its place, gaps included, so the machine finds the recipe again.
     */
    public static List<ItemStack> exactInputs(List<MachineHandler.Need> needs) {
        List<ItemStack> exact = new ArrayList<>();
        List<ItemStack> anywhere = new ArrayList<>();
        for (MachineHandler.Need n : needs) {
            if (n.slot() >= 0) {
                while (exact.size() <= n.slot()) {
                    exact.add(ItemStack.EMPTY);
                }
                exact.set(n.slot(), n.key().toStack(n.count()));
            } else {
                anywhere.add(n.key().toStack(n.count()));
            }
        }
        exact.addAll(anywhere);
        return exact;
    }

    private EncodedPattern processingPattern(List<ItemStack> inputs, ServerLevel level) {
        Optional<ResourceLocation> id = selectedType();
        Optional<ServerType> type = id.flatMap(ServerTypes::get);
        Optional<MachineHandler> handler = type.flatMap(t -> MachineHandlers.get(t.handler()));
        if (type.isEmpty() || handler.isEmpty() || inputs.stream().allMatch(ItemStack::isEmpty)) {
            return null;
        }
        List<ItemStack> choices = handler.get().choices(type.get(), inputs, level);
        Item selected = choices.isEmpty() ? null : choices.get(Math.floorMod(data.get(3), choices.size())).getItem();
        Optional<MachineHandler.Operation> op = handler.get().resolve(type.get(), inputs, selected, level);
        if (op.isEmpty()) {
            return null;
        }
        List<ItemStack> exact = exactInputs(op.get().needs());
        Optional<MachineHandler.Operation> again = handler.get().resolve(type.get(), exact, selected, level);
        if (again.isEmpty() || again.get().token() != op.get().token()) {
            return null; // the machine needs the items in their places: keep the player's slots, if exact
        }
        return EncodedPattern.processing(id.get(), exact, op.get().outputs(), selected);
    }

    /** A blank pattern becomes the encoded pattern; an encoded pattern in the output slot is rewritten. */
    private void encode() {
        if (encodable == null || !encodable.valid()) {
            return;
        }
        ItemStack out = patternSlots.getItem(1);
        if (out.getItem() instanceof EncodedPatternItem) {
            patternSlots.setItem(1, EncodedPatternItem.of(out.getItem(), encodable));
            return;
        }
        ItemStack blank = patternSlots.getItem(0);
        if (!out.isEmpty() || !blank.is(RackmountItems.BLANK_PATTERN.get())) {
            return;
        }
        blank.shrink(1);
        patternSlots.setItem(0, blank);
        patternSlots.setItem(1, EncodedPatternItem.of(RackmountItems.ENCODED_PATTERN.get(), encodable));
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        if (patterns && !level.isClientSide) {
            clearContainer(player, patternSlots);
        }
        if (session != null) {
            session.close();
        }
    }

    @Override
    public boolean stillValid(Player player) {
        if (session != null && session.isWireless()) {
            return session.isOpen(); // the network ends it out of range (TerminalHub)
        }
        return stillValid(access, player, patterns ? RackmountBlocks.PATTERN_TERMINAL.get() : RackmountBlocks.TERMINAL.get());
    }
}
