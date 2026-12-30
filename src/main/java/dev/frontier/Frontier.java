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
        Industry.init(bus);
        Field.init(bus);
        Grid.init(bus);
        Gear.init(bus);
        dev.frontier.rail.Rail.init(bus);
        dev.frontier.awards.Awards.init(bus);
        dev.frontier.dispatch.Dispatch.init(bus);
        dev.frontier.sky.Sky.init(bus);
    }
}
