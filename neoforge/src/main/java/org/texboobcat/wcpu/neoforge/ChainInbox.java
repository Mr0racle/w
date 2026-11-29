package org.texboobcat.wcpu.neoforge;

import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorPackage;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorRoutingTable;
import java.util.List;
import net.minecraft.core.BlockPos;

// A chain conveyor as the special rule sees it: a queue of work handed over by conveyors in other
// regions, run by the owner at the start of its own tick, plus the few operations it applies. They
// are here, implemented by the mixin, so that code outside it never calls into Create's class.
public interface ChainInbox {
    void wcpu$enqueue(Runnable work);

    boolean wcpu$addLooping(ChainConveyorPackage box);

    boolean wcpu$addTravelling(ChainConveyorPackage box, BlockPos connection);

    // Applies a copy of a neighbour's routing entries as that neighbour's advertiseTo would.
    void wcpu$advertiseFrom(List<ChainConveyorRoutingTable.RoutingTableEntry> copy, BlockPos connection);
}
