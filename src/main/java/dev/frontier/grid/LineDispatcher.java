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
    // Separate rotation for the four eligible groups. Advancing one raw index
    // would bias the tap preceding a long run of producers or idle nodes.
    private int producer, consumer, charge, discharge;

    LineDispatcher(Port[] ports, int towers) {
        this.ports = ports;
        limit = (int)Math.min(Integer.MAX_VALUE, BASE * (1L + towers));
    }

    void step() {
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
        flow = 0;
        if ((offers == 0 && reserves == 0) || (needs == 0 && capacity == 0)) return;
        int free = take(false, offers, (int)Math.min(limit, needs + capacity));
        int draw = 0;
        if (free < demand && free < limit && reserves > 0) {
            draw = take(true, reserves, Math.min(limit, demand) - free);
            free += draw;
        }
        if (free == 0) return;
        flow = send(false, needs, free);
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
