package dev.frontier.grid;

import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

/** A terminal has one rate budget and one real mailbox, independent of
 * the number of spans. The neighbour is resolved afresh for each dispatch. */
abstract class TowerPort extends LineDispatcher.Port {
    static final int NONE = 0, SOURCE = 1, LOAD = 2, STORE = 3;
    final int rate;
    int mode;
    int pending, role;
    boolean wrongDirection;
    @Nullable private IEnergyStorage target;
    @Nullable Shared shared;

    /** Two faces of one machine see the same FE buffer. Ask for the running
     * total and count only the extra amount available to this tap. This
     * still allows two HV taps to use 16,384 FE/t from a large matrix. */
    static final class Shared {
        int offered, requested;
        boolean collect, feed;
        void reset() { offered = requested = 0; }
        void include(int mode) {
            collect |= mode == WireNode.COLLECT;
            feed |= mode == WireNode.FEED;
        }
    }

    TowerPort(int rate, int mode, int pending) {
        this.rate = rate;
        this.mode = mode;
        this.pending = pending;
        if (pending < 0 || pending > rate || mode < 0 || mode > WireNode.ISOLATE)
            throw new IllegalArgumentException("Invalid terminal state");
    }

    abstract IEnergyStorage resolve();
    abstract void savePending(int value);
    boolean passivePull() { return false; }
    boolean sharedBuffer() { return true; }

    private int probe(boolean draw, int amount) {
        Shared pool = shared != null && sharedBuffer() ? shared : null;
        int reserved = pool == null ? 0 : draw ? pool.offered : pool.requested;
        int total = draw ? target.extractEnergy(reserved + amount, true) : target.receiveEnergy(reserved + amount, true);
        int grant = Math.clamp((long)total - reserved, 0, amount);
        if (pool != null) {
            if (draw) pool.offered += grant;
            else pool.requested += grant;
        }
        return grant;
    }

    final void set(int value) {
        if (value < 0 || value > rate) throw new IllegalStateException("Invalid wire balance");
        if (value != pending) {
            pending = value;
            savePending(value);
        }
    }

    @Override final void sample() {
        role = NONE;
        wrongDirection = false;
        target = mode == WireNode.ISOLATE ? null : resolve();
        if (target == null) return;
        boolean pull = target.canExtract(), push = target.canReceive();
        // Some devices turn off both sides while idle (contracts, orbital
        // ports or an empty receiver). That is not a disconnected tap.
        wrongDirection = mode == WireNode.COLLECT && !pull && push
            || mode == WireNode.FEED && !push && pull && !passivePull();
        // Never pump a bidirectional store back into itself when one face
        // was manually overridden. Opposing manual settings need correction.
        Shared store = pull && push && shared != null && sharedBuffer() ? shared : null;
        if (store != null && store.collect && store.feed && mode != WireNode.AUTO) {
            wrongDirection = true;
            return;
        }
        if (mode == WireNode.COLLECT) role = pull || pending > 0 ? SOURCE : NONE;
        else if (mode == WireNode.FEED) role = push || passivePull() ? LOAD : NONE;
        else if (pull && push) role = STORE;
        else if (pull || pending > 0 && !push) role = SOURCE;
        else if (push) role = LOAD;
        storage = role == STORE;
        if (role == SOURCE || storage && (store == null || !store.feed)) {
            offer = pending;
            if (pull && pending < rate) offer += probe(true, rate - pending);
        }
        int delivered = 0;
        if (role == LOAD && pending > 0 && push) {
            delivered = Math.clamp(target.receiveEnergy(pending, false), 0, pending);
            set(pending - delivered);
        }
        if ((role == LOAD || storage && (store == null || !store.collect)) && delivered < rate)
            need = push ? probe(false, rate - delivered) : rate - pending;
    }

    @Override final int withdraw(int amount) {
        int held = Math.min(amount, pending);
        set(pending - held);
        return held == amount ? held :
            held + Math.clamp(target.extractEnergy(amount - held, false), 0, amount - held);
    }

    @Override final int send(int amount) {
        if (mode == WireNode.FEED && passivePull() && !target.canReceive()) {
            int accepted = Math.min(rate - pending, amount);
            set(pending + accepted);
            return accepted;
        }
        return Math.clamp(target.receiveEnergy(amount, false), 0, amount);
    }

    @Override final void giveBack(int surplus) {
        set(pending + surplus);
    }

    final void clearTarget() { target = null; }
}
