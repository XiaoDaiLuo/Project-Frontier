package dev.frontier.grid;

/**
 * Allocation-free after topology construction. One pass samples the terminals,
 * two phases dispatch generation first and storage second. No queued power lives
 * on a transient graph: refused units return to the originating tap.
 */
final class LineDispatcher {
    static final int BASE = 8192;

    abstract static class Port {
        int offer, need, drawn, sent;
        boolean storage;
        abstract void sample();
        abstract int withdraw(int request);
        abstract int send(int available);
        abstract void giveBack(int surplus);
    }

    final int limit;
    final Port[] ports;
    int flow, demand, supply;
    // UI packets are sampled every five ticks. Keep a full second of *actual*
    // dispatches here so a cyclic machine can't disappear between two samples.
    private static final int WINDOW = 20;
    private final int[] rates = new int[WINDOW * 4];
    private long flows, demands, supplies;
    private int cursor, count, blockage, saturated, shortfall;
    // Separate rotation for the four eligible groups. Advancing one raw index
    // would bias the tap preceding a long run of producers or idle nodes.
    private int producer, consumer, charge, discharge;

    LineDispatcher(Port[] ports, int towers) {
        this.ports = ports;
        limit = (int)Math.min(Integer.MAX_VALUE, BASE * (1L + towers));
    }

    void step() {
        blockage = 0;
        dispatch();
        flows += (long)flow - rates[cursor];
        demands += (long)demand - rates[cursor + 1];
        supplies += (long)supply - rates[cursor + 2];
        int expired = rates[cursor + 3];
        if (expired == 7) saturated--;
        if (expired == 6) shortfall--;
        if (blockage == 7) saturated++;
        if (blockage == 6) shortfall++;
        rates[cursor] = flow;
        rates[cursor + 1] = demand;
        rates[cursor + 2] = supply;
        rates[cursor + 3] = blockage;
        if ((cursor += 4) == rates.length) cursor = 0;
        if (count < WINDOW) count++;
    }

    private int mean(long sum) { return count == 0 ? 0 : (int)((sum + count / 2) / count); }
    int meanFlow() { return mean(flows); }
    int meanDemand() { return mean(demands); }
    int meanSupply() { return mean(supplies); }

    int issue() {
        return saturated > 0 ? 7 : shortfall > 0 ? 6 : 0;
    }

    private void dispatch() {
        long offers = 0, needs = 0, reserves = 0, capacity = 0;
        for (Port port : ports) {
            port.offer = port.need = port.drawn = port.sent = 0;
            port.storage = false;
            port.sample();
            if (port.storage) {
                reserves += port.offer;
                capacity += port.need;
            } else {
                offers += port.offer;
                needs += port.need;
            }
        }
        supply = (int)Math.min(Integer.MAX_VALUE, offers);
        demand = (int)Math.min(Integer.MAX_VALUE, needs);
        if (offers + reserves < needs) blockage = 6;
        flow = 0;
        if ((offers == 0 && reserves == 0) || (needs == 0 && capacity == 0)) return;
        int free = take(false, offers, (int)Math.min(limit, needs + capacity));
        int draw = 0;
        if (free < demand && free < limit && reserves > 0) {
            draw = take(true, reserves, Math.min(limit, demand) - free);
            free += draw;
        }
        if (free < Math.min(limit, demand)) blockage = 6;
        if (free == 0) return;
        flow = send(false, needs, free);
        if (flow == limit && needs > limit) blockage = 7;
        else if (flow == needs) blockage = 0;
        if (free > flow && draw == 0 && capacity > 0) flow += send(true, capacity, free - flow);
        int overflow = free - flow;
        if (overflow > 0) {
            for (Port port : ports) {
                if (port.drawn == 0) continue;
                int refund = Math.min(overflow, port.drawn);
                port.giveBack(refund);
                port.drawn -= refund;
                overflow -= refund;
                if (overflow == 0) break;
            }
        }
    }

    private int take(boolean reserve, long sum, int amount) {
        int left = amount;
        boolean first = true;
        for (int n = 0, i = reserve ? discharge : producer; n < ports.length && left > 0 && sum > 0; n++) {
            Port port = ports[i];
            if (++i == ports.length) i = 0;
            if (port.storage != reserve || port.offer <= 0) continue;
            if (first) {
                first = false;
                if (reserve) discharge = i;
                else producer = i;
            }
            int quota = (int)Math.min(port.offer, (long)left * port.offer / sum);
            sum -= port.offer;
            if (quota == 0) continue;
            port.drawn = Math.clamp(port.withdraw(quota), 0, quota);
            left -= port.drawn;
        }
        return amount - left;
    }

    private int send(boolean reserve, long sum, int amount) {
        int left = amount;
        boolean first = true;
        for (int n = 0, i = reserve ? charge : consumer; n < ports.length && left > 0 && sum > 0; n++) {
            Port port = ports[i];
            if (++i == ports.length) i = 0;
            if (port.storage != reserve || port.need <= 0) continue;
            if (first) {
                first = false;
                if (reserve) charge = i;
                else consumer = i;
            }
            int quota = (int)Math.min(port.need, (long)left * port.need / sum);
            sum -= port.need;
            if (quota == 0) continue;
            port.sent = Math.clamp(port.send(quota), 0, quota);
            left -= port.sent;
        }
        return amount - left;
    }
}
