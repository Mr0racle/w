package org.texboobcat.wcpu.neoforge;

// A block entity's queue of work handed to it by block entities in other regions. The owner
// runs it at the start of its own tick, on the thread that owns it.
public interface ChainInbox {
    void wcpu$enqueue(Runnable work);
}
