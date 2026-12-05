package org.texboobcat.wcpu.neoforge;

import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorPackage;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorRoutingTable;
import java.util.List;
import net.minecraft.core.BlockPos;

// What one chain conveyor sends another that another region owns. The sender has already taken the
// package out of its own lists, and the routing entries are a copy, so no message points into the
// sender's state.
public sealed interface ChainMessage {

    record Looping(ChainConveyorPackage box) implements ChainMessage {
    }

    record Travelling(ChainConveyorPackage box, BlockPos connection) implements ChainMessage {
    }

    record Advertise(List<ChainConveyorRoutingTable.RoutingTableEntry> copy, BlockPos connection)
        implements ChainMessage {
    }
}
