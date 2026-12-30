package dev.frontier.tech;

import dev.frontier.core.IndustryLedger;
import dev.frontier.industry.Catalog.Process;
import dev.frontier.tech.Technology.Rates;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Selected settings apply to the next batch. A paid batch carries a separate immutable quote. */
public final class Production {
    private final Binding binding;
    private record Batch(String key, Rates rates, int module, boolean improve, int tier) {}
    private Batch batch;
    private boolean improve, invalid;
    private int tier, limit, trial;
    public Production(Binding binding) { this.binding = binding; }
    public boolean locked() { return batch != null || invalid; }

    public Rates rates(Process job, int module) {
        return batch == null ? Technology.rates(job, module, improve, tier) : batch.rates;
    }

    public void begin(Process job, int module, Rates rate) {
        if (batch == null) batch = new Batch(job.presetKey(), rate, module, improve, tier);
    }

    /** Called only after every output, including byproducts and fluids, was committed. */
    public boolean complete() {
        batch = null;
        boolean pause = limit > 0 && --limit == 0;
        if (trial > 0 && --trial == 0) {
            improve = false;
            pause = true;
        }
        return pause;
    }

    public void clear() {
        batch = null;
        invalid = improve = false;
        tier = limit = trial = 0;
    }

    private boolean has(MinecraftServer server, String code) {
        return Technology.has(server, binding.team(), code);
    }

    /** An empty result authorizes this step. A changed preset never falls through to automatic mode. */
    public String denied(MinecraftServer server, String machine, Process job, int module, boolean fixed) {
        if (invalid || batch != null && (job == null || !batch.key.equals(job.presetKey()) || batch.module != module))
            return "version";
        String gate = Technology.machineRequired(machine);
        String required = job == null ? gate : Technology.required(job);
        if ("version".equals(required)) return required;
        if (!fixed && job != null && Technology.fixedOnly(job)) return "locked";
        boolean tuned = batch == null ? improve : batch.improve;
        int scale = batch == null ? tier : batch.tier;
        if (required.isEmpty() && !tuned && scale == 0 && limit == 0 && trial == 0)
            return binding.transfer() ? "" : "binding";
        if (!binding.running()) return "binding";
        if (!has(server, gate)) return gate;
        if (!gate.equals(required) && !has(server, required)) return required;
        if (tuned || limit != 0 || scale != 0 || trial != 0) {
            if (!fixed || job == null) return "locked";
            if (!binding.attended()) return "binding";
            String code = Technology.improvement(job);
            if (tuned && code.isEmpty()) return "version";
            if (tuned && !has(server, code)) return code;
            if (tuned && !binding.claimed() && (trial == 0 || trial > ("M0".equals(code) ? 4 : 1))) return "binding";
            if (limit > 0 && !has(server, "A1")) return "A1";
            if (scale > 0) {
                String key = Technology.scale(machine);
                if (key.isEmpty() || !binding.claimed()) return "binding";
                if (!has(server, key + scale)) return key + scale;
            }
        }
        return "";
    }

    public static final int TUNE = 64, SCALE = 65, ABORT = 69, LIMIT = 70, TRIAL = 135;
    public static final int LAST = TRIAL + 3;
    public boolean configure(ServerPlayer player, Process job, int action) {
        if (!binding.canManageInventory(player) || !binding.running()) return false;
        if (action == ABORT) {
            if (!locked() || !IndustryLedger.manager(player, binding.team())) return false;
            clear();
            return true;
        }
        if (job == null || invalid) return false;
        var server = player.getServer();
        if (action == TUNE || action >= TRIAL && action <= LAST) {
            String node = Technology.improvement(job);
            if (node.isEmpty() || !has(server, node)) return false;
            if (!binding.claimed() && (locked() || !binding.attended())) return false;
            if (action >= TRIAL) {
                if (binding.claimed() || !"M0".equals(node)) return false;
                improve = true;
                trial = action - TRIAL + 1;
            } else {
                improve = !improve;
                trial = improve && !binding.claimed() ? 1 : 0;
            }
        } else if (action >= SCALE && action < ABORT) {
            String key = Technology.scale(job.machine);
            int next = action - SCALE;
            if (next > 0 && (!binding.claimed() || key.isEmpty() || !has(server, key + next))) return false;
            tier = next;
        } else if (action >= LIMIT && action <= LIMIT + 64) {
            if (!has(server, "A1")) return false;
            limit = action - LIMIT;
            player.displayClientMessage(Component.literal(limit == 0 ? "A1 · 已取消限批" :
                    "A1 · "+(locked()?"含当前在制批，":"")+"完成 "+limit+" 批后停机"), true);
            return true;
        } else return false;
        player.displayClientMessage(Component.literal("试制 · 从下一整批生效"), true);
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
                if (binding.claimed() && !key.isEmpty()) for (int i = 3; i > 0; i--)
                    if (has(server, key + i)) { best = i; break; }
                yield best;
            }
            case 22 -> has(server, "A1") ? 1 : 0;
            case 23 -> binding.claimed() ? -1 : trial;
            case 24 -> locked() ? 1 : 0;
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
        if (progress < 0 || progress == 0 && data.contains("TechJob")) { invalid = true; return; }
        if (progress == 0) return;
        if (current == null || selected != null && selected != current) { invalid = true; return; }
        if (!data.contains("TechJob")) {
            // r3 used only the machine-local index and module. Its catalogue prefix is unchanged.
            if (data.contains("TechImprove") || Technology.fixedOnly(current) || progress >= current.ticks) {
                invalid = true;
                return;
            }
            begin(current, module, Technology.rates(current, module, false, 0));
            return;
        }
        int scale = data.getInt("TechBatchTier");
        boolean improved = data.getBoolean("TechBatchImprove");
        if (scale < 0 || scale > 3 || data.getInt("TechModule") != module ||
                !data.contains("TechModule") || !data.contains("TechBatchTier") || !data.contains("TechBatchImprove") ||
                selected == null && (scale > 0 || improved || Technology.fixedOnly(current)) ||
                !current.presetKey().equals(data.getString("TechJob"))) { invalid = true; return; }
        Rates paid = new Rates(data.getInt("TechTicks"), data.getInt("TechWatts"), data.getInt("TechStep"));
        if (!paid.equals(Technology.rates(current, module, improved, scale)) || progress >= paid.ticks()) {
            invalid = true;
            return;
        }
        batch = new Batch(current.presetKey(), paid, module, improved, scale);
    }
}
