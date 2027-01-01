package dev.frontier.tech;

import dev.frontier.industry.Catalog.Process;
import dev.frontier.tech.Technology.Rates;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Selected settings apply to the next batch. A paid batch carries a separate immutable quote. */
public final class Production {
    private final Binding binding;
    private record Batch(String key, Rates rates, int module, boolean improve, int tier,
                         boolean fixed, boolean trialBatch) {}
    private Batch batch;
    private boolean improve, invalid, nextLimit, nextTrial;
    private int tier, limit, trial;
    public Production(Binding binding) { this.binding = binding; }
    public boolean locked() { return batch != null || invalid; }
    public boolean active() { return batch != null; }
    public boolean invalid() { return invalid; }
    public int quotedModule(int installed) { return batch == null ? installed : batch.module; }

    public Rates rates(Process job, int module) {
        return batch == null ? Technology.rates(job, module, improve, tier) : batch.rates;
    }

    public void begin(Process job, int module, Rates rate) {
        begin(job, module, rate, true);
    }

    public void begin(Process job, int module, Rates rate, boolean fixed) {
        if (locked()) throw new IllegalStateException("Batch already started or invalid");
        batch = new Batch(job.presetKey(), rate, module, improve, tier, fixed, improve && trial > 0);
        nextLimit = nextTrial = false;
    }

    /** Called only after every output, including byproducts and fluids, was committed. */
    public boolean complete() {
        batch = null;
        boolean pause = !nextLimit && limit > 0 && --limit == 0;
        if (!nextTrial && trial > 0 && --trial == 0) {
            improve = false;
            pause = true;
        }
        nextLimit = nextTrial = false;
        return pause;
    }

    public void clear() {
        batch = null;
        resetSelection();
    }

    /** Changing the input filter cannot cancel work already paid for. */
    public void resetSelection() {
        nextLimit = nextTrial = active();
        invalid = improve = false;
        tier = limit = trial = 0;
    }

    public void rejectLegacy() {
        clear();
        invalid = true;
    }

    private boolean has(MinecraftServer server, String code) {
        return Technology.has(server, binding.team(), code);
    }

    /** An empty result authorizes this step. A changed preset never falls through to automatic mode. */
    public String denied(MinecraftServer server, String machine, Process job, int module, boolean fixed) {
        if (batch == null) return nextDenied(server, machine, job, fixed);
        if (job == null || !batch.key.equals(job.presetKey())) return "version";
        return check(server, machine, job, batch.fixed, batch.improve, batch.tier, 0, batch.trialBatch ? 1 : 0);
    }

    /** Input filters, cards and supply buttons always follow the next selection. */
    public String nextDenied(MinecraftServer server, String machine, Process job, boolean fixed) {
        if (invalid) return "version";
        return check(server, machine, job, fixed, improve, tier, limit, trial);
    }

    private String check(MinecraftServer server, String machine, Process job, boolean fixed,
                         boolean tuned, int scale, int limit, int trial) {
        String gate = Technology.machineRequired(machine);
        String required = job == null ? gate : Technology.required(job);
        if ("version".equals(required)) return required;
        if (!fixed && job != null && Technology.fixedOnly(job)) return "locked";
        if (gate.isEmpty() && required.isEmpty() && !tuned && scale == 0 && limit == 0 && trial == 0)
            return binding.transfer() ? "" : "binding";
        if (!binding.running()) return "binding";
        if (!has(server, gate)) return gate;
        if (!gate.equals(required) && !has(server, required)) return required;
        if (tuned || limit != 0 || scale != 0 || trial != 0) {
            if (!fixed || job == null) return "locked";
            String code = Technology.improvement(job);
            if (tuned && code.isEmpty()) return "version";
            if (tuned && !has(server, code)) return code;
            if (limit > 0 && !has(server, "A1")) return "A1";
            if (scale > 0) {
                String key = Technology.scale(machine);
                if (key.isEmpty()) return "version";
                if (!has(server, key + scale)) return key + scale;
            }
        }
        return "";
    }

    public static final int TUNE = 64, SCALE = 65, ABORT = 69, LIMIT = 70, TRIAL = 135;
    public static final int LAST = TRIAL + 3;
    public boolean configure(ServerPlayer player, Process job, int action) {
        if (!binding.canManageInventory(player) || !binding.running()) return false;
        // 69 was "cancel batch" in 1.2.5. A stale packet must never discard work.
        if (action == ABORT) return false;
        if (job == null || invalid) return false;
        var server = player.getServer();
        if (action == TUNE || action >= TRIAL && action <= LAST) {
            String node = Technology.improvement(job);
            if (node.isEmpty() || !has(server, node)) return false;
            if (action >= TRIAL) {
                if (!"M0".equals(node)) return false;
                improve = true;
                trial = action - TRIAL + 1;
                limit = 0;
            } else {
                // Enabling continuous operation always supersedes a finite trial.
                improve = trial > 0 || !improve;
                trial = 0;
            }
            nextTrial = active();
        } else if (action >= SCALE && action < ABORT) {
            String key = Technology.scale(job.machine);
            int next = action - SCALE;
            if (next > 0 && (key.isEmpty() || !has(server, key + next))) return false;
            tier = next;
        } else if (action >= LIMIT && action <= LIMIT + 64) {
            if (!has(server, "A1")) return false;
            limit = action - LIMIT;
            if (trial > 0) {
                trial = 0;
                nextTrial = active();
            }
            player.displayClientMessage(Component.literal(limit == 0 ? "A1：已取消批数限制" :
                    "A1 · "+(active() && !nextLimit?"含正在做的这批，":"")+"完成 "+limit+" 批后停机"), true);
            return true;
        } else return false;
        player.displayClientMessage(Component.literal("工艺改良 · 从下一批开始生效"), true);
        return true;
    }

