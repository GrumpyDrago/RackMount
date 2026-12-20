package dev.rackmount.compat.mekanism;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.blockentity.InterfaceRackBlockEntity;
import mekanism.api.Action;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalHandler;

/** The Interface Rack's chemical import (DESIGN.md §14.3): one tank, insert only, like its fluid tank. */
final class InterfaceChemicalHandler implements IChemicalHandler {

    private final InterfaceRackBlockEntity rack;

    InterfaceChemicalHandler(InterfaceRackBlockEntity rack) {
        this.rack = rack;
    }

    @Override
    public int getChemicalTanks() {
        return 1;
    }

    @Override
    public ChemicalStack getChemicalInTank(int tank) {
        return rack.bufferedChemical().flatMap(MekanismChemicalBridge::holder)
                .map(h -> new ChemicalStack(h, rack.bufferedChemicalAmount()))
                .orElse(ChemicalStack.EMPTY);
    }

    @Override
    public void setChemicalInTank(int tank, ChemicalStack stack) {
        // Import only: nothing outside may set the buffer.
    }

    @Override
    public long getChemicalTankCapacity(int tank) {
        return RackmountConfig.INTERFACE_CHEMICAL_BUFFER_MB.get();
    }

    @Override
    public boolean isValid(int tank, ChemicalStack stack) {
        return true;
    }

    @Override
    public ChemicalStack insertChemical(int tank, ChemicalStack stack, Action action) {
        if (stack.isEmpty() || tank != 0) {
            return stack;
        }
        long n = rack.insertChemical(MekanismChemicalBridge.key(stack.getChemical()), stack.getAmount(), action.simulate());
        return stack.copyWithAmount(stack.getAmount() - n);
    }

    @Override
    public ChemicalStack extractChemical(int tank, long amount, Action action) {
        return ChemicalStack.EMPTY;
    }
}
