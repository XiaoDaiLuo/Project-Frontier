package dev.frontier.integration;

import dev.frontier.industry.Catalog;
import dev.frontier.research.ResearchRules.Node;
import dev.frontier.research.ResearchRules.Sample;
import dev.frontier.tech.Technology;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** A possible next batch. No machine, territory, module or in-flight batch is inspected. */
final class JeiForecast {
    private JeiForecast() {}

    static int tier(String family, Set<String> grants) {
        if (!family.isEmpty())
            for (int i=3; i>0; --i) if (grants.contains(family+i)) return i;
        return 0;
    }

    record Batch(Catalog.Process job, List<String> gates, List<String> missing, String improvement,
                 boolean improved, String family, int tier) {
        boolean allowed() { return missing.isEmpty(); }
        Technology.Rates rates(int module) {
            return Technology.rates(job, module, allowed() && improved, allowed() ? tier : 0);
        }
    }

    static Batch batch(Catalog.Process job, Set<String> grants) {
        var gates=Stream.of(Technology.machineRequired(job.machine), Technology.required(job))
                .filter(code -> !code.isEmpty()).distinct().toList();
        var missing=gates.stream().filter(code -> code.equals("version") || !grants.contains(code)).toList();
        var node=Technology.improvement(job);
        var family=Technology.scale(job.machine);
        return new Batch(job, gates, missing, node, !node.isEmpty() && grants.contains(node),
                family, tier(family, grants));
    }

    /** Parallel and fast are mutually exclusive bench modes. The hand crimp has neither. */
    record Bench(int lanes, int parallelWatts, boolean fast, int fastMake, int fastRead, int fastWatts) {}
    static Bench bench(Sample sample, Set<String> grants) {
        int lanes=sample.power()==0 ? 1 : 1+tier("KB", grants);
        return new Bench(lanes, lanes*sample.power(), sample.power()>0 && grants.contains("B4"),
                sample.make()/2, sample.read()/2, sample.power()*3);
    }

    /** A shared reading belongs to its originating order. Unread can include samples on the bench. */
    static int credited(Node n, String key, boolean reading, Map<String,Integer> paid) {
        int target=(reading ? n.samples() : n.goods()).get(key);
        var owner=reading ? n.owner(key) : n;
        return Math.clamp(paid.getOrDefault(owner.code()+"/"+key, 0), 0, target);
    }

    record Progress(int paid, int goods, int read, int samples) {}
    static Progress progress(Node n, Map<String,Integer> paid) {
        int delivered=0, goods=0, read=0, samples=0;
        for (var e:n.goods().entrySet()) {
            delivered+=credited(n, e.getKey(), false, paid);
            goods+=e.getValue();
        }
        for (var e:n.samples().entrySet()) {
            read+=credited(n, e.getKey(), true, paid);
            samples+=e.getValue();
        }
        return new Progress(delivered, goods, read, samples);
    }
}
