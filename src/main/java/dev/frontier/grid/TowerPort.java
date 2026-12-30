package dev.frontier.grid;

import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

/** An M2 terminal has one rate budget and one real mailbox, independent of
 * the number of spans. The neighbour is resolved afresh for each dispatch. */
abstract class TowerPort extends LineDispatcher.Port {
    static final int NONE = 0, SOURCE = 1, LOAD = 2, STORE = 3;
    final int rate, mode;
    int pending, role;
    @Nullable private IEnergyStorage target;

    TowerPort(int rate, int mode, int pending) {
        this.rate = rate;
        this.mode = mode;
        this.pending = pending;
        if (pending < 0 || pending > rate || mode < 0 || mode > WireNode.ISOLATE)
            throw new IllegalArgumentException("Invalid terminal state");
    }

    abstract IEnergyStorage resolve();
    abstract void savePending(int value);

    private void set(int value) {
        if (value != pending) {
            pending = value;
            savePending(value);
        }
    }

    @Override final void sample() {
        role = NONE;
        target = mode == WireNode.ISOLATE ? null : resolve();
        if (target == null) return;
        boolean pull = target.canExtract(), push = target.canReceive();
        if (mode == WireNode.COLLECT) role = pull || pending > 0 ? SOURCE : NONE;
        else if (mode == WireNode.FEED) role = push ? LOAD : NONE;
        else if (pull && push) role = STORE;
        else if (pull) role = SOURCE;
        else if (push) role = LOAD;
        storage = role == STORE;
        if (role == SOURCE || storage) {
            offer = pending;
            if (pull && pending < rate)
                offer += Math.clamp(target.extractEnergy(rate - pending, true), 0, rate - pending);
        }
        int delivered = 0;
        if (role == LOAD && pending > 0) {
            delivered = Math.clamp(target.receiveEnergy(pending, false), 0, pending);
            set(pending - delivered);
        }
        if ((role == LOAD || storage) && delivered < rate)
            need = Math.clamp(target.receiveEnergy(rate - delivered, true), 0, rate - delivered);
    }

    @Override final int withdraw(int amount) {
        int held = Math.min(amount, pending);
        set(pending - held);
        return held == amount ? held :
            held + Math.clamp(target.extractEnergy(amount - held, false), 0, amount - held);
    }

    @Override final int send(int amount) {
        return Math.clamp(target.receiveEnergy(amount, false), 0, amount);
    }

    @Override final void giveBack(int surplus) {
        set(pending + surplus);
    }

    final void clearTarget() { target = null; }
}
