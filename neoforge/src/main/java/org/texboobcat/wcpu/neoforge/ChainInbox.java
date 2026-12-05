package org.texboobcat.wcpu.neoforge;

// A chain conveyor as the special rule sees it: a mailbox for what conveyors in other regions send
// it, delivered by the owner at the start of its own tick. It is here, implemented by the mixin,
// so that code outside it never calls into Create's class.
public interface ChainInbox {
    void wcpu$post(int sender, ChainMessage message);
}
