package org.texboobcat.wcpu.neoforge.mixin.special;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorPackage;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorRoutingTable;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.texboobcat.wcpu.neoforge.ChainInbox;
import org.texboobcat.wcpu.neoforge.ChainMessage;
import org.texboobcat.wcpu.region.ForeignLinks;
import org.texboobcat.wcpu.region.RegionMailbox;
import org.texboobcat.wcpu.region.ForeignBlockEntities;

// Special rule "create-chain-conveyor". Applied only when that rule is on.
//
// A chain can run for tens of blocks, so its two ends often sit in different regions, each ticked
// by its own worker. Create hands packages and routing entries from one conveyor to the next by
// changing the next conveyor's lists directly, which two workers would do at the same time.
// Here such a handoff is not applied by the sender: it is put in the receiver's inbox, and the
// receiver applies it at the start of its own tick, on its own thread. The sender has already
// removed the package from its list, so the package is only ever in one place.
//
// A conveyor reads its neighbour through Level.getBlockEntity, which a worker is refused while that
// neighbour's region runs. The reads in tick() fall back to a plain reference for that case, since
// a reference is all the handoff needs.
//
// The inbox is emptied when the conveyor ticks, is saved, or is removed, so a package waiting in it
// is written to disk or dropped like any other, and is never lost.
@Pseudo
@Mixin(value = ChainConveyorBlockEntity.class, priority = 100)
public abstract class ChainConveyorInboxMixin implements ChainInbox {

    @Unique
    private final RegionMailbox<ChainMessage> wcpu$inbox = new RegionMailbox<>();

    @Shadow
    public ChainConveyorRoutingTable routingTable;

    @Shadow
    public abstract boolean addLoopingPackage(ChainConveyorPackage box);

    @Shadow
    public abstract boolean addTravellingPackage(ChainConveyorPackage box, BlockPos connection);

    @Override
    public void wcpu$post(int sender, ChainMessage message) {
        this.wcpu$inbox.post(sender, message);
    }

    @Unique
    private void wcpu$apply(ChainMessage message) {
        switch (message) {
            case ChainMessage.Looping looping -> addLoopingPackage(looping.box());
            case ChainMessage.Travelling travelling ->
                addTravellingPackage(travelling.box(), travelling.connection());
            case ChainMessage.Advertise advertise -> wcpu$advertiseFrom(advertise);
        }
    }

    // Applies a copy of a neighbour's routing entries as that neighbour's advertiseTo would.
    @Unique
    private void wcpu$advertiseFrom(ChainMessage.Advertise advertise) {
        ChainConveyorRoutingTable snapshot = new ChainConveyorRoutingTable();
        snapshot.entriesByDistance.addAll(advertise.copy());
        snapshot.advertiseTo(advertise.connection(), this.routingTable);
    }

    @Unique
    private void wcpu$drainInbox() {
        this.wcpu$inbox.deliver(message -> true, this::wcpu$apply);
    }

    // Posts to the conveyor's mailbox and counts the link, as the observer for what to move next.
    @Unique
    private static void wcpu$send(BlockEntity self, BlockEntity target, ChainMessage message) {
        int sender = RegionMailbox.senderId();
        ((ChainInbox) (Object) target).wcpu$post(sender, message);
        ForeignLinks.record(sender,
            ForeignBlockEntities.ownerId(self.getLevel(), target.getBlockPos()),
            ForeignLinks.Kind.MESSAGE);
    }

    @Inject(method = "tick", at = @At("HEAD"), require = 0)
    private void wcpu$drainOnTick(CallbackInfo ci) {
        wcpu$drainInbox();
    }

    @Inject(method = "write", at = @At("HEAD"), require = 0)
    private void wcpu$drainOnSave(CallbackInfo ci) {
        wcpu$drainInbox();
    }

    @Inject(method = "invalidate", at = @At("HEAD"), require = 0)
    private void wcpu$drainOnRemove(CallbackInfo ci) {
        wcpu$drainInbox();
    }

    // The neighbour as a reference, even while its region runs.
    @WrapOperation(method = "tick", require = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;getBlockEntity(Lnet/minecraft/core/BlockPos;)"
            + "Lnet/minecraft/world/level/block/entity/BlockEntity;"))
    private BlockEntity wcpu$neighbour(Level level, BlockPos pos, Operation<BlockEntity> original) {
        BlockEntity found = original.call(level, pos);
        if (found == null && ForeignBlockEntities.busyForeign(level, pos)) {
            return ForeignBlockEntities.peek(level, pos);
        }
        return found;
    }

    @WrapOperation(method = "tick", require = 0, at = @At(value = "INVOKE",
        target = "Lcom/simibubi/create/content/kinetics/chainConveyor/ChainConveyorBlockEntity;"
            + "addLoopingPackage(Lcom/simibubi/create/content/kinetics/chainConveyor/ChainConveyorPackage;)Z"))
    private boolean wcpu$handOffLooping(ChainConveyorBlockEntity target, ChainConveyorPackage box,
                                        Operation<Boolean> original) {
        if (wcpu$otherRegion(target)) {
            wcpu$send((BlockEntity) (Object) this, target, new ChainMessage.Looping(box));
            return true;
        }
        return original.call(target, box);
    }

    @WrapOperation(method = "tick", require = 0, at = @At(value = "INVOKE",
        target = "Lcom/simibubi/create/content/kinetics/chainConveyor/ChainConveyorBlockEntity;"
            + "addTravellingPackage(Lcom/simibubi/create/content/kinetics/chainConveyor/ChainConveyorPackage;"
            + "Lnet/minecraft/core/BlockPos;)Z"))
    private boolean wcpu$handOffTravelling(ChainConveyorBlockEntity target, ChainConveyorPackage box,
                                           BlockPos connection, Operation<Boolean> original) {
        if (wcpu$otherRegion(target)) {
            wcpu$send((BlockEntity) (Object) this, target,
                new ChainMessage.Travelling(box, connection));
            return true;
        }
        return original.call(target, box, connection);
    }

    // advertiseTo reads this conveyor's table and changes the neighbour's. For a neighbour in another
    // region the table is copied now, on this thread, and the neighbour applies the copy itself.
    @WrapOperation(method = "tick", require = 0, at = @At(value = "INVOKE",
        target = "Lcom/simibubi/create/content/kinetics/chainConveyor/ChainConveyorRoutingTable;"
            + "advertiseTo(Lnet/minecraft/core/BlockPos;"
            + "Lcom/simibubi/create/content/kinetics/chainConveyor/ChainConveyorRoutingTable;)V"))
    private void wcpu$advertise(ChainConveyorRoutingTable mine, BlockPos connection,
                                ChainConveyorRoutingTable theirs, Operation<Void> original) {
        BlockEntity self = (BlockEntity) (Object) this;
        BlockPos targetPos = self.getBlockPos().offset(connection);
        BlockEntity found = ForeignBlockEntities.inOtherRegion(self.getLevel(), targetPos)
            ? ForeignBlockEntities.peek(self.getLevel(), targetPos) : null;
        if (!(found instanceof ChainInbox target)) {
            original.call(mine, connection, theirs);
            return;
        }
        List<ChainConveyorRoutingTable.RoutingTableEntry> copy = new ArrayList<>(mine.entriesByDistance);
        wcpu$send(self, found, new ChainMessage.Advertise(copy, connection));
    }

    @Unique
    private boolean wcpu$otherRegion(ChainConveyorBlockEntity target) {
        BlockEntity self = (BlockEntity) (Object) this;
        return ForeignBlockEntities.inOtherRegion(self.getLevel(), ((BlockEntity) (Object) target).getBlockPos());
    }
}
