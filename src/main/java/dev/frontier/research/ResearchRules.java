package dev.frontier.research;

import com.google.gson.Gson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Server and client load the same bundled bill of materials. No packet contains a price. */
public final class ResearchRules {
    public record Sample(String code, String name, String id, String recipe, String first, int a, String second,
                         int b, int make, int read, int power) {
        public String item(int port) { return port == 0 ? first : second; }
        public int units(int port) { return port == 0 ? a : b; }
        /** Older saves may have sample tickets. Never spend one against partly paid ingredients. */
        public int legacyAvailable(int waiting,int stock,int heldA,int heldB) {
            if(stock<=0)return 0;
            int committed=Math.max(Math.ceilDiv(heldA,a),Math.ceilDiv(heldB,b));
            return Math.min(stock,Math.max(0,waiting-committed));
        }
        public boolean chuck() { return !"XB".contains(code); }
        public boolean head() { return "PHS".contains(code); }
    }
    public record Node(String code, String id, String name, String chapter, List<String> requires,
                       String witness, Map<String,Integer> samples, Map<String,Integer> goods,
                       String linked, String effect) {
        public Node {
            requires = List.copyOf(requires);
            samples = Collections.unmodifiableMap(new LinkedHashMap<>(samples));
            goods = Collections.unmodifiableMap(new LinkedHashMap<>(goods));
        }
        public boolean delivery() { return !goods.isEmpty(); }
        public boolean scale() { return code.startsWith("K"); }
        public int sum() { return samples.values().stream().mapToInt(i->i).sum()+goods.values().stream().mapToInt(i->i).sum(); }
        public String item(int i) { return nth(goods, i); }
        public String sample(int i) { return nth(samples, i); }
        private static String nth(Map<String,Integer> map, int i) {
            if (i >= 0) for (String k : map.keySet()) if (i-- == 0) return k;
            return "";
        }
        /** Shared sample rows have exactly one owner, even while the D gate is still locked. */
        public Node owner(String key) {
            Node link = NODES.get(linked);
            return link != null && link.samples.containsKey(key) ? link : this;
        }
    }
    private record Data(Map<String, Node> nodes, Map<String, Sample> samples) {}
    public static final Map<String, Node> NODES;
    public static final Map<String, Sample> SAMPLES;
    public static final List<Node> ALL;
    public static final Map<String, String> PARENT;
    static {
        try (var input = ResearchRules.class.getResourceAsStream("/frontier/research.json")) {
            var data = new Gson().fromJson(new InputStreamReader(Objects.requireNonNull(input), StandardCharsets.UTF_8), Data.class);
            NODES = Collections.unmodifiableMap(data.nodes);
            SAMPLES = Collections.unmodifiableMap(data.samples);
            ALL = List.copyOf(NODES.values());
            Map<String,String> links = new HashMap<>();
            for (Node n : ALL) if (!n.linked.isEmpty()) links.put(n.linked, n.code);
            PARENT = Map.copyOf(links);
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
    public static Node find(String name) {
        if (name==null) return null;
        return NODES.get(name.substring(name.lastIndexOf('/')+1).toUpperCase(Locale.ROOT));
    }
    static Node at(int n) { return n >= 0 && n < ALL.size() ? ALL.get(n) : null; }
    private ResearchRules() {}
}