    /** The menu syncs simple numeric options, never a mutable account or another team's stock. */
    public int data(MinecraftServer server, String machine, Process job, int field) {
        return switch (field) {
            case 16 -> improve ? 1 : 0;
            case 17 -> tier;
            case 18 -> limit;
            case 19 -> job != null && !Technology.improvement(job).isEmpty() && has(server, Technology.improvement(job)) ? 1 : 0;
            case 20 -> {
                String key = Technology.scale(machine);
                int best = 0;
                if (!key.isEmpty()) for (int i = 3; i > 0; i--)
                    if (has(server, key + i)) { best = i; break; }
                yield best;
            }
            case 22 -> has(server, "A1") ? 1 : 0;
            case 23 -> trial;
            case 24 -> active() ? 1 : 0;
            case BatchReading.CLAIMED -> binding.claimed() ? 1 : 0;
            case BatchReading.NEXT_LIMIT -> nextLimit ? 1 : 0;
            default -> 0;
        };
    }

    public void save(CompoundTag data, Process selected) {
        data.putBoolean("TechImprove", improve);
        data.putInt("TechTier", tier);
        data.putInt("TechLimit", limit);
        data.putInt("TechTrial", trial);
        if (selected != null) data.putString("TechPreset", selected.presetKey());
        if (invalid) data.putBoolean("TechMismatch", true);
        if (batch == null) return;
        data.putBoolean("TechConsumed", true);
        data.putBoolean("TechBatchFixed", batch.fixed);
        if (batch.trialBatch) data.putBoolean("TechBatchTrial", true);
        if (nextLimit) data.putBoolean("TechNextLimit", true);
        if (nextTrial) data.putBoolean("TechNextTrial", true);
        data.putString("TechJob", batch.key);
        data.putInt("TechModule", batch.module);
        data.putBoolean("TechBatchImprove", batch.improve);
        data.putInt("TechBatchTier", batch.tier);
        data.putInt("TechTicks", batch.rates.ticks());
        data.putInt("TechWatts", batch.rates.watts());
        data.putInt("TechStep", batch.rates.step());
    }

    public void load(CompoundTag data, Process selected, Process current, int module, int progress) {
        clear();
        improve = data.getBoolean("TechImprove");
        tier = data.getInt("TechTier");
        limit = data.getInt("TechLimit");
        trial = data.getInt("TechTrial");
        invalid = data.getBoolean("TechMismatch") || tier < 0 || tier > 3 || limit < 0 || limit > 64
                || trial < 0 || trial > 4 || data.contains("TechPreset")
                && (selected == null || !selected.presetKey().equals(data.getString("TechPreset")));
        if (invalid) { tier = limit = trial = 0; return; }
        boolean consumed = data.getBoolean("TechConsumed");
        if (progress < 0 || progress == 0 && (data.contains("TechJob") || consumed)
                || consumed != data.contains("TechBatchFixed")) { invalid = true; return; }
        if (progress == 0) return;
        if (current == null || !consumed && selected != null && selected != current) { invalid = true; return; }
        if (!data.contains("TechJob")) {
            // r3 used only the machine-local index and module. Its catalogue prefix is unchanged.
            if (consumed || data.contains("TechImprove") || Technology.fixedOnly(current) || progress >= current.ticks) {
                invalid = true;
                return;
            }
            begin(current, module, Technology.rates(current, module, false, 0), selected != null);
            return;
        }
        int scale = data.getInt("TechBatchTier");
        boolean improved = data.getBoolean("TechBatchImprove");
        int paidModule = data.getInt("TechModule");
        boolean fixed = consumed ? data.getBoolean("TechBatchFixed") : selected != null;
        if (scale < 0 || scale > 3 || paidModule < 0 || paidModule > 2 || !consumed && paidModule != module ||
                !data.contains("TechModule") || !data.contains("TechBatchTier") || !data.contains("TechBatchImprove") ||
                !fixed && (scale > 0 || improved || Technology.fixedOnly(current)) ||
                !current.presetKey().equals(data.getString("TechJob"))) { invalid = true; return; }
        Rates paid = new Rates(data.getInt("TechTicks"), data.getInt("TechWatts"), data.getInt("TechStep"));
        if (!paid.equals(Technology.rates(current, paidModule, improved, scale)) || progress >= paid.ticks()) {
            invalid = true;
            return;
        }
        batch = new Batch(current.presetKey(), paid, paidModule, improved, scale, fixed,
                improved && (consumed ? data.getBoolean("TechBatchTrial") : trial > 0));
        nextLimit = consumed && data.getBoolean("TechNextLimit");
        nextTrial = consumed && data.getBoolean("TechNextTrial");
    }
}
