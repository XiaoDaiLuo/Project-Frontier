package dev.frontier.industry;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;

/** Local readouts for the aimed block only. The Jade provider checks access
 * first. In particular, a relay readout never copies its destination address. */
public final class GuideStatus {
    private GuideStatus(){}
    public static Component plant(PlantEntity plant){
        var base=plant.status();
        return switch(plant.surveyState()){
            case 0->{
                int gap=plant.surveyGap();
                yield gap>0?base.copy().append(" · ").append(Item.byId(gap).getDescription()):base;
            }
            case 3->base.copy().append(Component.translatable("guide.frontier.output"));
            case 6->{
                int gap=plant.surveyGap();
                if(gap<0)yield base.copy().append(Component.translatable("guide.frontier.wrong_fluid"));
                yield gap>0?base.copy().append(" · "+gap+" mB"):base;
            }
            default->base;
        };
    }
    public static Component line(LineEntity line){
        int state=line.surveyCode();
        if(state==48||state==58||state==59)return Component.translatable("guide.frontier.flow."+state);
        if(line.getBlockState().getBlock() instanceof LineBlock block){
            if(block.depot)return Component.translatable("guide.frontier.flow."+switch(state){case 50,55,57->state;default->56;});
            if(block.pump&&state==50)return line.status().copy().append(Component.translatable("guide.frontier.pump_power"));
        }
        return line.status();
    }
}
