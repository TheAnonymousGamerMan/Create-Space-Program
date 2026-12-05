package com.spacemod.mixin.client;

import com.spacemod.client.sky.LocalSky;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;

/**
 * On round planets the client's celestial angle and moon phase come from the local sky
 * (LocalSky): vanilla's sky colour, fog colour, star and cloud brightness, sunrise glow and the
 * client light-level darkening then follow the sun where you are. These override
 * LevelTimeAccess's defaults for the client world only; the server's world keeps vanilla time.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelSkyMixin {
    public float getTimeOfDay(float partialTick) {
        Float local = LocalSky.timeOfDay(partialTick);
        if (local != null) return local;
        ClientLevel self = (ClientLevel) (Object) this;
        return self.dimensionType().timeOfDay(self.getDayTime());
    }

    public int getMoonPhase() {
        Integer local = LocalSky.moonPhase();
        if (local != null) return local;
        ClientLevel self = (ClientLevel) (Object) this;
        return self.dimensionType().moonPhase(self.getDayTime());
    }
}
