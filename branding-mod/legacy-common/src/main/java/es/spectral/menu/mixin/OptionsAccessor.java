package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;

@Mixin(Options.class)
public interface OptionsAccessor {

    @Accessor("keyMappings")
    KeyMapping[] espectral$getKeyMappings();

    @Mutable
    @Accessor("keyMappings")
    void espectral$setKeyMappings(KeyMapping[] keyMappings);
}
