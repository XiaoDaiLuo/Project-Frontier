package dev.frontier;

import dev.frontier.field.Field;
import dev.frontier.grid.Grid;
import dev.frontier.gear.Gear;
import dev.frontier.industry.Industry;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod("frontier")
public final class Frontier {
    public Frontier(IEventBus bus) {
        dev.frontier.core.IndustryLedger.init(bus);
        Industry.init(bus);
        dev.frontier.industry.BeltSlope.init(bus);
        Field.init(bus);
        Grid.init(bus);
        dev.frontier.grid.Wiring.init(bus);
        Gear.init(bus);
        dev.frontier.rail.Rail.init(bus);
        dev.frontier.awards.Awards.init(bus);
        dev.frontier.dispatch.Dispatch.init(bus);
        dev.frontier.sky.Sky.init(bus);
        dev.frontier.tech.Technology.init(bus);
        dev.frontier.vault.Vault.init(bus);
        dev.frontier.research.Research.init(bus);
        dev.frontier.haul.Haul.init(bus);
        dev.frontier.remote.RemoteWorks.init(bus);
    }
}
