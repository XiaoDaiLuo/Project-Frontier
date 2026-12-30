package dev.frontier.remote.mixin;

import dev.frontier.industry.LineEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Water pulse and non-basic link timers are not part of the r3 BE save. */
@Mixin(value=LineEntity.class, remap=false)
public interface LineTimers {
    @Accessor("waterWait") long frontier$waterWait();
    @Accessor("waterWait") void frontier$waterWait(long due);
    @Accessor("ready") long frontier$ready();
    @Accessor("resumeDelay") void frontier$resumeDelay(int delay);
}
